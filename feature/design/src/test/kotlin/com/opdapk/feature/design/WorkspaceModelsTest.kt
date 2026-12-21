package com.opdapk.feature.design

import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.parseObject
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Total parsing of the workspace payloads: files, previews, versions, messages, notices and Figma results. */
class WorkspaceModelsTest {

    @Test
    fun conversationsAcceptWrappedItemsAndBareArrays() {
        val wrapped = parseObject("""{"conversations":[{"id":"c1","title":"One","messageCount":2}]}""")
        assertEquals(listOf("c1"), wrapped.conversations().map { it.id })
        assertEquals(2, wrapped.conversations().single().messageCount)

        val items = parseObject("""{"items":[{"id":"c2"}]}""")
        assertEquals(listOf("c2"), items.conversations().map { it.id })

        val bare = Json.parseToJsonElement("""[{"id":"c3"},{"id":"c4"}]""")
        assertEquals(listOf("c3", "c4"), bare.conversations().map { it.id })

        assertEquals("c5", parseObject("""{"conversation":{"id":"c5","title":"New"}}""").conversation()?.id)
        assertEquals("c6", parseObject("""{"id":"c6"}""").conversation()?.id)
        assertNull(parseObject("""{"ok":true}""").conversation())
    }

    @Test
    fun messagesAcceptWrappedBareAndSingleShapes() {
        val wrapped = parseObject(
            """{"messages":[{"id":"m1","role":"user","content":"hi"},
               {"id":"m2","role":"assistant","content":"hello","agentName":"Ada","runId":"r1"}]}""",
        )
        val messages = wrapped.messages()
        assertEquals(2, messages.size)
        assertTrue(messages[0].isUser)
        assertTrue(messages[1].isAssistant)
        assertEquals("Ada", messages[1].roleLabel)
        assertEquals("r1", messages[1].runId)

        assertEquals(1, Json.parseToJsonElement("""[{"id":"m1","role":"user","content":"x"}]""").messages().size)
        assertEquals(1, parseObject("""{"message":{"id":"m1","role":"user","content":"x"}}""").messages().size)
        assertEquals(1, parseObject("""{"id":"m1","role":"user","content":"x"}""").messages().size)
        assertTrue(parseObject("""{"ok":true}""").messages().isEmpty())
    }

    @Test
    fun textPreviewDistinguishesEditableTextBinaryAndTruncated() {
        val html = parseObject(
            """{"text":"<h1>x</h1>","truncated":false,"size":11,"limit":262144,"mime":"text/html","kind":"html"}""",
        ).fileTextPreview()
        assertTrue(html.editable)
        assertFalse(html.isBinary)
        assertEquals("<h1>x</h1>", html.text)

        val image = parseObject(
            """{"text":"�PNG","truncated":false,"size":100,"mime":"image/png","kind":"image"}""",
        ).fileTextPreview()
        assertTrue(image.isBinary)
        assertFalse(image.editable)

        val octet = parseObject("""{"text":"","truncated":false,"mime":"application/octet-stream"}""").fileTextPreview()
        assertTrue(octet.isBinary)

        val truncated = parseObject(
            """{"text":"part","truncated":true,"size":900000,"mime":"text/plain","kind":"text"}""",
        ).fileTextPreview()
        assertTrue(truncated.truncated)
        assertFalse(truncated.editable)

        val powered = parseObject(
            """{"text":"<script>","truncated":false,"mime":"text/html","poweredPreview":{"required":true,"scannedBytes":10}}""",
        ).fileTextPreview()
        assertTrue(powered.poweredPreviewRequired)
    }

    @Test
    fun fileVersionsAndRestoreAnswerParse() {
        val answer = parseObject(
            """{"file":{"name":"index.html","path":"index.html"},"versions":[
               {"id":"v2","fileName":"index.html","version":2,"label":"Redesign","createdAt":1700000000000,
                "source":"ai","prompt":"make it red","size":2048,"current":true},
               {"id":"v1","version":1,"source":"manual","current":false}]}""",
        )
        val versions = answer.fileVersions()
        assertEquals(2, versions.size)
        assertEquals("Redesign", versions[0].title)
        assertEquals("Ai", versions[0].sourceLabel)
        assertEquals("make it red", versions[0].prompt)
        assertTrue(versions[0].current)
        assertEquals("Version 1", versions[1].title)
        assertEquals("Manual", versions[1].sourceLabel)

        val restored = parseObject(
            """{"file":{"name":"index.html"},"version":{"id":"v3","version":3},
               "versionWarning":{"code":"PROJECT_FILE_VERSION_CAPTURE_FAILED","message":"History capture failed."}}""",
        )
        assertEquals("v3", restored.fileVersion()?.id)
        assertEquals("History capture failed.", restored.fileVersionWarning())
        assertNull(parseObject("""{"file":{}}""").fileVersionWarning())
        assertEquals("<h1>old</h1>", parseObject("""{"version":{"id":"v1"},"content":"<h1>old</h1>"}""").fileVersionContent())
    }

