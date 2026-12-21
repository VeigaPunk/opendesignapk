package com.opdapk.core.network

import com.opdapk.core.model.OdEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SseFramesTest {

    private fun read(
        text: String,
        max: Int = 64,
        tail: Boolean = true,
        onOversized: () -> Unit = {},
        take: Int = Int.MAX_VALUE,
    ): List<OdEvent> = buildList {
        readSseFrames(text.byteInputStream(), max, tail, onOversized) { frame ->
            add(frame)
            size < take
        }
    }

    @Test
    fun `keeps the event name, the id and joined data lines`() {
        assertEquals(
            listOf(OdEvent(event = "agent", data = "one\n\ntwo", id = "7")),
            read("id: 7\nevent: agent\ndata: one\ndata:\ndata:two\n\n"),
        )
    }

    @Test
    fun `reads carriage returns, and strips only one leading space`() {
        assertEquals(listOf(OdEvent(event = null, data = " x", id = null)), read("data:  x\r\n\r\n"))
    }

    @Test
    fun `skips comments, retry and frames without data, and never carries a name over`() {
        assertEquals(
            listOf(OdEvent(event = null, data = "x", id = null)),
            read(": ping\n\nretry: 10\n\nevent: lost\nid: 3\n\ndata: x\n\n"),
        )
    }

    @Test
    fun `an unterminated last frame is delivered only when asked for`() {
        assertEquals(listOf("a", "b"), read("data: a\n\ndata: b").map { it.data })
        assertEquals(listOf("a"), read("data: a\n\ndata: b", tail = false).map { it.data })
    }

    @Test
    fun `an oversized frame is dropped whole and the next one still arrives`() {
        var dropped = 0
        val frames = read("data: 12345\ndata: 6\ndata: 7\n\ndata: ok\n\n", max = 5, onOversized = { dropped++ })
        assertEquals(listOf("ok"), frames.map { it.data })
        assertEquals(1, dropped)
    }

    @Test
    fun `a frame exactly at the limit is delivered, counting the line break`() {
        assertEquals(listOf("12\n45"), read("data: 12\ndata: 45\n\n", max = 5).map { it.data })
        assertEquals(emptyList<String>(), read("data: 12\ndata: 456\n\n", max = 5).map { it.data })
    }

    @Test
    fun `an oversized frame can end the stream`() {
        assertThrows(IllegalStateException::class.java) {
            read("data: 123456\n\ndata: ok\n\n", max = 5, onOversized = { error("too large") })
        }
    }

    @Test
    fun `stops as soon as the reader has enough`() {
        assertEquals(listOf("a"), read("data: a\n\ndata: b\n\n", take = 1).map { it.data })
    }
}
