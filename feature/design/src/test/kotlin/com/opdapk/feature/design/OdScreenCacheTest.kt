package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The in-memory screen cache answers only the gateway client that filled it. */
class OdScreenCacheTest {

    @Test
    fun anotherGatewayNeverSeesThePreviousGatewaysAnswers() {
        val first = Any()
        val second = Any()
        OdScreenCache.put(first, "projects", listOf("first gateway's project"))
        assertEquals(listOf("first gateway's project"), OdScreenCache.get<List<String>>(first, "projects"))

        assertNull(OdScreenCache.get<List<String>>(second, "projects"))
        // Coming back to the first client after a different one asked does not resurrect old rows.
        assertNull(OdScreenCache.get<List<String>>(first, "projects"))
    }
}