    @Test
    fun runNoticesParseEpochCursorAndLabels() {
        val answer = parseObject(
            """{"epoch":"e1","latestSeq":12,"notices":[
               {"seq":11,"runId":"r1","projectId":"p1","projectName":"Site","conversationId":"c1",
                "kind":"awaiting_input","at":1700000000000},
               {"seq":12,"runId":"r2","kind":"new_reply"},
               {"seq":13,"runId":"r3","kind":"failed"},
               {"seq":14,"runId":"r4","kind":"something_new"}]}""",
        ).runNotices()
        assertEquals("e1", answer.epoch)
        assertTrue(answer.hasRealEpoch)
        assertEquals(12L, answer.latestSeq)
        assertEquals(
            listOf("Needs your reply", "Finished", "Failed", "Something new"),
            answer.notices.map { it.label },
        )
        assertEquals("Site", answer.notices[0].projectName)
        assertEquals("c1", answer.notices[0].conversationId)
        assertEquals(1700000000000L, answer.notices[0].at)

        val unavailable = parseObject("""{"epoch":"unavailable","latestSeq":0,"notices":[]}""").runNotices()
        assertFalse(unavailable.hasRealEpoch)
        assertTrue(unavailable.notices.isEmpty())
    }

    @Test
    fun figmaImportParsesInventoryWarningsAndWrappedResult() {
        val direct = parseObject(
            """{"snapshotDir":"figma","files":["figma/tree.json","figma/tokens.json"],
               "inventory":{"decoded":false,"source":"fig-file","nodeCount":12,"pageCount":1,"frameCount":3,
               "componentCount":2,"assetCount":4,"hasThumbnail":true,"warnings":["asset too large"]},
               "thumbnailPath":"figma/thumbnail.png","contextPath":"figma/DESIGN-context.md",
               "suggestedPrompt":"Build the dashboard","label":"dashboard.fig"}""",
        ).figmaImport()
        val inventory = direct.inventory
        assertNotNull(inventory)
        assertFalse(inventory!!.decoded)
        assertEquals(
            "Partially decoded · 1 page · 3 frames · 2 components · 4 assets",
            inventory.summary,
        )
        assertEquals(listOf("asset too large"), inventory.warnings)
        assertEquals(2, direct.files.size)
        assertEquals("dashboard.fig", direct.label)
        assertEquals("Build the dashboard", direct.suggestedPrompt)
        assertEquals("figma/thumbnail.png", direct.thumbnailPath)

        val wrapped = parseObject("""{"import":{"snapshotDir":"figma","files":[]}}""").figmaImport()
        assertEquals("figma", wrapped.snapshotDir)

        val empty = parseObject("""{"error":"x"}""").figmaImport()
        assertNull(empty.inventory)
        assertTrue(empty.files.isEmpty())
    }

    @Test
    fun projectTabsAndPathNormalization() {
        val tabs = parseObject("""{"tabs":["index.html","a.css"],"active":"index.html","hasSavedState":true}""")
        val parsed = OdProjectTabs(tabs)
        assertEquals(listOf("index.html", "a.css"), parsed.tabs)
        assertEquals("index.html", parsed.active)
        assertTrue(parsed.hasSavedState)

        assertEquals("pages/a.html", normalizeProjectFilePath(" pages\\a.html "))
        assertNull(normalizeProjectFilePath("/abs/path.html"))
        assertNull(normalizeProjectFilePath("../escape.html"))
        assertNull(normalizeProjectFilePath("a/../b.html"))
        assertNull(normalizeProjectFilePath(".file-versions/x.json"))
        assertNull(normalizeProjectFilePath("C:/windows.html"))
        assertNull(normalizeProjectFilePath(""))
    }

    @Test
    fun onlyEventsThatTouchFilesRefreshTheList() {
        fun event(name: String?, data: String = "{}") = OdEvent(event = name, data = data)
        assertTrue(event("file-changed").changesFiles())
        assertTrue(event("critique.finished").changesFiles())
        assertTrue(event(null, """{"type":"file-changed"}""").changesFiles())
        assertTrue(event("message", """{"type":"file-changed"}""").changesFiles())
        assertFalse(event("run-progress", """{"type":"run-progress"}""").changesFiles())
        assertFalse(event(null, "not json").changesFiles())
    }
}
