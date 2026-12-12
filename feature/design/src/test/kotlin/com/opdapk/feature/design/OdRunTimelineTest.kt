package com.opdapk.feature.design

import com.opdapk.core.model.OpdJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reducer against frames shaped like the gateway's own capture
 * (`research/od-fixtures/run-events.json`), trimmed to the parts each rule needs.
 */
class OdRunTimelineTest {

    @Test
    fun stagesBeforeStartAreKeptAndOrdered() {
        var timeline = OdRunTimeline()
        timeline = timeline.fold(
            "pipeline_stage_started",
            """{"kind":"pipeline_stage_started","runId":"7d89349a","stageId":"discovery","iteration":0,"startedAt":1797030624351}""",
        )
        timeline = timeline.fold(
            "pipeline_stage_completed",
            """{"kind":"pipeline_stage_completed","stageId":"discovery","iteration":0,"completedAt":1797030624360,"converged":true}""",
        )
        timeline = timeline.fold(
            "pipeline_stage_started",
            """{"kind":"pipeline_stage_started","stageId":"prototype","iteration":2,"startedAt":1797030625000}""",
        )

        assertFalse("no start frame has arrived yet", timeline.started)
        assertEquals(listOf("discovery", "prototype"), timeline.stages.map { it.id })
        assertFalse(timeline.stages[0].isRunning)
        assertTrue(timeline.stages[0].converged == true)
        assertTrue(timeline.stages[1].isRunning)
        assertEquals(2, timeline.stages[1].iteration)
        assertTrue(timeline.stages[1].label.endsWith("pass 3"))

        timeline = timeline.fold(
            "start",
            """{"runId":"7d89349a","agentId":"amr","streamFormat":"acp-json-rpc","projectId":"opd-recon-run","model":"deepseek-v4.1-flash"}""",
        )
        assertTrue(timeline.started)
        assertEquals("amr", timeline.agentId)
        assertEquals("deepseek-v4.1-flash", timeline.model)
        assertEquals(
            "the start frame must not reorder stages that arrived first",
            listOf("discovery", "prototype"),
            timeline.stages.map { it.id },
        )
    }

