package com.wanderwildwood.komadori

/**
 * Where a title card's words go: wrapped to the box and sized as large as fits.
 *
 * Pure, with the text measurement passed in, so the fitting can be tested off the
 * phone against a measure whose answers are known. On the phone the measure is a
 * Paint's.
 */
object CardLayout {

    /** The chosen text size and the lines at that size. */
    data class Fit(val size: Float, val lines: List<String>)

    /** Line pitch as a multiple of the text size. */
    const val LINE_HEIGHT = 1.25f

    /** The share of the frame's width and height kept clear around the text. */
    const val MARGIN = 0.1f

    /**
     * [text] wrapped so no line is wider than [maxWidth], breaking at spaces and
     * keeping the animator's own line breaks. A word wider than the box on its own
     * still gets its own line -- it cannot be broken -- and [fit] shrinks the size
     * until it is not.
     */
    fun wrap(text: String, maxWidth: Float, measure: (String) -> Float): List<String> {
        val out = mutableListOf<String>()
        for (para in text.trim().split('\n')) {
            val words = para.trim().split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) { out.add(""); continue }
            var line = words[0]
            for (w in words.drop(1)) {
                val tryLine = "$line $w"
                if (measure(tryLine) <= maxWidth) line = tryLine
                else { out.add(line); line = w }
            }
            out.add(line)
        }
        return out
    }

    /**
     * The largest whole text size between [minSize] and [maxSize] at which [text]
     * fits a [boxW] x [boxH] box, and its lines. [measureAt] gives a string's width
     * at a size. Falls back to [minSize] when nothing fits, so an over-long card
     * still renders, small, rather than not at all.
     */
    fun fit(
        text: String,
        boxW: Float,
        boxH: Float,
        minSize: Float,
        maxSize: Float,
        measureAt: (String, Float) -> Float,
    ): Fit {
        fun attempt(size: Float): List<String>? {
            val lines = wrap(text, boxW) { measureAt(it, size) }
            if (lines.any { measureAt(it, size) > boxW }) return null
            if (lines.size * size * LINE_HEIGHT > boxH) return null
            return lines
        }
        var lo = minSize.toInt().coerceAtLeast(1)
        var hi = maxSize.toInt().coerceAtLeast(lo)
        var best: Fit? = null
        // Larger text never fits where smaller did not, so the boundary can be found
        // by halving rather than by trying every size.
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val lines = attempt(mid.toFloat())
            if (lines != null) { best = Fit(mid.toFloat(), lines); lo = mid + 1 } else hi = mid - 1
        }
        return best ?: Fit(minSize, wrap(text, boxW) { measureAt(it, minSize) })
    }

    /** Baselines for [count] lines of [size] centred in a frame [h] high. */
    fun baselines(count: Int, size: Float, h: Float): List<Float> {
        val pitch = size * LINE_HEIGHT
        val top = (h - count * pitch) / 2f
        // The baseline sits about four fifths of the way down each line's pitch.
        return (0 until count).map { top + it * pitch + size }
    }
}
