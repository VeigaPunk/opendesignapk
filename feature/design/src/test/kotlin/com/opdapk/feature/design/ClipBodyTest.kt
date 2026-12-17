package com.opdapk.feature.design

import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The `POST /clip` body a project-scoped or standalone clip sends. */
class ClipBodyTest {

    @Test
    fun clipBodyTargetsAnExistingProjectAndDropsBlankFields() {
        val body = buildClipBody(
            url = " https://example.com/page ",
            title = "  Example  ",
            html = "   ",
            projectId = " p1 ",
            newProjectName = "Ignored name",
        )
        assertEquals("https://example.com/page", body.string("url"))
        assertEquals("Example", body.string("title"))
        assertFalse(body.containsKey("html"))
        val target = body.obj("target")
        assertEquals("p1", target?.string("projectId"))
        assertFalse(target!!.containsKey("newProjectName"))
    }

    @Test
    fun clipBodyUsesNewProjectNameWhenNoProjectAndIncludesPastedHtml() {
        val body = buildClipBody(
            url = "https://example.com/page",
            title = " ",
            html = "<h1>Hi</h1>",
            projectId = null,
            newProjectName = "  Landing page  ",
        )
        assertFalse(body.containsKey("title"))
        assertEquals("<h1>Hi</h1>", body.string("html"))
        assertEquals("Landing page", body.obj("target")?.string("newProjectName"))
        assertFalse(body.obj("target")!!.containsKey("projectId"))

        val bare = buildClipBody("https://example.com", "", "", "  ", "  ")
        assertFalse(bare.containsKey("target"))
        assertFalse(bare.containsKey("title"))
        assertFalse(bare.containsKey("html"))
    }
}
