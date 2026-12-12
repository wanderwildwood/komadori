package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** What the Films page needs from the capture screen. Every action is today's own code. */
interface FilmsHost {
    val activity: Activity
    fun films(): List<File>
    fun current(): File?
    fun frameCount(dir: File): Int
    fun summary(dir: File, frames: Int): Pair<Int, Double>
    fun poster(dir: File): Bitmap?
    fun bytes(dir: File): Long
    fun open(dir: File)
    fun create()
    fun rename(dir: File)
    fun duplicate(dir: File)
    fun delete(dir: File)
}

/**
 * Films as a full-screen page of poster cards.
 *
 * An overlay on the capture screen's own window rather than a second Activity: opening
 * a film, deleting one, duplicating one all mutate state that lives in CaptureActivity
 * (projectDir, the camera session, timings), and a second Activity would have to hand
 * every one of those back across a process-local boundary while the camera was being
 * stopped and restarted for no reason. The overlay leaves the camera session untouched.
 *
 * Details and posters are read on a worker. The list is a ListView of rows of cards, so
 * only the visible rows exist, and posters sit in a small LRU so thirty films never
 * hold thirty bitmaps.
 */
class FilmsPage(private val host: FilmsHost, private val onClosed: () -> Unit) {

    private class Info(val dir: File, val frames: Int, val fps: Int, val seconds: Double)

    private val act = host.activity
    private val density = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val amber = Color.rgb(255, 200, 80)
    private val grey = Color.rgb(150, 150, 150)
    private val cardBg = Color.rgb(22, 22, 22)

