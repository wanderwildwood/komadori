package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.DocumentsContract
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
     * the dialog here is then not shown as well.
     */
    var onSaved: ((Uri, Mp4Encoder.Result.Done) -> Boolean)? = null

    /**
     * @param make the encoder for a scratch file to write into
     * @param extension the scratch file's extension, "mp4" or "gif"
     */
    fun start(make: (File) -> FilmEncoder, extension: String, target: Uri) {
        val scratch = File(activity.externalCacheDir ?: activity.cacheDir, "export.$extension")
        val encoder = make(scratch)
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
        Thread {
            var result = encoder.run()
            if (result is Mp4Encoder.Result.Done) {
                val copied = runCatching {
                    activity.contentResolver.openOutputStream(target, "wt")?.use { out ->
                        scratch.inputStream().use { it.copyTo(out) }
                    } ?: error("the document could not be opened")
                }
                if (copied.isFailure) result = Mp4Encoder.Result.Failed(
                    copied.exceptionOrNull()?.message ?: "the film could not be saved")
            }
            runCatching { scratch.delete() }
            // The document was created empty by the picker; a film that did not get
            // made must not be left there as a zero-byte file that looks like one.
            if (result !is Mp4Encoder.Result.Done) runCatching {
                DocumentsContract.deleteDocument(activity.contentResolver, target)
            }
            val r = result
            activity.runOnUiThread {
                setBusy(false)
                runCatching { dialog.dismiss() }
                when (r) {
                    is Mp4Encoder.Result.Done ->
                        if (onSaved?.invoke(target, r) != true) offerShare(target, r, extension)
                    is Mp4Encoder.Result.Cancelled ->
                        say(activity.getString(R.string.mp4_cancelled), false)
                    is Mp4Encoder.Result.Failed ->
                        say(activity.getString(R.string.mp4_failed, r.why), true)
                }
            }
        }.start()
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
