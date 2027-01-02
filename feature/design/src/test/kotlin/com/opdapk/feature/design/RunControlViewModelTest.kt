package com.opdapk.feature.design

import com.opdapk.core.model.OdProjectDetail
import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Run feedback, steering, critique interrupt and run notices: payloads, refusals and cursors. */
@OptIn(ExperimentalCoroutinesApi::class)
class RunControlViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    @Test
    fun feedbackBodyKeepsOnlyAllowedFieldsAndReasonCodes() {
        val positive = buildFeedbackBody(
            rating = "positive",
            reasonCodes = listOf("matched_request", "missed_request", "matched_request", "other"),
            customReason = "  Great layout  ",
        )
        assertEquals("positive", positive["rating"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("matched_request", "other"),
            positive["reasonCodes"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertEquals("true", positive["hasCustomReason"]?.jsonPrimitive?.content)
        assertEquals("Great layout", positive["customReason"]?.jsonPrimitive?.content)
        assertFalse(positive.containsKey("projectId"))
        assertFalse(positive.containsKey("conversationId"))
        assertFalse(positive.containsKey("assistantMessageId"))

        val negative = buildFeedbackBody("negative", listOf("too_slow", "strong_visual"), "   ")
        assertEquals(listOf("too_slow"), negative["reasonCodes"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertEquals("false", negative["hasCustomReason"]?.jsonPrimitive?.content)
        assertFalse(negative.containsKey("customReason"))
    }

    @Test
    fun feedbackRequiresARatingIsSingleFlightAndResetsWhenChanged() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        val gate = CompletableDeferred<JsonObject>()
        api.feedbackAnswer = { gate.await() }
        val viewModel = RunFeedbackViewModel("r1") { api }

        viewModel.submit()
        advanceUntilIdle()
        assertTrue(api.feedbackBodies.isEmpty())

        viewModel.setRating("positive")
        viewModel.toggleReason("matched_request")
        viewModel.setCustomReason("  nice  ")
        viewModel.submit()
        advanceUntilIdle()
        viewModel.submit()
        advanceUntilIdle()
        assertEquals(1, api.feedbackBodies.size)
        assertTrue(viewModel.state.value.sending)

        gate.complete(parseObject("""{"status":"accepted"}"""))
        advanceUntilIdle()
        assertTrue(viewModel.state.value.sent)
        assertFalse(viewModel.state.value.sending)
        val body = api.feedbackBodies.single()
        assertEquals("positive", body["rating"]?.jsonPrimitive?.content)
        assertEquals("nice", body["customReason"]?.jsonPrimitive?.content)

        viewModel.setRating("negative")
        assertFalse(viewModel.state.value.sent)
        assertTrue(viewModel.state.value.selectedReasons.isEmpty())
    }

    @Test
    fun aFailedFeedbackIsShownAndCanBeRetried() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        api.feedbackAnswer = { throw GatewayException("invalid_feedback_context", "Unexpected field.") }
        val viewModel = RunFeedbackViewModel("r1") { api }
        viewModel.setRating("negative")
        viewModel.submit()
        advanceUntilIdle()
        assertFalse(viewModel.state.value.sent)
        assertEquals("Unexpected field.", viewModel.state.value.error)

        api.feedbackAnswer = { parseObject("""{"status":"accepted"}""") }
        viewModel.submit()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.sent)
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun steerRefusalDistinguishesUnsupportedFromClosedInBothGatewayShapes() {
        assertEquals(
            SteerRefusal.UNSUPPORTED,
            steerRefusal(GatewayException("RUN_STEERING_UNSUPPORTED", "nope", httpStatus = 409)),
        )
        assertEquals(
            SteerRefusal.UNSUPPORTED,
            steerRefusal(
                GatewayException(
                    code = "conflict",
                    message = "The daemon refused the request.",
                    httpStatus = 409,
                    detail = parseObject("""{"refusal":"runtime_unsupported","code":"RUN_STEERING_UNSUPPORTED"}"""),
                ),
            ),
        )
        assertEquals(
            SteerRefusal.CLOSED,
            steerRefusal(
                GatewayException(
                    code = "conflict",
                    message = "conflict",
                    httpStatus = 409,
                    detail = parseObject("""{"refusal":"run_terminal"}"""),
                ),
            ),
        )
        assertEquals(
            SteerRefusal.CLOSED,
            steerRefusal(GatewayException("RUN_STEERING_CLOSED", "closed", httpStatus = 409)),
        )
        assertEquals(
            SteerRefusal.CLOSED,
            steerRefusal(GatewayException("conflict", "conflict", httpStatus = 409)),
        )
        assertNull(steerRefusal(GatewayException("not_found", "missing", httpStatus = 404)))
        assertNull(steerRefusal(IllegalStateException("boom")))
    }

    @Test
    fun steerSendsTrimmedTextAndHandlesUnsupportedClosedAndGenericErrors() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        api.steerAnswer = { parseObject("""{"ok":true,"delivered":true,"messageId":"m9"}""") }
        val viewModel = RunSteerViewModel("r1") { api }

        viewModel.send("   ")
        advanceUntilIdle()
        assertTrue(api.steerBodies.isEmpty())

        viewModel.send("  focus on the header  ")
        advanceUntilIdle()
        assertEquals("focus on the header", api.steerBodies.single()["text"]?.jsonPrimitive?.content)
        assertTrue(viewModel.state.value.delivered)
        assertEquals("m9", viewModel.state.value.deliveredMessageId)
        viewModel.clearDelivered()
        assertFalse(viewModel.state.value.delivered)

        api.steerAnswer = { throw GatewayException("RUN_STEERING_CLOSED", "closed", httpStatus = 409) }
        viewModel.send("more")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.closed)
        assertNull(viewModel.state.value.error)
        viewModel.send("ignored after closed")
        advanceUntilIdle()
        assertEquals(2, api.steerBodies.size)

        val unsupportedApi = FakeRunControlApi()
        unsupportedApi.steerAnswer = {
            throw GatewayException(
                "conflict",
                "refused",
                httpStatus = 409,
                detail = parseObject("""{"refusal":"runtime_unsupported"}"""),
            )
        }
        val unsupportedVm = RunSteerViewModel("r2") { unsupportedApi }
        unsupportedVm.send("hello")
        advanceUntilIdle()
        assertTrue(unsupportedVm.state.value.unsupported)

        val failedApi = FakeRunControlApi()
        failedApi.steerAnswer = { throw GatewayException("upstream_unreachable", "The daemon is down.", httpStatus = 502) }
        val failedVm = RunSteerViewModel("r3") { failedApi }
        failedVm.send("hello")
        advanceUntilIdle()
        assertEquals("The daemon is down.", failedVm.state.value.error)
        assertFalse(failedVm.state.value.closed)
        assertFalse(failedVm.state.value.unsupported)
        failedVm.clearError()
        assertNull(failedVm.state.value.error)
    }

    @Test
    fun critiqueInterruptIsSentOnceAndShowsRefusal() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        val gate = CompletableDeferred<JsonObject>()
        api.interruptAnswer = { gate.await() }
        val viewModel = RunCritiqueInterruptViewModel("p1", "r1") { api }

        viewModel.interrupt()
        advanceUntilIdle()
        viewModel.interrupt()
        advanceUntilIdle()
        assertEquals(listOf("p1" to "r1"), api.interrupts)
        assertTrue(viewModel.state.value.busy)

        gate.complete(parseObject("""{"accepted":true}"""))
        advanceUntilIdle()
        assertTrue(viewModel.state.value.done)
        assertFalse(viewModel.state.value.busy)

        val refusedApi = FakeRunControlApi()
        refusedApi.interruptAnswer = { throw GatewayException("conflict", "The run already finished.", httpStatus = 409) }
        val refusedVm = RunCritiqueInterruptViewModel("p1", "r2") { refusedApi }
        refusedVm.interrupt()
        advanceUntilIdle()
        assertEquals("The run already finished.", refusedVm.state.value.error)
        assertFalse(refusedVm.state.value.done)
    }

    @Test
    fun noticesAdvanceTheCursorMergePagesAndResetOnEpochChange() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        api.noticesAnswer = { after ->
            when (after) {
                0L -> parseObject(
                    """{"epoch":"e1","latestSeq":2,"notices":[
                       {"seq":1,"runId":"r1","projectId":"p1","projectName":"One","kind":"new_reply","at":1},
                       {"seq":2,"runId":"r2","projectId":"p1","kind":"awaiting_input","at":2}]}""",
                )
                2L -> parseObject(
                    """{"epoch":"e1","latestSeq":4,"notices":[
                       {"seq":3,"runId":"r3","projectId":"p1","kind":"failed","at":3}]}""",
                )
                else -> parseObject("""{"epoch":"e2","latestSeq":9,"notices":[
                   {"seq":8,"runId":"r9","projectId":"p1","kind":"new_reply","at":8}]}""")
            }
        }
        val viewModel = RunNoticesViewModel { api }

        viewModel.refresh()
        advanceUntilIdle()
        val first = viewModel.state.value
        assertEquals(listOf(0L), api.noticeCursors)
        assertEquals(listOf(1L, 2L), first.notices.map { it.seq })
        assertEquals(2L, first.cursor)
        assertEquals("e1", first.epoch)
        assertEquals("Needs your reply", first.notices[1].label)

        viewModel.refresh()
        advanceUntilIdle()
        val second = viewModel.state.value
        assertEquals(listOf(0L, 2L), api.noticeCursors)
        assertEquals(listOf(1L, 2L, 3L), second.notices.map { it.seq })
        assertEquals(4L, second.cursor)

        viewModel.refresh()
        advanceUntilIdle()
        val third = viewModel.state.value
        assertEquals(listOf(0L, 2L, 4L), api.noticeCursors)
        assertEquals("a restarted daemon drops old notices", emptyList<Long>(), third.notices.map { it.seq })
        assertEquals(9L, third.cursor)
        assertEquals("e2", third.epoch)

        viewModel.clear()
        assertTrue(viewModel.state.value.notices.isEmpty())
        assertEquals(9L, viewModel.state.value.cursor)
    }

    @Test
    fun noticesKeepTheListOnFailureAndDoNotReplayAnUnavailableEpoch() = runTest(dispatcher) {
        val api = FakeRunControlApi()
        api.noticesAnswer = {
            parseObject(
                """{"epoch":"unavailable","latestSeq":5,"notices":[
                   {"seq":5,"runId":"r5","projectId":"p1","kind":"new_reply","at":5}]}""",
            )
        }
        val viewModel = RunNoticesViewModel { api }
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(listOf(5L), viewModel.state.value.notices.map { it.seq })
        assertEquals(5L, viewModel.state.value.cursor)
        assertNull(viewModel.state.value.epoch)

        api.noticesAnswer = { throw GatewayException("forbidden", "Only local callers may read notices.", httpStatus = 403) }
        viewModel.refresh()
        advanceUntilIdle()
        assertFalse(viewModel.state.value.loading)
        assertEquals(listOf(5L), viewModel.state.value.notices.map { it.seq })
        assertEquals("Only local callers may read notices.", viewModel.state.value.error)
    }

    private class FakeRunControlApi : DesignRunApi {
        var feedbackAnswer: suspend (JsonObject) -> JsonObject = { parseObject("""{"status":"accepted"}""") }
        var steerAnswer: suspend (JsonObject) -> JsonObject = { parseObject("""{"ok":true,"delivered":true}""") }
        var interruptAnswer: suspend () -> JsonObject = { parseObject("""{"accepted":true}""") }
        var noticesAnswer: suspend (Long) -> JsonObject = { parseObject("""{"epoch":"e1","latestSeq":0,"notices":[]}""") }

        val feedbackBodies = mutableListOf<JsonObject>()
        val steerBodies = mutableListOf<JsonObject>()
        val interrupts = mutableListOf<Pair<String, String>>()
        val noticeCursors = mutableListOf<Long>()

        override suspend fun startRun(body: JsonObject): JsonObject = error("unused")
        override suspend fun createProject(name: String): OdProjectDetail = error("not part of this test")

        override suspend fun startCritique(projectId: String): JsonObject = error("unused")
        override suspend fun startRoutine(routineId: String): JsonObject = error("unused")
        override suspend fun cancelRun(runId: String): JsonObject = error("unused")

        override suspend fun feedback(runId: String, body: JsonObject): JsonObject {
            feedbackBodies += body
            return feedbackAnswer(body)
        }

        override suspend fun steer(runId: String, body: JsonObject): JsonObject {
            steerBodies += body
            return steerAnswer(body)
        }

        override suspend fun interruptCritique(projectId: String, runId: String): JsonObject {
            interrupts += projectId to runId
            return interruptAnswer()
        }

        override suspend fun notices(after: Long): JsonObject {
            noticeCursors += after
            return noticesAnswer(after)
        }
    }
}
