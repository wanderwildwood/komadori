package com.wanderwildwood.komadori

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

/**
 * The film's sound and its narration lines made into one AAC track for Export.
 *
 * Everything is decoded to PCM at [PcmMix.RATE], added into one buffer as long as the
 * movie being made (the sound from where these frames start in it, each line from
 * where its frame starts) and encoded once. The buffer is a file in the cache mapped
 * into memory, not an array: a ten-minute film in stereo is a hundred megabytes of
 * samples, more than the app may hold.
 *
 * The pure parts (rates, channels, adding) are [PcmMix]'s and tested off the phone;
 * the self-test on the phone makes a line, mixes it and listens for it.
 */
class NarrationMix(private val scratchDir: File) {

    companion object {
        /** Room kept free beyond the mix itself, for the encoded track and the movie's scratch. */
        private const val ROOM_OVER = 32L * 1024 * 1024

        /** How the mix's scratch files begin, so ones a killed export left can be found. */
        const val SCRATCH_PREFIX = "mix-"
    }

    class Job(
        /** The film's own sound, or null for a film with only narration. */
        val sound: File?,
        /** Where in [sound] the movie's first frame is. */
        val soundStartUs: Long,
        val soundLevel: Int,
        /** Each line's file and when it starts in the movie. */
        val lines: List<Pair<File, Long>>,
        val voiceLevel: Int,
        /**
         * How long the track runs: the movie's own pictures and its fade out, under which
         * the sound plays on. The fade in is not counted: the track waits it out.
         */
        val durationUs: Long,
    )

    /**
     * The mixed track, in the scratch folder. Throws when a sound cannot be read or
     * the mix cannot be written, and [SoundCodecs.Cancelled] once [cancelled] says so.
     */
    fun run(job: Job, cancelled: () -> Boolean = { false }): File {
        val channels = if (job.sound != null) 2 else 1
        val frames = PcmMix.framesAt(job.durationUs, PcmMix.RATE).coerceAtLeast(1L)
        val samples = frames * channels
        require(samples * 2 < Int.MAX_VALUE) { "the film is too long to mix its sound on the phone" }
        // The mapped file is sparse: setLength reserves nothing, and a write into a page
        // the phone has no room for is not an error the export can catch, it ends the
        // app. So the room is looked for first, with some over for the movie's own scratch.
        if (scratchDir.usableSpace < samples * 2 + ROOM_OVER)
            throw java.io.IOException("not enough room on the phone to mix the sound")
        // Names of their own, so an export left running by an activity the system made
        // again cannot have its mix written over by the next one.
        val raw = File.createTempFile(SCRATCH_PREFIX, ".pcm", scratchDir)
        val out = File.createTempFile(SCRATCH_PREFIX, ".m4a", scratchDir).also { it.delete() }
        var writer: SoundCodecs.AacWriter? = null
        var done = false
        try {
            RandomAccessFile(raw, "rw").use { f ->
                f.setLength(samples * 2)
                val buf: ShortBuffer = f.channel.map(FileChannel.MapMode.READ_WRITE, 0, samples * 2)
                    .order(ByteOrder.nativeOrder()).asShortBuffer()
                job.sound?.let { lay(it, buf, -PcmMix.framesAt(job.soundStartUs, PcmMix.RATE) * channels,
                    channels, PcmMix.gain(job.soundLevel), cancelled) }
                for ((file, startUs) in job.lines)
                    lay(file, buf, PcmMix.framesAt(startUs, PcmMix.RATE) * channels, channels,
                        PcmMix.gain(job.voiceLevel), cancelled)

                val w = SoundCodecs.AacWriter(out, PcmMix.RATE, channels)
                writer = w
                val chunk = ShortArray(4096 * channels)
                var at = 0
                while (at < samples) {
                    if (cancelled()) throw SoundCodecs.Cancelled()
                    val n = minOf(chunk.size.toLong(), samples - at).toInt()
                    buf.position(at)
                    buf.get(chunk, 0, n)
                    w.write(chunk, n)
                    at += n
                }
                w.finish()
            }
            done = true
            return out
        } finally {
            writer?.release()
            raw.delete()
            if (!done) out.delete()
        }
    }

    /** Decode [file] and add it into [buf] with its first sample at [at] (which may be before the start). */
    private fun lay(file: File, buf: ShortBuffer, at: Long, channels: Int, gain: Float, cancelled: () -> Boolean) {
        var conv: PcmMix.Converter? = null
        var pos = at
        var full = false
        try {
            SoundCodecs.decode(file, { cancelled() || full },
                onFormat = { rate, ch -> if (conv == null) conv = PcmMix.Converter(rate, ch, PcmMix.RATE, channels) },
                onPcm = { pcm, n ->
                    conv?.feed(pcm, n) { o, m ->
                        PcmMix.add(buf, pos, o, m, gain)
                        pos += m
                        // Past the movie's end: nothing more of this sound is wanted.
                        if (pos >= buf.limit()) full = true
                    }
                })
        } catch (c: SoundCodecs.Cancelled) {
            if (cancelled()) throw c
        }
    }
}
