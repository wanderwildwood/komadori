package com.wanderwildwood.komadori

import java.io.File
import java.io.FileOutputStream

/**
 * Small text files written so a reader sees the old content or the new, never half.
 *
 * Written to a staging name in the same directory, forced to disk, then renamed over
 * the target. rename within a directory is atomic; a process killed mid-write leaves
 * only the staging file, which no reader looks at.
 */
object Atomic {
    fun write(target: File, text: String): Boolean = try {
        val staging = File(target.parentFile, "." + target.name + ".tmp")
        FileOutputStream(staging).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (staging.renameTo(target)) true else { staging.delete(); false }
    } catch (t: Throwable) {
        false
    }
}
