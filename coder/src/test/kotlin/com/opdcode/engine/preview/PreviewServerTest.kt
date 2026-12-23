package com.opdcode.engine.preview

import com.opdcode.engine.files.ProjectFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewServerTest {
    @get:Rule val temp = TemporaryFolder()

    private var network = false
    private val files by lazy { ProjectFiles(File(temp.root, "files")) }
    private val server by lazy { PreviewServer("Ab1", files) { network } }

    @Before fun fill() {
        File(temp.root, "keys.json").writeText("secret")
        listOf("index.html", "about.html", "docs/index.html", "css/my site.css", "app.mjs").forEach { files.write(it, it) }
    }

    private fun get(url: String, method: String = "GET", mainFrame: Boolean = false) = server.decide(url, method, mainFrame)
    private fun served(url: String) = (get(url) as PreviewDecision.Serve).response
    private fun body(path: String) = served(server.origin + path).body.readBytes().decodeToString()

    @Test fun `pages, folders and encoded names are found`() {
        assertEquals("index.html", body("/"))
        assertEquals("about.html", body("/about"))
        assertEquals("docs/index.html", body("/docs/"))
        assertEquals("css/my site.css", served(server.url("css/my site.css")).body.readBytes().decodeToString())
        assertEquals("text/javascript", served(server.url("app.mjs")).mime)
        assertEquals("index.html", body("/index.html?x=1#top"))
        assertEquals(404, served(server.url("nope.png")).status)
    }

    @Test fun `nothing outside the project is served`() {
        listOf("/../keys.json", "/%2e%2e/keys.json", "/..%2fkeys.json", "/css/%2e%2e/%2e%2e/keys.json", "//etc/hosts").forEach { path ->
            val response = served(server.origin + path)
            assertEquals(path, 404, response.status)
            assertFalse(path, "secret" in response.body.readBytes().decodeToString())
        }
        assertEquals(405, (get(server.url("index.html"), method = "POST") as PreviewDecision.Serve).response.status)
    }

    @Test fun `only listed hosts are reachable until the person allows more`() {
        val cdn = "https://cdn.jsdelivr.net/npm/x"
        val other = "https://example.com/data.json"
        assertEquals(PreviewDecision.Network, get(cdn))
        assertEquals(403, served(other).status)
        network = true
        assertEquals(PreviewDecision.Network, get(other))
        listOf("http://example.com/a", "https://192.168.1.1/admin", "https://localhost/x", "file:///data/data/com.opdcode/files/keys.json", "content://x/y")
            .forEach { assertEquals(it, 403, served(it).status) }
        assertTrue("a page may not send the preview itself elsewhere", get(other, mainFrame = true) is PreviewDecision.Serve)
    }

    @Test fun `the policy goes out with every answer`() {
        fun directive(name: String) = served(server.origin + "/").headers.getValue("Content-Security-Policy")
            .split(";").map { it.trim() }.first { it.startsWith("$name ") }
        assertEquals("connect-src 'self' data: blob:", directive("connect-src"))
        assertEquals("img-src 'self' data: blob:", directive("img-src"))
        assertTrue("https://unpkg.com" in directive("script-src"))
        assertEquals("form-action 'self'", directive("form-action"))
        network = true
        assertTrue("https:" in directive("connect-src"))
        assertFalse("http:" in directive("connect-src").split(" "))
    }

    @Test fun `projects do not share an origin`() {
        assertNotEquals(server.origin, PreviewServer("ab2", files) { false }.origin)
        assertTrue(server.origin.endsWith(".invalid"))
        assertTrue(server.isOwn(server.url("about.html")))
        assertFalse(server.isOwn("https://p-ab1.opdcode.invalid.evil.com/"))
        assertEquals("docs/index.html", server.pathOf(server.origin + "/docs/"))
    }

    @Test fun `the start page is guessed when there is no index`() {
        assertEquals("landing.html", PreviewServer.entryPage(listOf("css/a.css", "landing.html")))
        assertEquals("site/index.html", PreviewServer.entryPage(listOf("site/a.html", "site/index.html")))
        assertEquals(null, PreviewServer.entryPage(listOf("readme.md")))
    }
}
