package com.wanderwildwood.komadori

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import java.io.File

/**
 * A reference video that steps with the film: acting reference, a real ball
 * bouncing, a shot to match.
 *
 * Like the reference picture it belongs to the film: the picked video is copied
 * into the film's folder as `reference_video` (its own bytes, whatever its format),
 * with its settings beside it in `reference_video.txt`. Neither name starts with
 * `frame_`, so frame listing, export and the harness never take it for a frame, and
 * nothing in the capture path draws it into a saved picture.
 *
 * It runs at its real speed: a frame shows the moment of the video that falls at
 * that frame's own time in the film, so the move keeps its real timing whatever the
 * frame rate and however long each frame is held (shoot on twos follows). The live
 * picture is the frame about to be shot, so it shows the moment after the last frame.
 *
 * It shows either over the picture at a strength, to line a move up, or in a small
 * box in a corner, to watch beside the set; a tap switches between them.
 */
object ReferenceVideo {

    const val FILE = "reference_video"
    const val SETTINGS_FILE = "reference_video.txt"
    const val DEFAULT_STRENGTH = 50

    /** Request code for the picker. Every picker's code is listed in [Pickers.ALL]. */
    const val REQUEST = 47

    enum class Place(val stored: String) {
        CORNER("corner"), OVER("over");
        companion object {
            fun from(s: String?) = values().firstOrNull { it.stored == s?.trim() } ?: CORNER
        }
    }

    data class Settings(val strength: Int = DEFAULT_STRENGTH, val place: Place = Place.CORNER)

    fun clampStrength(percent: Int): Int = percent.coerceIn(0, 100)

    /** The stored text to settings; anything missing or unreadable is the default. */
    fun parse(text: String?): Settings {
        var s = Settings()
        text?.lineSequence()?.forEach { line ->
            val (k, v) = line.split('=', limit = 2).let { if (it.size == 2) it[0].trim() to it[1].trim() else return@forEach }
            when (k) {
                "strength" -> v.toIntOrNull()?.let { s = s.copy(strength = clampStrength(it)) }
                "place" -> s = s.copy(place = Place.from(v))
            }
        }
        return s
    }

    fun format(s: Settings): String = "strength=${clampStrength(s.strength)}\nplace=${s.place.stored}\n"

    /**
     * Where frame [index] (counted from 0) starts in the film, in milliseconds: the
     * beats held by every frame before it, at the film's base rate. [index] equal to
     * the frame count is the live picture, the frame about to be shot.
     */
    fun filmMs(index: Int, holdAt: (Int) -> Int, fps: Int): Long {
        if (index <= 0 || fps <= 0) return 0L
        var beats = 0L
        for (j in 0 until index) beats += holdAt(j).coerceAtLeast(1)
        return beats * 1000L / fps
    }

    /** The moment of the video a film time shows, or null once the video has ended. */
    fun videoMs(filmMs: Long, durationMs: Long): Long? =
        if (durationMs <= 0 || filmMs >= durationMs) null else filmMs.coerceAtLeast(0L)

    /** The picker for any video. */
    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "video/" + "*"
        addCategory(Intent.CATEGORY_OPENABLE)
    }

    fun file(dir: File) = File(dir, FILE)

    fun has(dir: File?): Boolean = dir != null && file(dir).isFile

    fun readSettings(dir: File): Settings =
        parse(runCatching { File(dir, SETTINGS_FILE).readText() }.getOrNull())

    fun writeSettings(dir: File, s: Settings) {
        runCatching { File(dir, SETTINGS_FILE).writeText(format(s)) }
    }

    /**
     * Copy a picked video into the film. It is written beside the old one first and
     * only replaces it once the phone has read it back as a video with a length, so
     * a failed copy leaves the film's reference as it was. False when it failed.
     */
    fun import(ctx: Context, uri: Uri, dir: File): Boolean {
        val tmp = File(dir, "$FILE.tmp")
        val copied = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it, 1 shl 16) }
            } != null
        }.getOrDefault(false)
        if (!copied || tmp.length() == 0L || durationMs(tmp) <= 0L) { tmp.delete(); return false }
        if (!tmp.renameTo(file(dir))) { tmp.delete(); return false }
        return true
    }

    /** A video's length in milliseconds, or 0 if it is not a video the phone can read. */
    fun durationMs(f: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") 0L
            else r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { r.release() }
        }
    }

    fun remove(dir: File) {
        file(dir).delete()
        File(dir, SETTINGS_FILE).delete()
        File(dir, "$FILE.tmp").delete()
    }
}

/**
 * Decodes the reference video's frames off the main thread. Only the newest request
 * counts: stepping quickly through frames asks for many moments, and the ones
 * overtaken before their turn are skipped rather than decoded late.
 */
class ReferenceVideoFrames(
    private val post: (Runnable) -> Unit,
    private val onFrame: (gen: Int, ms: Long, bitmap: Bitmap?) -> Unit,
) {
    private val thread = HandlerThread("reference-video").apply { start() }
    private val worker = Handler(thread.looper)
    private var retriever: MediaMetadataRetriever? = null
    @Volatile private var wanted = -1L
    @Volatile private var gen = 0

    /** Length of the open video; 0 until [open] has read it, or when none is open. */
    @Volatile var durationMs = 0L
        private set

    /** Open [f] (or close, for null); [done] runs on the main thread with its length. */
    fun open(f: File?, done: (Long) -> Unit) {
        val mine = ++gen
        wanted = -1L
        worker.post {
            runCatching { retriever?.release() }
            retriever = null
            durationMs = 0L
            if (f != null && f.isFile) {
                val r = MediaMetadataRetriever()
                val ok = runCatching { r.setDataSource(f.absolutePath) }.isSuccess
                val d = if (ok) r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L else 0L
                if (ok && d > 0) { retriever = r; durationMs = d } else runCatching { r.release() }
            }
            val d = durationMs
            post(Runnable { if (mine == gen) done(d) })
        }
    }

    /** Ask for the picture at [ms] of the video, at most [maxPx] on its longer side. */
    fun request(ms: Long, maxPx: Int) {
        wanted = ms
        val mine = gen
        worker.post {
            if (ms != wanted || mine != gen) return@post
            val r = retriever ?: return@post
            val b = runCatching {
                r.getScaledFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, maxPx, maxPx)
            }.getOrNull()
            post(Runnable {
                if (mine == gen && ms == wanted) onFrame(mine, ms, b) else b?.recycle()
            })
        }
    }

    fun close() {
        ++gen
        worker.post { runCatching { retriever?.release() }; retriever = null }
        thread.quitSafely()
    }
}
