package com.wanderwildwood.komadori

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.util.Log
import java.io.File

/**
 * Debug builds only (this file is in src/debug, so a release build has neither it nor its
 * provider): paints a folder of pictures over the camera picture so the website and README
 * pictures can show the real interface over real frames. Nothing in main/ knows about it.
 *
 * Start the capture screen with extra "demo_dir" (a folder of pictures, sorted by name; relative to the app files),
 * optionally "demo_fps" (default: hold the first picture). Then, by broadcast
 * com.wanderwildwood.komadori.DEMO: --ei index N (show picture N and hold), --ef fps F
 * (play from the current one, looping), --ez stop true.
 *
 * With "demo_shoot" set, every frame the app saves into the film (a shutter press) gets the
 * picture on show written over it, thumbnail included, so the film grows with the real frames
 * and not with whatever the emulator's camera saw.
 */
class DemoFeedInit : ContentProvider() {
    override fun onCreate(): Boolean {
        val ctx = context!!
        (ctx.applicationContext as Application).registerActivityLifecycleCallbacks(DemoFeed)
        installFilm(ctx)
        return true
    }

    /**
     * Files a shell wrote under Android/data cannot be read by the app, so the pictures wait in
     * the app's own files/demo folder (put there with run-as). If files/demo/INSTALL holds a
     * film name, they are copied into the films folder under that name, as the app's own files.
     */
    private fun installFilm(ctx: Context) {
        val demo = File(ctx.filesDir, "demo")
        val marker = File(demo, "INSTALL")
        if (!marker.isFile) return
        // "film name" or "film name:33" to start the film with only its first 33 pictures.
        val text = marker.readText().trim()
        val name = text.substringBeforeLast(':')
        val count = if (':' in text) text.substringAfterLast(':').toIntOrNull() ?: Int.MAX_VALUE else Int.MAX_VALUE
        val film = File(ctx.getExternalFilesDir(null), "projects/$name").apply { mkdirs() }
        demo.listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name }?.take(count)?.forEach {
            it.copyTo(File(film, it.name), overwrite = true)
        }
        marker.delete()
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

object DemoFeed : Application.ActivityLifecycleCallbacks {
    private const val ACTION = "com.wanderwildwood.komadori.DEMO"
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("demo-feed").also { it.start() }
    private val bg = Handler(worker.looper)

    private var files: List<File> = emptyList()
    private var view: ImageView? = null
    private var index = 0
    private var fps = 0f
    private var shoot = false
    private var observers = mutableListOf<FileObserver>()
    private var receiver: BroadcastReceiver? = null

    private val tick = object : Runnable {
        override fun run() {
            if (fps <= 0f || files.isEmpty()) return
            index = (index + 1) % files.size
            show()
            main.postDelayed(this, (1000f / fps).toLong())
        }
    }

