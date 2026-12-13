package com.opdapk.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationLabelsTest {
    @Test
    fun barShareIsCappedAtTheRailWidth() {
        // A 360 dp phone gives each of four items 90 dp, but the rail is only 80 dp wide; the
        // narrowest surface decides so one measurement serves both layouts.
        assertEquals(80f, OpdNavigationLabels.slotWidthDp(360, 4))
        assertEquals(80f, OpdNavigationLabels.slotWidthDp(1000, 4))
    }

    @Test
    fun narrowWindowsSplitTheirOwnWidth() {
        assertEquals(60f, OpdNavigationLabels.slotWidthDp(240, 4))
        assertEquals(80f, OpdNavigationLabels.slotWidthDp(360, 0))
    }

    @Test
    fun aLabelMustStayInsideTheSlotMinusItsGutters() {
        val slot = OpdNavigationLabels.slotWidthDp(360, 4)
        val gutter = OpdNavigationLabels.LABEL_GUTTER_DP
        assertTrue(OpdNavigationLabels.fits(60f, slot, gutter))
        assertTrue(OpdNavigationLabels.fits(72f, slot, gutter))
        assertFalse(OpdNavigationLabels.fits(73f, slot, gutter))
        assertFalse(OpdNavigationLabels.fits(0f, slot, gutter))
    }
}
