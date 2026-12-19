package com.wanderwildwood.komadori

import java.util.Locale
import kotlin.math.roundToInt

/** What the animator is making: a movie or a GIF. */
enum class Make(val key: String) {
    MOVIE("movie"), GIF("gif");

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key } ?: MOVIE
    }
}

/** What a fade goes to or comes from. */
enum class FadeTo(val key: String, val rgb: Int) {
    NONE("none", 0), BLACK("black", 0x000000), WHITE("white", 0xFFFFFF);

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key } ?: NONE
    }
}

/** How long a fade takes. */
enum class FadeLength(val key: String, val ms: Int) {
    HALF("half", 500), ONE("one", 1000), TWO("two", 2000);

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key } ?: ONE
    }
}

/**
 * The choices on the Export page, kept with the film in its timing file.
 *
 * Fades ADD time: a fade in holds the film's first picture while it rises out of
 * black or white, and a fade out holds the last picture while it sinks into it, so
 * nothing the animator shot is covered by a fade.
 */
data class ExportOptions(
    val make: Make = Make.MOVIE,
    val fadeIn: FadeTo = FadeTo.NONE,
    val fadeOut: FadeTo = FadeTo.NONE,
    val length: FadeLength = FadeLength.ONE,
    /** How loud the narration and the film's own sound are in the movie, in percent ([Narration.LEVELS]). */
    val voiceLevel: Int = Narration.DEFAULT_LEVEL,
    val soundLevel: Int = Narration.DEFAULT_LEVEL,
) {
    val hasFades get() = fadeIn != FadeTo.NONE || fadeOut != FadeTo.NONE

    /** The lines written into timing.txt. A loudness is written only when it is not the usual one. */
    fun encode(): String =
        "make=${make.key}\nfadein=${fadeIn.key}\nfadeout=${fadeOut.key}\nfadelen=${length.key}\n" +
            (if (voiceLevel != Narration.DEFAULT_LEVEL) "voicelevel=$voiceLevel\n" else "") +
            (if (soundLevel != Narration.DEFAULT_LEVEL) "soundlevel=$soundLevel\n" else "")

    /** One line of timing.txt applied to these options; the same options if it is not one of theirs. */
    fun withLine(line: String): ExportOptions = when {
        line.startsWith("make=") -> copy(make = Make.of(line.removePrefix("make=")))
        line.startsWith("fadein=") -> copy(fadeIn = FadeTo.of(line.removePrefix("fadein=")))
        line.startsWith("fadeout=") -> copy(fadeOut = FadeTo.of(line.removePrefix("fadeout=")))
        line.startsWith("fadelen=") -> copy(length = FadeLength.of(line.removePrefix("fadelen=")))
        line.startsWith("voicelevel=") -> copy(voiceLevel = Narration.level(line.removePrefix("voicelevel=").trim().toIntOrNull()))
        line.startsWith("soundlevel=") -> copy(soundLevel = Narration.level(line.removePrefix("soundlevel=").trim().toIntOrNull()))
        else -> this
    }

    companion object {
        private val KEYS = listOf("make=", "fadein=", "fadeout=", "fadelen=", "voicelevel=", "soundlevel=")

        /**
         * Whether [line] of timing.txt is one of these options. The loader routes on
         * this, not on its own list: the two loudness lines were written and never read
         * back because the loader's list had only the first four.
         */
        fun handles(line: String): Boolean = KEYS.any { line.startsWith(it) }
    }
}

/**
 * The arithmetic of fades, for both the movie and the GIF, and for the recipe. Pure,
 * so it is tested off the phone.
 *
 * A fade is made of whole extra pictures at the film's rate. A fade in of n pictures
 * shows the first picture at 1/(n+1), 2/(n+1) ... n/(n+1) of its strength over the
 * colour, then the picture itself; a fade out is the same run backwards. So neither
 * the pure colour nor a repeat of the full picture is ever shown twice.
 */
object Fades {

    /** Pictures in one fade of [length] at [fps]: never fewer than one. */
    fun frames(length: FadeLength, fps: Int): Int =
        (length.ms * fps.coerceAtLeast(1) / 1000.0).roundToInt().coerceAtLeast(1)

    fun framesIn(o: ExportOptions, fps: Int) = if (o.fadeIn == FadeTo.NONE) 0 else frames(o.length, fps)

    fun framesOut(o: ExportOptions, fps: Int) = if (o.fadeOut == FadeTo.NONE) 0 else frames(o.length, fps)

    /**
     * How much of the picture shows in each of [n] fade pictures, in the order they
     * are shown: rising for a fade in, sinking for a fade out. All strictly between 0 and 1.
     */
    fun weights(n: Int, rising: Boolean): FloatArray =
        FloatArray(n) { k ->
            val up = (k + 1f) / (n + 1f)
            if (rising) up else 1f - up
        }

