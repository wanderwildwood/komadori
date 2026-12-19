package com.wanderwildwood.komadori

import java.util.Locale

/**
 * The exposure lock, written down.
 *
 * A lock lived only in memory. Backgrounding the app and coming back kept it, because
 * the camera is reopened and the lock re-pinned -- but if Android killed the process
 * while it was in the background, the app came back saying "not locked" with nothing
 * to say it ever had been. Measured on the phone: before the kill the line read
 * "23mm - 1/100 - ISO 1519 - focus 88cm - 15 stages pinned"; after it, "not locked".
 *
 * That is the app's whole premise gone silently in the middle of a shoot. The frames
 * already taken were shot under one exposure and the next ones would be shot under
 * whatever auto decides, and the only warning would be the drift figure after the
 * fact -- by which point the rig has moved on.
 *
 * The lock belongs to the sequence, not to the app, so it is written into that
 * sequence's timing.txt beside the frame rate and the holds.
 *
 * Kept as primitives rather than as a [CameraController.Locked] so this can be tested
 * off-device: RggbChannelVector and ColorSpaceTransform are Android types with no
 * behaviour in a JVM unit test.
 */
data class LockRecord(
    /** The physical camera the lock was harvested on. Restoring it onto another lens
     *  would pin one sensor's exposure and focus distance onto a different one. */
    val lensId: String,
    val exposureNs: Long,
    val iso: Int,
    val focusDistance: Float,
    /** Four white-balance gains, or null if the device reported none. */
    val gains: List<Float>?,
    /** Nine rationals as eighteen ints: numerator, denominator, numerator, ... */
    val transform: List<Int>?,
    val postRawBoost: Int?,
    val antibanding: Int?,
    /**
     * Held by the camera's own exposure and colour locks, on a lens without manual
     * sensor control (see [CameraHold]). There are no numbers to pin: the shutter and
     * ISO are only what the camera reported when it took the hold, or 0, and putting
     * it back means taking a new hold on the scene.
     */
    val heldByCamera: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        val o = other as? LockRecord ?: return false
        return lensId == o.lensId && exposureNs == o.exposureNs && iso == o.iso &&
            focusDistance == o.focusDistance && gains == o.gains &&
            transform == o.transform && postRawBoost == o.postRawBoost &&
            antibanding == o.antibanding && heldByCamera == o.heldByCamera
    }

    override fun hashCode(): Int = listOf<Any?>(
        lensId, exposureNs, iso, focusDistance, gains, transform, postRawBoost, antibanding,
        heldByCamera,
    ).hashCode()

    companion object {
        const val KEY = "lock="

        /**
         * One line, `lock=` then semicolon-separated fields.
         *
         * Floats are formatted in [Locale.US] deliberately. "%f".format follows the
         * device locale, and a comma-decimal locale would write a focus distance that
         * reads back as two fields -- the same fault that once put a comma into an
         * ffmpeg duration and made it two arguments.
         */
        fun encode(r: LockRecord): String {
            // A camera's hold is version 2, so 0.33.0 and earlier, which know only 1,
            // refuse it rather than pinning its reported numbers on a lens that cannot
            // take them. A pinned lock is written exactly as before.
            if (r.heldByCamera) return KEY + listOf(
                "v=2",
                "lens=${r.lensId}",
                "exp=${r.exposureNs}",
                "iso=${r.iso}",
                "focus=${String.format(Locale.US, "%.6f", r.focusDistance)}",
                "held=camera",
            ).joinToString(";")
            val parts = mutableListOf(
                "v=1",
                "lens=${r.lensId}",
                "exp=${r.exposureNs}",
                "iso=${r.iso}",
                "focus=${String.format(Locale.US, "%.6f", r.focusDistance)}",
            )
            r.gains?.let { g ->
                parts += "gains=" + g.joinToString(",") { String.format(Locale.US, "%.6f", it) }
            }
            r.transform?.let { t -> parts += "xform=" + t.joinToString(",") }
            r.postRawBoost?.let { parts += "boost=$it" }
            r.antibanding?.let { parts += "band=$it" }
            return KEY + parts.joinToString(";")
        }

        /**
         * Null for anything that is not a well-formed record.
         *
         * timing.txt is a plain text file on a removable-feeling volume that the
         * animator can edit, and a half-written one is exactly what a full card
         * leaves. A lock restored from nonsense would pin nonsense, so the required
         * fields must all be present and parse, and a version this build does not
         * know is refused rather than guessed at.
         */
        fun decode(line: String): LockRecord? {
            if (!line.startsWith(KEY)) return null
            val kv = line.removePrefix(KEY).split(";")
                .mapNotNull { p ->
                    val i = p.indexOf('='); if (i <= 0) null else p.take(i) to p.substring(i + 1)
                }.toMap()
            val held = when (kv["v"]) {
                "1" -> false
                // Version 2 is a camera's hold and nothing else.
                "2" -> if (kv["held"] == "camera") true else return null
                else -> return null
            }
            val lens = kv["lens"]?.takeIf { it.isNotEmpty() } ?: return null
            val exp = kv["exp"]?.toLongOrNull() ?: return null
            val iso = kv["iso"]?.toIntOrNull() ?: return null
            val focus = kv["focus"]?.toFloatOrNull() ?: return null
            if (focus < 0f) return null
            // A hold's numbers are only what the camera reported, and a camera without
            // manual control may report none: 0 there is absence, not corruption.
            if (held) {
                if (exp < 0L || iso < 0) return null
                return LockRecord(lens, exp, iso, focus, null, null, null, null, heldByCamera = true)
            }
            if (exp <= 0L || iso <= 0) return null
            // Optional, but wrong-length is corruption rather than absence: four gains
            // or none, nine rationals or none. A short list pinned partly.
            val gains = kv["gains"]?.split(",")?.mapNotNull { it.toFloatOrNull() }
                ?.takeIf { it.size == 4 }
            val xform = kv["xform"]?.split(",")?.mapNotNull { it.toIntOrNull() }
                ?.takeIf { it.size == 18 }
            return LockRecord(
                lensId = lens,
                exposureNs = exp,
                iso = iso,
                focusDistance = focus,
                gains = gains,
                transform = xform,
                postRawBoost = kv["boost"]?.toIntOrNull(),
                antibanding = kv["band"]?.toIntOrNull(),
            )
        }

        /** "1/100s, ISO 1519" -- for saying what is being restored. */
        fun describe(r: LockRecord): String {
            val shutter = if (r.exposureNs <= 0) "?" else {
                val denom = 1_000_000_000.0 / r.exposureNs
                if (denom >= 1.0) "1/${denom.toInt()}" else "%.1fs".format(Locale.US, r.exposureNs / 1e9)
            }
            return "$shutter, ISO ${r.iso}"
        }
    }
}