    @Test
    fun thinkingAndAnswerCoalesceAndStopAtTheCap() {
        val coalesced = OdRunTimeline()
            .fold("agent", payload("type" to JsonPrimitive("thinking_delta"), "delta" to JsonPrimitive("Let me ")))
            .fold("agent", payload("type" to JsonPrimitive("thinking_delta"), "delta" to JsonPrimitive("check the files.")))
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("The page is ")))
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("ready.")))
        assertEquals("Let me check the files.", coalesced.thinking)
        assertEquals("The page is ready.", coalesced.answer)
        assertFalse(coalesced.thinkingTruncated)
        assertFalse(coalesced.answerTruncated)

        val over = "x".repeat(OdRunTimeline.MAX_TEXT + 120)
        var cappedThinking = OdRunTimeline()
            .fold("agent", payload("type" to JsonPrimitive("thinking_delta"), "delta" to JsonPrimitive(over)))
        assertEquals(OdRunTimeline.MAX_TEXT, cappedThinking.thinking.length)
        assertTrue(cappedThinking.thinkingTruncated)
        cappedThinking = cappedThinking
            .fold("agent", payload("type" to JsonPrimitive("thinking_delta"), "delta" to JsonPrimitive("more")))
        assertEquals(OdRunTimeline.MAX_TEXT, cappedThinking.thinking.length)
        assertTrue(cappedThinking.thinkingTruncated)

        var cappedAnswer = OdRunTimeline()
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive(over)))
        assertEquals(OdRunTimeline.MAX_TEXT, cappedAnswer.answer.length)
        assertTrue(cappedAnswer.answerTruncated)
        cappedAnswer = cappedAnswer
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("more")))
        assertEquals(OdRunTimeline.MAX_TEXT, cappedAnswer.answer.length)
        assertTrue(cappedAnswer.answerTruncated)
    }

    @Test
    fun toolEventsCorrelateByIdAndKeepOnlyAnExcerpt() {
        val input = "line one\nline two   " + "x".repeat(300)
        val output = "ok ".repeat(300)
        var timeline = OdRunTimeline()
        timeline = timeline.fold(
            "agent",
            payload(
                "type" to JsonPrimitive("tool_in_flight"),
                "id" to JsonPrimitive("tool-1"),
                "name" to JsonPrimitive("Bash"),
                "input" to JsonPrimitive(input),
                "startedAt" to JsonPrimitive(1797030647627L),
            ),
        )
        assertEquals(1, timeline.tools.size)
        assertTrue(timeline.tools.single().isRunning)
        assertFalse(timeline.tools.single().inputExcerpt.contains('\n'))
        assertTrue(timeline.tools.single().inputExcerpt.length <= OdRunTimeline.MAX_EXCERPT)

        timeline = timeline.fold(
            "agent",
            payload(
                "type" to JsonPrimitive("tool_use"),
                "id" to JsonPrimitive("tool-1"),
                "name" to JsonPrimitive("Bash"),
                "input" to JsonPrimitive(input),
                "startedAt" to JsonPrimitive(1797030647627L),
            ),
        )
        assertEquals(
            "the in-flight frame updates the same tool instead of adding a second one",
            1,
            timeline.tools.size,
        )

        timeline = timeline.fold(
            "agent",
            payload(
                "type" to JsonPrimitive("tool_result"),
                "toolUseId" to JsonPrimitive("tool-1"),
                "content" to JsonPrimitive(output),
                "isError" to JsonPrimitive(true),
                "completedAt" to JsonPrimitive(1797030647750L),
            ),
        )
        val tool = timeline.tools.single()
        assertEquals("Bash", tool.name)
        assertFalse(tool.isRunning)
        assertTrue(tool.isError)
        assertEquals(1797030647750L, tool.completedAt)
        assertEquals("the raw input is not retained", OdRunTimeline.MAX_EXCERPT, tool.inputExcerpt.length)
        assertTrue(tool.inputExcerpt.endsWith("…"))
        assertEquals(OdRunTimeline.MAX_EXCERPT, tool.outputExcerpt?.length)
        assertTrue(tool.outputExcerpt.orEmpty().endsWith("…"))
    }

    @Test
    fun unknownEventNamesAndAgentSubtypesAreIgnored() {
        val baseline = OdRunTimeline(
            started = true,
            answer = "kept",
            stages = listOf(OdRunTimeline.Stage("discovery", 0, 1L, 2L, true)),
        )

        assertEquals(
            baseline,
            baseline.fold("a_future_event", """{"type":"text_delta","delta":"never"}"""),
        )
        assertEquals(
            baseline,
            baseline.fold("agent", """{"type":"a_future_subtype","delta":"never"}"""),
        )
        assertEquals(
            "session-recovery and done_key envelopes carry nothing to show",
            baseline,
            baseline.fold("agent", """{"type":"done_key"}"""),
        )
        assertEquals(
            baseline,
            baseline.fold(null, """{"type":"text_delta","delta":"never"}"""),
        )
        assertNull(
            inferEventName(OpdJson.parseToJsonElement("""{"type":"a_future_subtype"}""").jsonObject),
        )
    }

    @Test
    fun endMarksTheTimelineEndedWithStatusAndArtifacts() {
        var timeline = OdRunTimeline()
            .fold("start", """{"runId":"run-1","agentId":"amr","model":"deepseek"}""")
        timeline = timeline.fold(
            "end",
            """{"status":"succeeded","code":0,"signal":null,"terminalAt":1797030666467,"artifactCount":1,"artifactPaths":["index.html"],"endedWithUnfinishedWork":false,"resumable":false}""",
        )

        assertTrue(timeline.ended)
        assertFalse(timeline.isLive)
        assertEquals("succeeded", timeline.endStatus)
        assertEquals(0, timeline.exitCode)
        assertEquals(listOf("index.html"), timeline.artifacts)

        val failed = OdRunTimeline().fold(
            "end",
            """{"status":"failed","code":1,"failureDetail":"The model stopped before writing the page."}""",
        )
        assertTrue(failed.ended)
        assertEquals("failed", failed.endStatus)
        assertEquals("The model stopped before writing the page.", failed.failure)
    }

    @Test
    fun theAgentsDoneTagNeverReachesTheAnswer() {
        val timeline = OdRunTimeline()
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("Page delivered. ")))
            .fold(
                "agent",
                payload(
                    "type" to JsonPrimitive("text_delta"),
                    "delta" to JsonPrimitive("""<od-done key="b72d72a6916d9dd8"/>"""),
                ),
            )

        assertEquals("Page delivered.", timeline.answer)

        // A tag split across two frames is removed once its closing bracket arrives.
        val split = OdRunTimeline()
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("done <od-done ")))
            .fold("agent", payload("type" to JsonPrimitive("text_delta"), "delta" to JsonPrimitive("key=\"abc\"/> now")))
        assertEquals("done now", split.answer)
    }

    @Test
    fun malformedPayloadsDoNotThrow() {
        val baseline = OdRunTimeline(started = true, answer = "safe")

        assertEquals(baseline, baseline.fold("agent", "not json at all"))
        assertEquals(baseline, baseline.fold("agent", """{"type":"thinking_delta","delta":"""))
        assertEquals(baseline, baseline.fold("agent", "[]"))
        assertEquals(baseline, baseline.fold("agent", "null"))
        assertEquals(baseline, baseline.fold("agent", """{"type":"text_delta","delta":42}"""))
        assertEquals(baseline, baseline.fold("pipeline_stage_started", """{"stageId":17}"""))
        assertEquals(baseline, baseline.fold("start", """{"agentId":5}"""))
    }

    private fun payload(vararg fields: Pair<String, JsonElement>): String =
        JsonObject(fields.toMap()).toString()
}
