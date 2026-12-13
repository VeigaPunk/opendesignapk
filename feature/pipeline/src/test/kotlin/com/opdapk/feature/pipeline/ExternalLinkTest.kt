package com.opdapk.feature.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalLinkTest {

    @Test
    fun `http and https links pass through unchanged`() {
        assertEquals("https://example.test/path", safeExternalUrl("https://example.test/path"))
        assertEquals("http://example.test", safeExternalUrl("http://example.test"))
    }

    @Test
    fun `a link with credentials is refused`() {
        assertNull(safeExternalUrl("https://user:secret@example.test/x"))
        assertNull(safeExternalUrl("https://@example.test/x"))
    }

    @Test
    fun `a non-http scheme or junk is refused`() {
        assertNull(safeExternalUrl("javascript:alert(1)"))
        assertNull(safeExternalUrl("ftp://example.test/x"))
        assertNull(safeExternalUrl("not a url"))
    }
}
