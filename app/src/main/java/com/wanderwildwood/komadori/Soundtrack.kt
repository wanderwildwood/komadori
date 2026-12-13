package com.wanderwildwood.komadori

import java.io.File
import java.util.Locale

/**
 * A film's sound track: one audio file inside the sequence, its cached waveform, and
 * the marks (mouth shapes, beats) laid against the frames.
 *
 * The track lives at `soundtrack.<ext>` in the sequence directory, so it travels
 * with the film when the folder is pulled, duplicated or renamed. It is always AAC:
 * a track imported as AAC is kept byte for byte, anything else is converted once on
 * import, so the MP4 export can carry it across without touching it.
 *
 * Marks are frame-indexed labels in FrameMeta, not times: a mouth shape belongs to
 * the drawing it was animated on, and it has to move when that frame moves. The
 * timeline turns them into times when a dope sheet wants them.
 */
object Soundtrack {

    const val STEM = "soundtrack"
    const val PEAKS = ".soundtrack.peaks"

    /** The sequence's track, or null when it has none. */
    fun find(dir: File): File? =
        dir.listFiles { f: File -> f.isFile && f.name.startsWith("$STEM.") }
            ?.minByOrNull { it.name }

    /**
     * The extension to keep an imported AAC file under, from its own name. Only the
     * containers that hold AAC are kept as they are; anything else is converted and
     * becomes .m4a.
     */
    fun keepExtension(displayName: String?): String? {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase(Locale.US) ?: return null
        return ext.takeIf { it in setOf("m4a", "mp4", "aac", "3gp") }
    }

    /** The waveform cached beside [track], or null when there is none for this file. */
    fun cachedPeaks(dir: File, track: File): Peaks? {
        val f = File(dir, PEAKS)
        if (!f.isFile) return null
        return runCatching { Peaks.decode(f.readBytes(), track.length(), track.lastModified()) }.getOrNull()
    }

    /** Cache [peaks] for [track]. A cache that cannot be written is simply made again. */
    fun writePeaks(dir: File, track: File, peaks: Peaks) {
        runCatching {
            File(dir, PEAKS).writeBytes(Peaks.encode(peaks, track.length(), track.lastModified()))
        }
    }

        /** A mark as a dope sheet wants it: which frame, when, and what. */
    data class Mark(val frame: Int, val startUs: Long, val label: String)

    /** Every labelled frame, in film order, with its time on [timeline]. */
    fun marks(meta: List<FrameMeta>, timeline: Timeline): List<Mark> =
        meta.withIndex()
            .filter { it.value.label.isNotEmpty() && it.index < timeline.frames }
            .map { Mark(it.index, timeline.startUs(it.index), it.value.label) }

    /** Seconds, as ffmpeg reads them, whatever the phone's locale. */
    fun seconds(us: Long): String = String.format(Locale.US, "%.6f", us / 1_000_000.0)

    /**
     * The two halves of the desktop command that bring the sound in: the input, and
     * the output options. The track is cut at the film's end ([durationUs]) and the
     * film is never cut short to the track. [fromNormalised] is for the mixed-size
     * pre-pass, which runs the command from a subdirectory. [audioFilter] is an ffmpeg
     * audio filter for the sound, such as the delay a fade in puts before it.
     */
    fun commandArgs(trackName: String, durationUs: Long, fromNormalised: Boolean,
                    audioFilter: String? = null): Pair<String, String> {
        val path = if (fromNormalised) "../$trackName" else trackName
        return "-i \"$path\" " to
            "-map 0:v -map 1:a " + (audioFilter?.let { "-af $it " } ?: "") +
                "-c:a aac -b:a 192k -t ${seconds(durationUs)} "
    }
}
