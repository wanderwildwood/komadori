package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File

/**
 * Running an MP4 or GIF export: a worker thread, a progress dialog with Cancel, the copy into
 * the document the animator chose, and the offer to share it.
 *
 * Plain views and an AlertDialog, the way the rest of the app is built, so a later
 * pass over the screens can restyle it without touching the encoder.
 *
 * The film is encoded into the app's own cache first and copied into the chosen
 * document only once it is whole. MediaMuxer needs a seekable file, which a document
 * on some providers is not; and a half-written film must never sit in the animator's
 * folder looking finished.
 */
class Mp4ExportFlow(
    private val activity: Activity,
    private val show: (AlertDialog.Builder) -> AlertDialog,
    private val say: (String, Boolean) -> Unit,
    private val setBusy: (Boolean) -> Unit,
) {

    /**
     * Called with a film that was made and saved. True when something else has said
     * so -- the Export page shows where it went and offers Share on the page -- and
     * the dialog here is then not shown as well. The last argument is the file's
     * extension, "mp4" or "gif": what was made, which a pass movie made while the
     * page is set to GIF is not what the page says.
     */
    var onSaved: ((Uri, Mp4Encoder.Result.Done, String) -> Boolean)? = null

    /**
     * @param make the encoder for a scratch file to write into
     * @param extension the scratch file's extension, "mp4" or "gif"
     */
    fun start(make: (File) -> FilmEncoder, extension: String, target: Uri) {
        val dir = activity.externalCacheDir ?: activity.cacheDir
        // With no export running anywhere in the app, any scratch still in the folder is
        // one a killed process left, and goes. Each run then takes a name of its own: an
        // activity the system made again (a dark theme schedule, a font size) leaves the
        // old one's export running, and a second export must not write into its file.
        if (running.get() == 0) dir.listFiles()?.filter { f ->
            ExportFacts.isScratch(f.name, listOf(SCRATCH_PREFIX, NarrationMix.SCRATCH_PREFIX))
        }?.forEach { runCatching { it.delete() } }
        val scratch = runCatching { File.createTempFile(SCRATCH_PREFIX, ".$extension", dir) }.getOrElse {
            say(activity.getString(R.string.mp4_failed, it.message ?: activity.getString(R.string.mp4_no_scratch)), true)
            discard(target)
            return
        }
        val encoder = make(scratch)
        // The picker also lets the animator tap an earlier film and confirm writing over it.
        // That film must survive a cancel or a failed encode, so its size is noted now,
        // before anything is written into it.
        val sizeAtPick = sizeOf(target)
        val total = encoder.frameCount

        val text = TextView(activity).apply {
            text = activity.getString(R.string.mp4_progress, 0, total)
            textSize = 15f
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = total.coerceAtLeast(1)
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(text)
            addView(bar)
        }
        val dialog = show(AlertDialog.Builder(activity)
            .setTitle(R.string.mp4_exporting)
            .setView(body)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> encoder.cancelled = true })

        encoder.onProgress = { done, n ->
            activity.runOnUiThread {
                bar.progress = done
                text.text = activity.getString(R.string.mp4_progress, done, n)
            }
        }
        setBusy(true)
        running.incrementAndGet()
        KeepRunning.begin(activity)
        Thread {
            var result = try { encoder.run() } catch (t: Throwable) { running.decrementAndGet(); throw t }
            var copyStarted = false
            if (result is Mp4Encoder.Result.Done) {
                val copied = runCatching {
                    activity.contentResolver.openOutputStream(target, "wt")?.use { out ->
                        // Opened with "wt", the document is cut to nothing from here on.
                        copyStarted = true
                        scratch.inputStream().use { it.copyTo(out) }
                    } ?: error("the document could not be opened")
                }
                if (copied.isFailure) result = Mp4Encoder.Result.Failed(
                    copied.exceptionOrNull()?.message ?: "the film could not be saved")
            }
            runCatching { scratch.delete() }
            running.decrementAndGet()
            // A document the picker created empty must not be left there as a zero-byte
            // file that looks like a film; one the animator chose to write over is kept,
            // unless the copy into it had already begun and cut it short.
            if (ExportFacts.dropOnFailure(result is Mp4Encoder.Result.Done, copyStarted, sizeAtPick)) runCatching {
                DocumentsContract.deleteDocument(activity.contentResolver, target)
            }
            val r = result
            activity.runOnUiThread {
                KeepRunning.end(activity)
                setBusy(false)
                runCatching { dialog.dismiss() }
                when (r) {
                    is Mp4Encoder.Result.Done ->
                        if (onSaved?.invoke(target, r, extension) != true) offerShare(target, r, extension)
                    is Mp4Encoder.Result.Cancelled ->
                        say(activity.getString(R.string.mp4_cancelled), false)
                    is Mp4Encoder.Result.Failed ->
                        say(activity.getString(R.string.mp4_failed, r.why), true)
                }
            }
        }.start()
    }

    private companion object {
        const val SCRATCH_PREFIX = "export-"

        /** Exports running in this process, whichever activity started them. */
        val running = java.util.concurrent.atomic.AtomicInteger()
    }

    /**
     * The picker's answer is not going to be filled after all (the film changed behind
     * it, other work is running, no frame could be read): the document it created goes,
     * so no empty file is left looking like a film. One that held an earlier film the
     * animator chose to write over is left as it is.
     */
    fun discard(target: Uri) {
        // On a worker: the size and the delete are calls into the document's provider,
        // which for a cloud one can take a while, and nothing waits for them.
        Thread {
            if (ExportFacts.dropOnFailure(false, false, sizeOf(target))) runCatching {
                DocumentsContract.deleteDocument(activity.contentResolver, target)
            }
        }.start()
    }

    /** The document's size in bytes, or null when the provider cannot say. */
    private fun sizeOf(target: Uri): Long? {
        val fromQuery = runCatching {
            activity.contentResolver.query(target, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
                }
        }.getOrNull()
        if (fromQuery != null) return fromQuery
        return runCatching {
            activity.contentResolver.openFileDescriptor(target, "r")?.use { it.statSize }
        }.getOrNull()?.takeIf { it >= 0 }
    }

    private fun offerShare(target: Uri, r: Mp4Encoder.Result.Done, extension: String) {
        show(AlertDialog.Builder(activity)
            .setTitle(R.string.mp4_saved_title)
            .setMessage(activity.getString(
                if (r.withSound) R.string.mp4_saved_sound else R.string.mp4_saved, r.size.toString(),
                // Kilobytes under a megabyte: a short film used to read "0.0 MB".
                ExportFacts.bytes(r.bytes)))
            .setPositiveButton(R.string.share) { _, _ ->
                runCatching {
                    activity.startActivity(
                        Pickers.share(target, activity.getString(R.string.share_film),
                            if (extension == "gif") Pickers.GIF else Pickers.MP4))
                }.onFailure { say(activity.getString(R.string.share_none), true) }
            }
            .setNegativeButton(R.string.close, null))
    }
}
