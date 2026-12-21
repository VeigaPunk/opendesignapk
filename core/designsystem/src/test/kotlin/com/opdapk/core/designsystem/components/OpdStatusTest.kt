package com.opdapk.core.designsystem.components

import com.opdapk.core.model.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class OpdStatusTest {

    @Test
    fun `both spellings of a cancelled status read the same as a cancelled job`() {
        assertEquals("Cancelled", OpdStatus.label("canceled"))
        assertEquals("Cancelled", OpdStatus.label("cancelled"))
        assertEquals("Cancelled", OpdStatus.label(JobStatus.CANCELED))
        assertEquals(StatusTone.Neutral, OpdStatus.tone("canceled"))
    }

    @Test
    fun `a service status reads as words and an unknown one stays neutral`() {
        assertEquals("Not started", OpdStatus.label("not_started"))
        assertEquals("", OpdStatus.label(null as String?))
        assertEquals(StatusTone.Neutral, OpdStatus.tone("not_started"))
        assertEquals(StatusTone.Neutral, OpdStatus.tone("something_new"))
        assertEquals(StatusTone.Failure, OpdStatus.tone("failed"))
        assertEquals(StatusTone.Active, OpdStatus.tone(" Running "))
        assertEquals(StatusTone.Success, OpdStatus.tone("succeeded"))
    }

    @Test
    fun `an unknown phase is shown as the gateway sent it`() {
        assertEquals("Saving to the gateway", OpdStatus.phase("storing"))
        assertEquals("normalising", OpdStatus.phase("normalising"))
    }

    @Test
    fun `the keyboard only lifts content by the part it covers`() {
        assertEquals(700, imeOverlapPx(imeBottom = 900, spaceBelow = 200))
        assertEquals(0, imeOverlapPx(imeBottom = 0, spaceBelow = 200))
        assertEquals(0, imeOverlapPx(imeBottom = 150, spaceBelow = 200))
    }
}
