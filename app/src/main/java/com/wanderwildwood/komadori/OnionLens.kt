package com.wanderwildwood.komadori

import android.media.ExifInterface
import java.io.File

/**
 * Which lens the onion skin's frames were shot on, so the onion cannot pass for the
 * live picture (12-15). Switched from the 14mm to the 75mm, a full-strength ghost of
 * the 14mm frame lay over the live 75mm picture and the switch looked as if it had
 * done nothing. Now a ghost from another lens is drawn faint and the status line
 * says which lens it came from.
 *
 * The lens is read from the frame itself, and turning a frame upright keeps what the
 * camera wrote. Some cameras write the 35mm-equivalent focal length (the Xiaomi);
 * others only the lens's real one (the test Kompakt and the Pixel), which is matched
 * to this phone's own lenses. A frame with neither (imported) is taken as unknown
 * and changes nothing.
 */
object OnionLens {
    /** The 35mm-equivalent focal length [f] was shot at, or null when it does not say. */
    fun of(f: File, lenses: List<Pair<Float, Int>> = emptyList()): Int? = runCatching {
        val x = ExifInterface(f.absolutePath)
        x.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it > 0 }
            ?: match(x.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0), lenses)
    }.getOrNull()

    /**
     * The 35mm-equivalent of the lens among [lenses] (real focal length to equivalent)
     * whose real focal length is [mm], within 5%; null for none.
     */
    fun match(mm: Double, lenses: List<Pair<Float, Int>>): Int? {
        if (mm <= 0.0) return null
        return lenses.filter { (f, _) -> f > 0f && kotlin.math.abs(f - mm) <= f * 0.05 }
            .minByOrNull { (f, _) -> kotlin.math.abs(f - mm) }?.second
    }

    /**
     * Whether a frame at [frameMm] is from another lens than the live one at [liveMm].
     * Apart by more than a sixth, so a lens whose own label and written value differ
     * by rounding (23 against 24) is still the same lens, and the closest two real
     * lenses on a phone (23 and 75, or even 24 and 35) are not.
     */
    fun other(frameMm: Int?, liveMm: Int?): Boolean {
        if (frameMm == null || liveMm == null || frameMm <= 0 || liveMm <= 0) return false
        val lo = minOf(frameMm, liveMm); val hi = maxOf(frameMm, liveMm)
        return hi > lo * 7 / 6.0
    }

    /** How strong a ghost from another lens is drawn, as a share of the onion's own strength. */
    const val FADED = 0.3f
}
