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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Starting and stopping a design run: each reaches the daemon once, and only when it should. */
@OptIn(ExperimentalCoroutinesApi::class)
class RunActionsTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    private val body = JsonObject(mapOf("projectId" to JsonPrimitive("p1"), "message" to JsonPrimitive("hi")))

    @Test
    fun aSecondStartWhileTheFirstIsPendingSendsNothing() = runTest(dispatcher) {
        val api = FakeRunApi()
        val answer = CompletableDeferred<JsonObject>()
        api.startAnswer = { answer.await() }
        val viewModel = RunStartViewModel { api }

        viewModel.start(body)
        advanceUntilIdle()
        viewModel.start(body)
        advanceUntilIdle()
        assertEquals(1, api.starts.size)
        assertTrue(viewModel.state.value.starting)

        answer.complete(parseObject("""{"runId":"r1"}"""))
        advanceUntilIdle()
        assertEquals("r1", viewModel.state.value.startedRunId)
        assertFalse(viewModel.state.value.starting)
    }

    @Test
    fun startingFromScratchMakesOneProjectEvenWhenTheRunIsRefusedFirst() = runTest(dispatcher) {
        val api = FakeRunApi()
        api.startAnswer = { throw GatewayException("run_refused", "No agent is installed.", httpStatus = 409) }
        val viewModel = RunStartViewModel { api }

        viewModel.fromScratch("A page for a bakery")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.error != null)

        api.startAnswer = { parseObject("""{"runId":"r1"}""") }
        viewModel.fromScratch("A page for a bakery")
        advanceUntilIdle()

        assertEquals(listOf("A page for a bakery"), api.projects)
        assertEquals("""{"projectId":"p1","conversationId":"c1","message":"A page for a bakery"}""", api.starts.last().toString())
        assertEquals("r1", viewModel.state.value.startedRunId)
        assertEquals("p1", viewModel.state.value.newProjectId)
    }

    @Test
    fun aStartedRunIsNeverStartedAgain() = runTest(dispatcher) {
        val api = FakeRunApi()
        val viewModel = RunStartViewModel { api }

        viewModel.start(body)
        advanceUntilIdle()
        viewModel.start(body)
        advanceUntilIdle()

        assertEquals(1, api.starts.size)
        assertEquals("r1", viewModel.state.value.startedRunId)
    }

    @Test
    fun aRefusedStartIsShownAndCanBeTriedAgain() = runTest(dispatcher) {
        val api = FakeRunApi()
        api.startAnswer = { throw GatewayException("upstream_error", "The daemon refused the run.") }
        val viewModel = RunStartViewModel { api }

        viewModel.start(body)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.starting)
        assertNull(viewModel.state.value.startedRunId)
        assertTrue(viewModel.state.value.error.orEmpty().contains("refused"))

        api.startAnswer = { parseObject("""{"runId":"r2"}""") }
        viewModel.start(body)
        advanceUntilIdle()
        assertEquals(2, api.starts.size)
        assertEquals("r2", viewModel.state.value.startedRunId)
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun aShownErrorIsNotShownAgain() = runTest(dispatcher) {
        val api = FakeRunApi()
        api.startAnswer = { throw GatewayException("upstream_error", "The daemon refused the run.") }
        val viewModel = RunStartViewModel { api }

        viewModel.critique("p1")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.error.orEmpty().contains("refused"))
        viewModel.errorShown()
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun anAnswerWithoutARunIdIsAFailureNotASuccess() = runTest(dispatcher) {
        val api = FakeRunApi()
        api.startAnswer = { parseObject("""{"conversationId":"c1"}""") }
        val viewModel = RunStartViewModel { api }

        viewModel.start(body)
        advanceUntilIdle()

        assertNull(viewModel.state.value.startedRunId)
        assertTrue(viewModel.state.value.error.orEmpty().contains("did not return its id"))
    }

    @Test
    fun aCritiqueTappedTwiceStartsOneRunAndAnotherOnlyAfterTheFirstWasOpened() = runTest(dispatcher) {
        val api = FakeRunApi()
        val viewModel = RunStartViewModel { api }

        viewModel.critique("p1")
        viewModel.critique("p1")
        advanceUntilIdle()
        viewModel.critique("p1")
        advanceUntilIdle()
        assertEquals(listOf("p1"), api.critiques)
        assertEquals("r1", viewModel.state.value.startedRunId)

        viewModel.opened()
        viewModel.critique("p1")
        advanceUntilIdle()
        assertEquals(listOf("p1", "p1"), api.critiques)
    }

    @Test
    fun aRoutineConfirmedTwiceWhileStartingRunsOnceAndItsAnswerIsKept() = runTest(dispatcher) {
        val api = FakeRunApi()
        val answer = CompletableDeferred<JsonObject>()
        api.startAnswer = { answer.await() }
        val viewModel = RunStartViewModel { api }

        viewModel.runRoutine("daily")
        advanceUntilIdle()
        viewModel.runRoutine("daily")
        answer.complete(parseObject("""{"projectId":"p1","agentRunId":"a1"}"""))
        advanceUntilIdle()

        assertEquals(listOf("daily"), api.routines)
        assertEquals("a1", viewModel.state.value.started?.get("agentRunId")?.let { (it as JsonPrimitive).content })
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun stopIsSentOnlyAfterConfirmation() = runTest(dispatcher) {
        val api = FakeRunApi()
        val viewModel = RunStopViewModel("r1") { api }

        viewModel.requestStop()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.confirming)
        assertTrue(api.cancels.isEmpty())

        viewModel.dismissStop()
        viewModel.confirmStop()
        advanceUntilIdle()
        assertTrue(api.cancels.isEmpty())

        viewModel.requestStop()
        viewModel.confirmStop()
        viewModel.confirmStop()
        advanceUntilIdle()
        assertEquals(listOf("r1"), api.cancels)
        assertTrue(viewModel.state.value.requested)
        assertEquals("canceled", viewModel.state.value.updatedRun?.status)
    }

    @Test
    fun aRefusedStopIsShownAndTheButtonComesBack() = runTest(dispatcher) {
        val api = FakeRunApi()
        api.cancelAnswer = { throw GatewayException("upstream_error", "The daemon could not stop it.") }
        val viewModel = RunStopViewModel("r1") { api }

        viewModel.requestStop()
        viewModel.confirmStop()
        advanceUntilIdle()

        assertEquals(listOf("r1"), api.cancels)
        assertFalse(viewModel.state.value.requested)
        assertTrue(viewModel.state.value.error.orEmpty().contains("could not stop"))
    }

    private class FakeRunApi : DesignRunApi {
        val starts = mutableListOf<JsonObject>()
        val projects = mutableListOf<String>()
        val critiques = mutableListOf<String>()
        val routines = mutableListOf<String>()
        val cancels = mutableListOf<String>()
        var startAnswer: suspend () -> JsonObject = { parseObject("""{"runId":"r1"}""") }
        var cancelAnswer: suspend () -> JsonObject = {
            parseObject("""{"run":{"id":"r1","status":"canceled"}}""")
        }
        var feedbackAnswer: suspend (JsonObject) -> JsonObject = { parseObject("""{"status":"accepted"}""") }
        var steerAnswer: suspend (JsonObject) -> JsonObject = { parseObject("""{"ok":true,"delivered":true}""") }
        var interruptAnswer: suspend () -> JsonObject = { parseObject("""{"accepted":true}""") }
        var noticesAnswer: suspend (Long) -> JsonObject = {
            parseObject("""{"epoch":"e1","latestSeq":0,"notices":[]}""")
        }

        override suspend fun startRun(body: JsonObject): JsonObject {
            starts += body
            return startAnswer()
        }

        override suspend fun createProject(name: String): OdProjectDetail {
            projects += name
            return OdProjectDetail(parseObject("""{"project":{"id":"p1","name":"x"},"conversationId":"c1"}"""))
        }

        override suspend fun startCritique(projectId: String): JsonObject {
            critiques += projectId
            return startAnswer()
        }

        override suspend fun startRoutine(routineId: String): JsonObject {
            routines += routineId
            return startAnswer()
        }

        override suspend fun cancelRun(runId: String): JsonObject {
            cancels += runId
            return cancelAnswer()
        }

        override suspend fun feedback(runId: String, body: JsonObject): JsonObject = feedbackAnswer(body)

        override suspend fun steer(runId: String, body: JsonObject): JsonObject = steerAnswer(body)

        override suspend fun interruptCritique(projectId: String, runId: String): JsonObject = interruptAnswer()

        override suspend fun notices(after: Long): JsonObject = noticesAnswer(after)
    }
}
