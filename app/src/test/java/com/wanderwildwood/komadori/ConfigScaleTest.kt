package com.wanderwildwood.komadori

import android.util.TypedValue
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigScaleTest {

    private val usual = ConfigScale.Metrics(density = 2f, scaledDensity = 2f)
    private val bigFont = ConfigScale.Metrics(density = 2f, scaledDensity = 2.6f)
    private val bigDisplay = ConfigScale.Metrics(density = 2.5f, scaledDensity = 2.5f)

    @Test fun `a larger font moves sp text and leaves dp text and dimensions alone`() {
        assertEquals(1.3f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_SP, usual, bigFont), 1e-6f)
        assertEquals(1f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_DIP, usual, bigFont), 1e-6f)
        assertEquals(1f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_PX, usual, bigFont), 1e-6f)
    }

    @Test fun `a larger display size moves every kind of text with the density`() {
        assertEquals(1.25f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_SP, usual, bigDisplay), 1e-6f)
        assertEquals(1.25f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_DIP, usual, bigDisplay), 1e-6f)
        assertEquals(1.25f, ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_PX, usual, bigDisplay), 1e-6f)
    }

    @Test fun `text is written back in its own unit, so sp stays sp for the next change`() {
        // 13sp at the usual scale is 26 px; at the larger font it is 33.8 px, which is 13sp again.
        val px = 26f * ConfigScale.textFactor(TypedValue.COMPLEX_UNIT_SP, usual, bigFont)
        assertEquals(13f, ConfigScale.inUnit(px, TypedValue.COMPLEX_UNIT_SP, bigFont), 1e-4f)
        assertEquals(12f, ConfigScale.inUnit(30f, TypedValue.COMPLEX_UNIT_DIP, bigDisplay), 1e-4f)
        assertEquals(30f, ConfigScale.inUnit(30f, TypedValue.COMPLEX_UNIT_PX, bigDisplay), 1e-4f)
    }

    @Test fun `match_parent, wrap_content and a weight's zero are never scaled`() {
        assertEquals(-1, ConfigScale.scaled(-1, 1.25f))
        assertEquals(-2, ConfigScale.scaled(-2, 1.25f))
        assertEquals(0, ConfigScale.scaled(0, 1.25f))
        assertEquals(50, ConfigScale.scaled(40, 1.25f))
    }

    @Test fun `a negative margin moves with the density like any other`() {
        assertEquals(-10, ConfigScale.signed(-8, 1.25f))
        assertEquals(10, ConfigScale.signed(8, 1.25f))
        assertEquals(-8, ConfigScale.signed(-8, 1f))
    }
}
