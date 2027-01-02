package com.opdcode.engine.agent

import com.opdcode.engine.net.parseJson
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryViewTest {
    private val raw = parseJson("""{"role":"assistant","content":"hi"}""")

    private fun view(origin: String = "A", epoch: String = "1", vision: Boolean = true) =
        HistoryView(origin, epoch, { ImageData("image/jpeg", it.name) }, vision)

    private fun answer(id: Long, origin: String = "A", epoch: String = "1", calls: List<CallRecord> = emptyList(), text: String = "") =
        Turn.Assistant(id, 0, text, calls = calls, raw = raw, origin = origin, epoch = epoch)

    private fun wrote(path: String, failed: Boolean = false) = CallRecord("c-$path", "write_file", json("path" to path, "content" to "x"), "ok", failed)

    @Test fun `answers of another model become words and notes`() {
        val log = ChatLog(listOf(
            Turn.User(1, 0, "Build"),
            answer(2, origin = "B", calls = listOf(wrote("index.html"), wrote("bad.css", failed = true)), text = "Starting"),
            answer(3, origin = "B", calls = listOf(CallRecord("e", "edit_file", json("path" to "index.html"), "ok"))),
            Turn.User(4, 0, "Now blue"),
        ))
        val messages = view().messages(log)
        assertEquals(3, messages.size)
        assertEquals(Message.Assistant("Starting"), messages[1])
        val last = (messages[2] as Message.User).text
        assertTrue("wrote index.html; edited index.html" in last)
        assertTrue("a failed write is not claimed", "bad.css" !in last)
        assertTrue(last.endsWith("Now blue"))
    }

    @Test fun `a run cut in the middle by a model switch still ends with the person`() {
        val log = ChatLog(listOf(Turn.User(1, 0, "Build"), answer(2, origin = "B", calls = listOf(wrote("index.html")))))
        assertTrue(view().messages(log).last() is Message.User)
    }

    @Test fun `signed reasoning survives only for the last unbroken epoch`() {
        fun kept(log: ChatLog) = view(epoch = "2").messages(log).filterIsInstance<Message.Assistant>().map { it.keepReasoning }
        val user = Turn.User(1, 0, "Go")
        assertEquals(listOf(false, true, true), kept(ChatLog(listOf(user, answer(2, epoch = "1"), answer(3, epoch = "2"), answer(4, epoch = "2")))))
        assertEquals(listOf(false, false, true), kept(ChatLog(listOf(user, answer(2, epoch = "2"), answer(3, epoch = "1"), answer(4, epoch = "2")))))
        assertEquals(listOf(false), kept(ChatLog(listOf(user, answer(2, epoch = "1")))))
    }

    @Test fun `images go only to models that see`() {
        val log = ChatLog(listOf(Turn.User(1, 0, "Like this", listOf(ImageRef("a.jpg", "image/jpeg")))))
        assertEquals(1, (view().messages(log).single() as Message.User).images.size)
        val blind = view(vision = false).messages(log).single() as Message.User
        assertTrue(blind.images.isEmpty())
        assertTrue("not shown" in blind.text)
    }

    @Test fun `a call that never ran is answered anyway`() {
        val open = CallRecord("c", "list_files", "{}")
        val messages = view().messages(ChatLog(listOf(Turn.User(1, 0, "Go"), answer(2, calls = listOf(open)), Turn.User(3, 0, "Stop that"))))
        assertTrue((messages[2] as Message.ToolResults).results.single().failed)
    }

    @Test fun `a called skill stays with the request that is being worked on`() {
        val log = ChatLog(listOf(Turn.User(1, 0, "/old do", skills = "OLD"), answer(2), Turn.User(3, 0, "/new do", skills = "NEW"), answer(4), answer(5)))
        fun said(log: ChatLog) = view().messages(log).filterIsInstance<Message.User>().joinToString("\n") { it.text }
        assertTrue("OLD" in said(log) && "NEW" in said(log))
        val compacted = said(log.copy(compactedBefore = 5))
        assertTrue("OLD" !in compacted && "NEW" in compacted)
        val picked = CallRecord("s", "use_skill", json("name" to "review"), "text")
        assertTrue("read the skill review" in said(ChatLog(listOf(Turn.User(1, 0, "Go"), answer(2, origin = "B", calls = listOf(picked))))))
    }
}
