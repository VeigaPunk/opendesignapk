package com.opdcode.engine.preview

import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunnerTest {
    @get:Rule val temp = TemporaryFolder()

    private var network = false
    private val files by lazy { ProjectFiles(File(temp.root, "files")) }
    private val server by lazy { PreviewServer("Ab1", files) { network } }

    private fun served(path: String) = (server.decide(server.origin + path, "GET", false) as PreviewDecision.Serve).response
    private fun body(path: String) = served(path).body.readBytes().decodeToString()

    @Test fun `the best thing to open comes first`() {
        assertEquals(listOf("index.html", "about.html", "tool.py", "README.md"), Runner.offers(listOf("README.md", "about.html", "app.js", "index.html", "tool.py")))
        assertEquals(
            listOf("main.py", "helper.py", "src/app.py", "test_main.py", "logo.svg", "README.md", "docs/a.md"),
            Runner.offers(listOf("docs/a.md", "helper.py", "logo.svg", "main.py", "README.md", "src/app.py", "test_main.py")),
        )
        assertEquals("a try-out script comes last", listOf("expenses.py", "_smoke.py"), Runner.offers(listOf("_smoke.py", "expenses.py")))
        assertTrue(Runner.offers(listOf("Main.kt", "data.csv")).isEmpty())
    }

    @Test fun `a program opens on the page that runs it`() {
        files.write("my tools/a&b.py", "print(1)")
        val url = server.showUrl("my tools/a&b.py")
        assertTrue(url, url.endsWith("/.opd/run.html?file=my%20tools%2Fa%26b.py"))
        assertEquals("my tools/a&b.py", server.pathOf(url))
        assertEquals(server.url("index.html"), server.showUrl("index.html"))
        val page = served("/.opd/run.html?file=x.py")
        assertEquals("text/html", page.mime)
        assertTrue("run.js" in page.body.readBytes().decodeToString())
        assertTrue("connect-src 'self' https://cdn.jsdelivr.net https://esm.sh;" in page.headers.getValue("Content-Security-Policy"))
    }

    @Test fun `the runner's own files are complete and everything else is refused`() {
        val names = listOf("run.js", "worker.js") + listOf("project", "process", "fs", "fs-promises", "readline", "readline-promises").map { "node/$it.js" }
        names.forEach { assertEquals(it, 200, served("/.opd/$it").status) }
        listOf("nope.js", "../keys.json", "raw/../../keys.json", "raw/missing.py", "%2e%2e/%2e%2e/build.gradle", "node").forEach { assertEquals(it, 404, served("/.opd/$it").status) }
    }

    @Test fun `a program gets the list of files, their bytes and the network rule`() {
        files.write("data/in.csv", "a,b")
        network = true
        val list = parseJson(body("/.opd/files.json"))
        assertEquals(true, list.at("network").flag)
        assertEquals("data/in.csv", list.at("files").arr!!.single().at("path").text)
        assertEquals("a,b", body("/.opd/raw/data/in.csv"))
        assertTrue("https: wss:" in served("/.opd/worker.js").headers.getValue("Content-Security-Policy"))
    }

    @Test fun `imports of packages and Node modules become addresses`() {
        files.write("app.js", "")
        val source = """
            import fs from 'node:fs';
            import { join } from "path";
            import { helper } from './helper.js';
            import 'side-effect';
            export * from "@scope/pkg/sub";
            const later = await import('lodash@4');
            const text = "from here to there";
        """.trimIndent()
        val expected = """
            import fs from '/.opd/node/fs.js';
            import { join } from "https://esm.sh/path";
            import { helper } from './helper.js';
            import 'https://esm.sh/side-effect';
            export * from "https://esm.sh/@scope/pkg/sub";
            const later = await import('https://esm.sh/lodash@4');
            const text = "from here to there";
        """.trimIndent()
        assertEquals(expected, Runner.withPackages(source))
        files.write("app.js", source)
        assertEquals(expected, body("/.opd/src/app.js"))
        assertFalse("the page itself still gets the file as written", "esm.sh" in body("/app.js"))
    }

    @Test fun `from in strings comments and template literals is left alone`() {
        val source = """
            const row = { "from": "alice", from: 'bob', "to": "carol" };
            const json = '{"from":"dan","from":"' + "'eve'" + '}';
            const note = "received from 'server'";
            const single = 'borrowed from "library"';
            const dynamic = "import('not-a-package') and import('other')";
            // import fake from 'commented-out'
            // from 'comment-prose'
            /* export * from 'block-comment' */
            const template = `received from 'server' and import('tpl-pkg')`;
            const multi = `
            import nope from 'inside-template'
            import 'inside-template-side'
            `;
            import {
              a,
              b
            } from "multi-line-pkg";
            export { a } from 're-export';
        """.trimIndent()
        val result = Runner.withPackages(source)
        val expected = source
            .replace("\"multi-line-pkg\"", "\"https://esm.sh/multi-line-pkg\"")
            .replace("'re-export'", "'https://esm.sh/re-export'")
        assertEquals(expected, result)
        assertFalse("esm.sh" in result.substringBefore("import {\n"))
    }
}
