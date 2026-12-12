package com.wanderwildwood.komadori

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * Bringing an audio file into a sequence as its sound track, on a worker thread:
 * copy it in, decode it once for the waveform, and -- when it is not already AAC --
 * convert it to AAC at the same pass.
 *
 * Staged under dot names and put in place only when whole, so a failed or cancelled
 * import leaves the film's previous track exactly as it was.
 */
class SoundImport(private val context: Context) {

    sealed class Result {
        data class Done(val track: File, val peaks: Peaks, val converted: Boolean) : Result()
        object Cancelled : Result()
        data class Failed(val why: String) : Result()
    }

    @Volatile var cancelled = false

    fun run(uri: Uri, dir: File): Result {
        val incoming = File(dir, ".soundtrack-incoming")
        val converting = File(dir, ".soundtrack-converting.m4a")
        var writer: SoundCodecs.AacWriter? = null
        try {
            val copied = context.contentResolver.openInputStream(uri)?.use { ins ->
                incoming.outputStream().use { ins.copyTo(it) }
            }
            if (copied == null || copied <= 0L) return Result.Failed("the file could not be read")
            val mime = SoundCodecs.audioMime(incoming)
                ?: return Result.Failed("there is no sound in that file")
            val keepExt = Soundtrack.keepExtension(displayName(uri))
            val asIs = mime == SoundCodecs.AAC && keepExt != null

            var builder: PeakBuilder? = null
            SoundCodecs.decode(incoming, { cancelled },
                onFormat = { rate, channels ->
                    if (builder == null) {
                        builder = PeakBuilder(rate, channels)
                        if (!asIs) writer = SoundCodecs.AacWriter(converting, rate, channels)
                    }
                },
                onPcm = { pcm, n ->
                    builder?.add(pcm, n)
                    writer?.write(pcm, n)
                })
            writer?.finish()
            val peaks = builder?.finish() ?: return Result.Failed("the sound could not be decoded")

            val target = File(dir, "${Soundtrack.STEM}.${if (asIs) keepExt else "m4a"}")
            val staged = if (asIs) incoming else converting
            // Only now is the old track let go, with the new one whole beside it.
            dir.listFiles { f: File -> f.isFile && f.name.startsWith("${Soundtrack.STEM}.") }
                ?.forEach { it.delete() }
            if (!staged.renameTo(target)) return Result.Failed("the track could not be put in place")
            Soundtrack.writePeaks(dir, target, peaks)
            return Result.Done(target, peaks, !asIs)
        } catch (_: SoundCodecs.Cancelled) {
            return Result.Cancelled
        } catch (t: Throwable) {
            android.util.Log.e("komadori", "sound import failed", t)
            return Result.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            writer?.release()
            runCatching { incoming.delete() }
            runCatching { converting.delete() }
        }
    }

    /**
     * The track's waveform: from the cache when it was made from this very file,
     * otherwise decoded again and cached. Blocks; call it off the main thread.
     */
    fun peaks(dir: File): Peaks? {
        val track = Soundtrack.find(dir) ?: return null
        Soundtrack.cachedPeaks(dir, track)?.let { return it }
        var builder: PeakBuilder? = null
        return runCatching {
            SoundCodecs.decode(track, { cancelled },
                onFormat = { r, c -> if (builder == null) builder = PeakBuilder(r, c) },
                onPcm = { pcm, n -> builder?.add(pcm, n) })
            builder?.finish()?.also { Soundtrack.writePeaks(dir, track, it) }
        }.getOrNull()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()
}
