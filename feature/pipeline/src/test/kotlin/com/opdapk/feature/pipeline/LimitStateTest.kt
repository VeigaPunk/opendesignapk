package com.opdapk.feature.pipeline

import org.junit.Assert.assertEquals
import org.junit.Test

class LimitStateTest {
    @Test
    fun overLimitLabelReportsTheExcessNotTheArithmetic() {
        assertEquals(
            "129 of 128 characters — 1 character over the limit",
            LimitState(used = 129, limit = 128).label,
        )
        assertEquals(
            "130 of 128 characters — 2 characters over the limit",
            LimitState(used = 130, limit = 128).label,
        )
    }
}
