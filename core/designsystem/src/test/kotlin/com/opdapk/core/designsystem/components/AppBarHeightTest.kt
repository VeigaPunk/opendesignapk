package com.opdapk.core.designsystem.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class AppBarHeightTest {
    @Test
    fun barHeightFollowsTheFontScale() {
        assertEquals(64.dp, opdTopBarExpandedHeightDp(1f))
        assertEquals(96.dp, opdTopBarExpandedHeightDp(1.5f))
        assertEquals(128.dp, opdTopBarExpandedHeightDp(2f))
    }

    @Test
    fun barHeightStaysInsideTheSupportedScaleRange() {
        assertEquals(64.dp, opdTopBarExpandedHeightDp(0.85f))
        assertEquals(128.dp, opdTopBarExpandedHeightDp(2.4f))
    }

    @Test
    fun theDefaultHeightIsThePlatformBarHeight() {
        assertEquals(opdDefaultTopBarHeight, opdTopBarExpandedHeightDp(1f))
        assertEquals(64.dp, opdDefaultTopBarHeight)
    }
}