    private val root = LinearLayout(act)
    private val summary = TextView(act)
    private val list = ListView(act)
    private val worker = Executors.newSingleThreadExecutor()
    // Posters have their own thread so they are not queued behind the size count.
    private val loader = Executors.newSingleThreadExecutor()
    private val posters = object : LruCache<String, Bitmap>(24) {}
    private var infos: List<Info> = emptyList()
    private var sizes: Long? = null
    private var across = 2
    private var rows: List<List<Info>> = emptyList()
    private var closed = false
    private var generation = 0
    private var backCallback: Any? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            return LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(11), dp(5), dp(11), dp(5))
                for (k in 0 until across) {
                    val info = row.getOrNull(k)
                    addView(info?.let { card(it) } ?: View(act),
                        LinearLayout.LayoutParams(0, -2, 1f).apply {
                            leftMargin = dp(5); rightMargin = dp(5)
                        })
                }
            }
        }
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(11, 11, 11))
        // Swallow touches so nothing reaches the viewfinder underneath.
        root.isClickable = true
        root.isFocusable = true

        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(TextView(act).apply {
            text = act.getString(R.string.films_back_glyph)
            contentDescription = act.getString(R.string.films_back)
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.films_title)
            textSize = 18f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        summary.textSize = 12f
        summary.setTextColor(grey)
        header.addView(summary)
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        root.addView(TextView(act).apply {
            text = act.getString(R.string.films_new)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(amber)
            background = GradientDrawable().apply {
                setStroke(dp(2), amber); cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { close(); host.create() }
        }, LinearLayout.LayoutParams(-1, dp(56)).apply {
            leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(8)
        })

        list.divider = null
        list.dividerHeight = 0
        list.setBackgroundColor(Color.TRANSPARENT)
        list.adapter = adapter
        list.isVerticalScrollBarEnabled = true
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        // The cards are counted across the width the camera hole leaves (the page's
        // padding, CutoutPad), which changes on a half turn with no change of size.
        root.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            relayout((r - l - root.paddingLeft - root.paddingRight) / density)
        }
    }

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        // Over the whole screen, camera hole included: the header and the content
        // keep clear of the hole, the page's background does not.
        CutoutPad.keepClear(root)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { close() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        reload()
    }

    val isOpen get() = !closed

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        generation++
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        worker.shutdownNow()
        loader.shutdownNow()
        (root.parent as? ViewGroup)?.removeView(root)
        posters.evictAll()
        onClosed()
        return true
    }

    /** Re-reads the films after something changed one of them. */
    fun reload() {
        if (closed) return
        val gen = ++generation
        sizes = null
        worker.execute {
            val dirs = host.films()
            val list = dirs.map { d ->
                val n = host.frameCount(d)
                val (fps, seconds) = host.summary(d, n)
                Info(d, n, fps, seconds)
            }
            act.runOnUiThread {
                if (closed || gen != generation) return@runOnUiThread
                infos = list
                rebuildRows()
                summary.text = Films.total(list.size, null)
            }
            // Sizes walk every file, DNGs included, so they follow the cards.
            val total = dirs.sumOf { host.bytes(it) }
            act.runOnUiThread {
                if (closed || gen != generation) return@runOnUiThread
                sizes = total
                summary.text = Films.total(infos.size, total)
            }
        }
    }

    /** Shown over the page, where the capture screen's own status line is hidden. */
    fun note(msg: String) {
        if (!closed) Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
    }

    private fun relayout(widthDp: Float) {
        val n = Films.columns(widthDp.toInt())
        if (n != across) { across = n; rebuildRows() }
    }

    private fun rebuildRows() {
        rows = Films.rows(infos, across)
        adapter.notifyDataSetChanged()
    }

    private fun card(info: Info): View {
        val here = info.dir == host.current()
        val (_, stamp) = Films.title(info.dir.name)
        val title = Films.displayName(info.dir.name, act.getString(R.string.films_untitled))
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(cardBg); cornerRadius = dp(8).toFloat()
                if (here) setStroke(dp(2), amber)
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
            }
            isClickable = true
            setOnClickListener {
                close()
                host.open(info.dir)
            }
        }

        val top = FrameLayout(act)
        val image = ImageView(act).apply {
            setBackgroundColor(Color.rgb(40, 40, 40))
            scaleType = ImageView.ScaleType.CENTER_CROP
            tag = info.dir.absolutePath
        }
        top.addView(image, FrameLayout.LayoutParams(-1, -1))
        loadPoster(image, info.dir)
        if (here) top.addView(TextView(act).apply {
            text = act.getString(R.string.films_open_tag)
            textSize = 11f
            setTextColor(Color.BLACK)
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = GradientDrawable().apply { setColor(amber); cornerRadius = dp(3).toFloat() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(8); topMargin = dp(6)
        })
        top.addView(TextView(act).apply {
            text = act.getString(R.string.films_more)
            contentDescription = act.getString(R.string.films_more_desc)
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xAA000000.toInt()) }
            setOnClickListener { menu(info) }
        }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(6); topMargin = dp(4)
        })
        card.addView(top, LinearLayout.LayoutParams(-1, dp(120)))

        val text = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(9))
        }
        text.addView(TextView(act).apply {
            this.text = title
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        text.addView(TextView(act).apply {
            this.text = Films.subtitle(info.frames, info.seconds, info.fps)
            textSize = 11f
            setTextColor(grey)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        text.addView(TextView(act).apply {
            this.text = Films.dateLine(stamp)
            textSize = 11f
            setTextColor(grey)
        })
        card.addView(text, LinearLayout.LayoutParams(-1, -2))
        return card
    }

    private fun loadPoster(image: ImageView, dir: File) {
        val key = dir.absolutePath
        posters.get(key)?.let { image.setImageBitmap(it); return }
        runCatching {
            loader.execute {
                val bm = host.poster(dir) ?: return@execute
                posters.put(key, bm)
                act.runOnUiThread { if (!closed && image.tag == key) image.setImageBitmap(bm) }
            }
        }
    }

    private fun menu(info: Info) {
        val labels = arrayOf(
            act.getString(R.string.films_rename),
            act.getString(R.string.films_duplicate),
            act.getString(R.string.films_delete),
        )
        AlertDialog.Builder(act)
            .setTitle(Films.displayName(info.dir.name, act.getString(R.string.films_untitled)))
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> host.rename(info.dir)
                    1 -> host.duplicate(info.dir)
                    2 -> host.delete(info.dir)
                }
            }
            .show()
    }
}
