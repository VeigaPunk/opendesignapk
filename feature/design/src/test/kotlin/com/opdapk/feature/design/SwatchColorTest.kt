package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Palette entries arrive the way CSS writes them: six hex digits are `#RRGGBB`, eight are
 * `#RRGGBBAA`. An eight-digit value whose channel order is misread paints the alpha byte as red.
 */
class SwatchColorTest {

    @Test
    fun eightDigitsAreRgba() {
        val color = swatchColor("#11223344")!!
        assertEquals(0x11 / 255f, color.red, 0.001f)
        assertEquals(0x22 / 255f, color.green, 0.001f)
        assertEquals(0x33 / 255f, color.blue, 0.001f)
        assertEquals(0x44 / 255f, color.alpha, 0.001f)
    }

    @Test
    fun sixDigitsAreOpaque() {
        val color = swatchColor("#ff0000")!!
        assertEquals(1f, color.red, 0.001f)
        assertEquals(0f, color.green, 0.001f)
        assertEquals(0f, color.blue, 0.001f)
        assertEquals(1f, color.alpha, 0.001f)
    }

    @Test
    fun malformedEntriesHaveNoColour() {
        assertNull(swatchColor("nope"))
        assertNull(swatchColor("#12345"))
    }
}
