package com.opdapk.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pairing link that arrives without its address or its code must ask for the form instead of
 * leaving an empty one, so the rule that decides this is pinned here.
 */
class PairingLinkSupportTest {

    @Test
    fun `a complete link needs no notice`() {
        assertNull(pairingLinkProblem("https://studio.local:8790", "12345678"))
        assertNull(pairingLinkProblem("  http://10.0.2.2:8790  ", "00000001"))
    }

    @Test
    fun `a link without a code asks for the form`() {
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem("https://studio.local:8790", null))
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem("https://studio.local:8790", ""))
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem("https://studio.local:8790", "   "))
    }

    @Test
    fun `a link without an address asks for the form`() {
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem(null, "12345678"))
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem("", "12345678"))
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem("   ", "12345678"))
    }

    @Test
    fun `an empty link asks for the form`() {
        assertEquals(PAIRING_LINK_INCOMPLETE, pairingLinkProblem(null, null))
    }

    @Test
    fun `the code field says how much of the code is missing`() {
        assertTrue(pairingCodeHint("").startsWith("Run opdgw pair"))
        assertEquals("3 more digits", pairingCodeHint("12345"))
        assertEquals("1 more digit", pairingCodeHint("1234567"))
        assertEquals("All 8 digits entered.", pairingCodeHint("12345678"))
    }
}
