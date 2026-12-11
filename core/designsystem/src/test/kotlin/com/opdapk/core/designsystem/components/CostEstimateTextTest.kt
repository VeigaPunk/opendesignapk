package com.opdapk.core.designsystem.components

import com.opdapk.core.model.CostEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CostEstimateTextTest {

    @Test
    fun unknownOrAbsentEstimateProducesNoNumericLabel() {
        assertNull(CostEstimateText.amount(null))
        assertNull(CostEstimateText.amount(CostEstimate(kind = "unknown")))
        assertNull(CostEstimateText.amount(CostEstimate(kind = "unknown", min = 0.0, max = 0.0)))
        assertNull(CostEstimateText.provenance(CostEstimate(kind = "unknown")))
        assertNull("a fixed estimate without an amount is missing, not zero", CostEstimateText.amount(CostEstimate(kind = "fixed")))
        assertNull(CostEstimateText.provenance(CostEstimate(kind = "fixed")))

        val fixed = CostEstimateText.amount(CostEstimate(kind = "fixed", min = 0.04))
        assertNotNull(fixed)
        assertTrue(fixed!!.contains("0.04"))
        assertEquals("Published amount.", CostEstimateText.provenance(CostEstimate(kind = "fixed", min = 0.04)))
    }

    @Test
    fun rangeKeepsBothBounds() {
        val range = CostEstimate(kind = "range", min = 0.02, max = 0.05, unit = "image")
        val text = CostEstimateText.amount(range)
        assertNotNull(text)
        assertTrue("lower bound missing from $text", text!!.contains("0.02"))
        assertTrue("upper bound missing from $text", text.contains("0.05"))
        assertTrue("unit missing from $text", text.contains("image"))
        assertEquals("Published range, not a quote.", CostEstimateText.provenance(range))
    }

    @Test
    fun incompleteRangeDoesNotPretendToBeComplete() {
        val partial = CostEstimate(kind = "range", min = 0.02)
        val text = CostEstimateText.amount(partial)
        assertNotNull(text)
        assertTrue(text!!.contains("0.02"))
        assertTrue(text.contains("upper bound not published"))
    }
}