    private fun decode(f: File, sample: Int): Bitmap? =
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })

    private fun show() {
        val i = index
        bg.post { decode(files[i], 2)?.let { b -> main.post { view?.setImageBitmap(b) } } }
    }

    override fun onActivityResumed(a: Activity) {
        if (a !is CaptureActivity || a.intent?.getStringExtra("demo_dir") == null) return
        Log.i("demofeed", "resumed with demo_dir")
        attach(a, 80)
    }

    /** The screen may build its views a little after resuming: look again for up to twenty seconds. */
    private fun attach(a: CaptureActivity, triesLeft: Int) {
        if (view != null) return
        val tv = find(a.window.decorView)
        if (tv == null) {
            if (triesLeft > 0) main.postDelayed({ attach(a, triesLeft - 1) }, 250)
            return
        }
        start(a, tv)
    }

    private fun start(a: CaptureActivity, tv: TextureView) {
        val dir = a.intent.getStringExtra("demo_dir") ?: return
        files = (if (dir.startsWith("/")) File(dir) else File(a.filesDir, dir)).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: run {
            Log.w("demofeed", "cannot list $dir"); return
        }
        Log.i("demofeed", "${files.size} pictures in $dir")
        index = a.intent.getIntExtra("demo_index", 0).coerceIn(0, files.size - 1)
        fps = a.intent.getFloatExtra("demo_fps", 0f)
        shoot = a.intent.getBooleanExtra("demo_shoot", false)
        val parent = tv.parent as ViewGroup
        val iv = ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF000000.toInt())
        }
        parent.addView(iv, parent.indexOfChild(tv) + 1, FrameLayout.LayoutParams(-1, -1))
        view = iv
        // The picture sits exactly where the app puts the onion skin and the camera picture:
        // the app sets the onion view's box to the fitted picture, so this follows it.
        val onion = (0 until parent.childCount).map { parent.getChildAt(it) }.firstOrNull { it is OnionView }
        if (onion != null) {
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            val follow = {
                (onion.layoutParams as? FrameLayout.LayoutParams)?.let { o ->
                    val lp = iv.layoutParams as FrameLayout.LayoutParams
                    if (lp.width != o.width || lp.height != o.height || lp.leftMargin != o.leftMargin || lp.topMargin != o.topMargin) {
                        iv.layoutParams = FrameLayout.LayoutParams(o.width, o.height).apply {
                            gravity = o.gravity; leftMargin = o.leftMargin; topMargin = o.topMargin
                        }
                    }
                }
                Unit
            }
            follow()
            onion.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> follow() }
            main.post(object : Runnable { override fun run() { if (view === iv) { follow(); hideEmulatorNotes(a.window.decorView); main.postDelayed(this, 100) } } })
        }
        show()
        if (fps > 0f) main.postDelayed(tick, (1000f / fps).toLong())
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.hasExtra("index")) { fps = 0f; index = i.getIntExtra("index", 0).coerceIn(0, files.size - 1); show() }
                if (i.hasExtra("fps")) { fps = i.getFloatExtra("fps", 0f); main.removeCallbacks(tick); if (fps > 0f) main.post(tick) }
                if (i.getBooleanExtra("stop", false)) { fps = 0f; main.removeCallbacks(tick) }
            }
        }
        a.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_EXPORTED)
        if (shoot) watchFilm(a)
    }

    /**
     * The emulator's camera is not the film's camera: its pictures differ in size and brightness
     * from the pictures on show, so the app's own notes about that (a size mismatch, a
     * brightness jump after a shot) say nothing about the real thing. They are hidden.
     */
    private fun hideEmulatorNotes(v: View) {
        if (v is android.widget.TextView) {
            val t = v.text?.toString() ?: ""
            if (t.contains("brightness jumped") || t.contains("will mix sizes")) v.visibility = View.INVISIBLE
        } else if (v is ViewGroup) for (k in 0 until v.childCount) hideEmulatorNotes(v.getChildAt(k))
    }

    private fun find(v: View): TextureView? {
        if (v is TextureView) return v
        if (v is ViewGroup) for (k in 0 until v.childCount) find(v.getChildAt(k))?.let { return it }
        return null
    }

    /** Every frame the shutter saves is overwritten by the picture on show (and its thumbnail). */
    private fun watchFilm(a: Activity) {
        val root = File(a.getExternalFilesDir(null), "projects")
        val dirs = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        val film = dirs.lastOrNull() ?: return
        val re = Regex("frame_(\\d{4})\\.jpg")
        fun watch(d: File, thumbs: Boolean) {
            d.mkdirs()
            val o = object : FileObserver(d, CLOSE_WRITE or MOVED_TO) {
                override fun onEvent(ev: Int, name: String?) {
                    if (name == null || !re.matches(name)) return
                    val src = files[index]
                    val dst = File(d, name)
                    if (thumbs) {
                        val b = decode(src, 8) ?: return
                        // Keep the thumbnail's own size: read it before it is replaced.
                        val old = BitmapFactory.decodeFile(dst.path)
                        val out = if (old != null) Bitmap.createScaledBitmap(b, old.width, old.height, true) else b
                        dst.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    } else {
                        src.copyTo(dst, overwrite = true)
                    }
                }
            }
            o.startWatching(); observers.add(o)
        }
        watch(film, false)
        watch(File(film, ".thumbs"), true)
    }

    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {
        if (a is CaptureActivity) {
            main.removeCallbacks(tick); view = null
            observers.forEach { it.stopWatching() }; observers.clear()
            receiver?.let { runCatching { a.unregisterReceiver(it) } }; receiver = null
        }
    }
}