    /** Every beat the file runs for: the film's beats and both fades. */
    fun totalBeats(holds: List<Int>, o: ExportOptions, fps: Int): Long =
        Mp4Plan.beats(holds) + framesIn(o, fps) + framesOut(o, fps)

    fun durationUs(holds: List<Int>, o: ExportOptions, fps: Int): Long =
        Mp4Plan.ptsUs(totalBeats(holds, o, fps), fps)

    /**
     * How long a mixed sound track runs: the film's beats and the fade out, but not the
     * fade in, which the track waits out ([audioOffsetUs]). The film's sound plays on
     * under the fade out, as it does when it is carried across unmixed and in the recipe.
     */
    fun soundUs(holds: List<Int>, o: ExportOptions, fps: Int): Long =
        Mp4Plan.ptsUs(Mp4Plan.beats(holds) + framesOut(o, fps), fps)

    /**
     * How long the sound track waits before it starts: the length of the fade in, so
     * the first real picture and the first sound still begin together.
     */
    fun audioOffsetUs(o: ExportOptions, fps: Int): Long = Mp4Plan.ptsUs(framesIn(o, fps).toLong(), fps)

    /** [src] mixed with the colour [rgb] at [weight] of the picture, into [dst]; both ARGB, result opaque. */
    fun blend(src: IntArray, dst: IntArray, weight: Float, rgb: Int) {
        val w = (weight.coerceIn(0f, 1f) * 256f).roundToInt()
        val r0 = (rgb shr 16 and 0xFF) * (256 - w)
        val g0 = (rgb shr 8 and 0xFF) * (256 - w)
        val b0 = (rgb and 0xFF) * (256 - w)
        for (i in src.indices) {
            val p = src[i]
            val r = ((p shr 16 and 0xFF) * w + r0 + 128) shr 8
            val g = ((p shr 8 and 0xFF) * w + g0 + 128) shr 8
            val b = ((p and 0xFF) * w + b0 + 128) shr 8
            dst[i] = (0xFF shl 24) or (r.coerceAtMost(255) shl 16) or (g.coerceAtMost(255) shl 8) or b.coerceAtMost(255)
        }
    }

    private fun sec(us: Long) = String.format(Locale.US, "%.3f", us / 1e6)

    /**
     * ffmpeg filters for the fades of [o], to go last in -vf. The recipe holds the
     * first and last pictures with tpad for as long as the fade lasts and then fades
     * over the held pictures, so the film grows by the same time the phone's does.
     * Empty when there are no fades.
     */
    fun ffmpegFilters(holds: List<Int>, o: ExportOptions, fps: Int): List<String> {
        if (!o.hasFades) return emptyList()
        val inUs = Mp4Plan.ptsUs(framesIn(o, fps).toLong(), fps)
        val outUs = Mp4Plan.ptsUs(framesOut(o, fps).toLong(), fps)
        val filmUs = Mp4Plan.durationUs(holds, fps)
        val out = mutableListOf<String>()
        val pads = mutableListOf<String>()
        if (inUs > 0) pads += "start_mode=clone:start_duration=${sec(inUs)}"
        if (outUs > 0) pads += "stop_mode=clone:stop_duration=${sec(outUs)}"
        out += "tpad=" + pads.joinToString(":")
        if (inUs > 0) out += "fade=t=in:st=0:d=${sec(inUs)}:color=${colorName(o.fadeIn)}"
        if (outUs > 0) out += "fade=t=out:st=${sec(inUs + filmUs)}:d=${sec(outUs)}:color=${colorName(o.fadeOut)}"
        return out
    }

    /** ffmpeg's delay for the sound track, or null when it starts at once. */
    fun ffmpegAudioDelay(o: ExportOptions, fps: Int): String? {
        val ms = audioOffsetUs(o, fps) / 1000
        return if (ms > 0) "adelay=$ms:all=1" else null
    }

    /**
     * Every ffmpeg filter for the film's sound in the recipe: the delay a fade in puts
     * before it, and the loudness set under Film sound, so the computer's film sounds
     * as the phone's does. Null when the sound goes across as it is.
     */
    fun ffmpegSoundFilter(o: ExportOptions, fps: Int): String? {
        val level = Narration.level(o.soundLevel)
        val volume = if (level != Narration.DEFAULT_LEVEL)
            "volume=" + String.format(Locale.US, "%.2f", PcmMix.gain(level)) else null
        return listOfNotNull(ffmpegAudioDelay(o, fps), volume).joinToString(",").ifEmpty { null }
    }

    private fun colorName(c: FadeTo) = if (c == FadeTo.WHITE) "white" else "black"
}
