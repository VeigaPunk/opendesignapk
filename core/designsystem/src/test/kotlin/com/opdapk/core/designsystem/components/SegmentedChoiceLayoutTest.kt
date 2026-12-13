package com.opdapk.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentedChoiceLayoutTest {
    @Test
    fun equalSharesWhenEveryLabelFitsItsShare() {
        assertEquals(
            SegmentedChoiceLayout.Equal,
            chooseSegmentedChoiceLayout(
                requiredWidthsDp = listOf(90f, 60f, 60f),
                slotWidthDp = 100f,
                rowWidthDp = 300f,
            ),
        )
    }

    @Test
    fun intrinsicWidthsWhenEqualSharesWouldCutALabel() {
        // "System" needs 120 dp but an equal share is 100 dp; the row still fits its 300 dp.
        assertEquals(
            SegmentedChoiceLayout.Intrinsic,
            chooseSegmentedChoiceLayout(
                requiredWidthsDp = listOf(120f, 60f, 60f),
                slotWidthDp = 100f,
                rowWidthDp = 300f,
            ),
        )
    }

    @Test
    fun compactWhenEvenTheIntrinsicRowOverflows() {
        assertEquals(
            SegmentedChoiceLayout.Compact,
            chooseSegmentedChoiceLayout(
                requiredWidthsDp = listOf(150f, 120f, 120f),
                slotWidthDp = 100f,
                rowWidthDp = 300f,
            ),
        )
    }

    @Test
    fun noOptionsNeedsNoSpecialLayout() {
        assertEquals(
            SegmentedChoiceLayout.Equal,
            chooseSegmentedChoiceLayout(
                requiredWidthsDp = emptyList(),
                slotWidthDp = 100f,
                rowWidthDp = 300f,
            ),
        )
    }
}
