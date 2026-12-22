package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileLabelsTest {

    @Test
    fun `a type is named once`() {
        assertEquals("HTML", fileTypeLabel("html", "text/html; charset=utf-8"))
        assertEquals("CSS", fileTypeLabel("code", "text/css"))
        assertEquals("Markdown", fileTypeLabel("text", "text/markdown"))
        assertEquals("PNG image", fileTypeLabel("image", "image/png"))
        assertEquals("SVG image", fileTypeLabel("image", "image/svg+xml"))
        assertEquals("MOV video", fileTypeLabel("video", "video/quicktime"))
        assertEquals("MP3 audio", fileTypeLabel(null, "audio/mpeg"))
        assertEquals("JavaScript", fileTypeLabel("code", "application/x-javascript"))
    }

    @Test
    fun `an unknown content type falls back to the kind, then to itself`() {
        assertEquals("Code", fileTypeLabel("code", "text/x-python"))
        assertEquals("Design file", fileTypeLabel("design_file", "application/octet-stream"))
        assertEquals("Binary", fileTypeLabel("binary", null))
        assertEquals("text/x-python", fileTypeLabel(" ", "text/x-python"))
        assertNull(fileTypeLabel(null, "application/octet-stream"))
        assertNull(fileTypeLabel(null, ""))
    }

    @Test
    fun `details join the type and the size`() {
        assertEquals("HTML · 18 KB", fileDetails("html", "text/html", 18 * 1024L))
        assertEquals("Folder", fileDetails(null, null, null, isDirectory = true))
        assertEquals("", fileDetails(null, null, null))
    }
}
