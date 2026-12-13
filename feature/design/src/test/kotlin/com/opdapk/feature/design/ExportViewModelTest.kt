package com.opdapk.feature.design

import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A project export: one at a time, followed to its end, and honest when it cannot be followed. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportViewModelTest {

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
    fun aSecondFormatChosenWhileTheFirstIsStartingExportsNothing() = runTest(dispatcher) {
        val api = FakeExportApi()
        val started = CompletableDeferred<Job>()
        api.exportAnswer = { started.await() }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.start("html")
        advanceUntilIdle()
        viewModel.start("pdf")
        advanceUntilIdle()
        assertEquals(listOf("html"), api.exports)
        assertTrue(viewModel.state.value.running)

        started.complete(job(JobStatus.QUEUED))
        api.jobAnswers += job(JobStatus.SUCCEEDED)
        advanceUntilIdle()
        assertEquals(JobStatus.SUCCEEDED, viewModel.state.value.job?.status)
        assertFalse(viewModel.state.value.running)
        assertEquals(listOf("j1"), api.polls)
    }

    @Test
    fun aRefusedExportIsShownAndAnotherFormatCanBeChosen() = runTest(dispatcher) {
        val api = FakeExportApi()
        api.exportAnswer = { throw GatewayException("not_configured", "No renderer is configured.") }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.start("pdf")
        advanceUntilIdle()
        assertEquals("No renderer is configured.", viewModel.state.value.failure)
        assertFalse(viewModel.state.value.running)

        viewModel.reset()
        api.exportAnswer = { job(JobStatus.SUCCEEDED) }
        viewModel.start("html")
        advanceUntilIdle()
        assertEquals(listOf("pdf", "html"), api.exports)
        assertNull(viewModel.state.value.failure)
        assertEquals(JobStatus.SUCCEEDED, viewModel.state.value.job?.status)
    }

    @Test
    fun aJobThatNeverEndsStopsBeingFollowedAndSaysSo() = runTest(dispatcher) {
        val api = FakeExportApi()
        api.exportAnswer = { job(JobStatus.QUEUED) }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.start("mp4")
        advanceUntilIdle()

        assertEquals(EXPORT_POLL_LIMIT, api.polls.size)
        assertTrue(viewModel.state.value.failure.orEmpty().contains("taking longer"))
        viewModel.reset()
        assertNull(viewModel.state.value.format)
    }

    @Test
    fun resetDoesNotDropAnExportStillRunning() = runTest(dispatcher) {
        val api = FakeExportApi()
        api.exportAnswer = { CompletableDeferred<Job>().await() }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.start("html")
        advanceUntilIdle()
        viewModel.reset()
        viewModel.start("pdf")
        advanceUntilIdle()

        assertEquals("html", viewModel.state.value.format)
        assertEquals(listOf("html"), api.exports)
    }

    @Test
    fun theFormatsLoadOnceAndStayThroughARebuiltSheetAndAFinishedExport() = runTest(dispatcher) {
        val api = FakeExportApi()
        api.exportAnswer = { job(JobStatus.SUCCEEDED) }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.loadOptions()
        viewModel.loadOptions()
        advanceUntilIdle()
        val loaded = viewModel.state.value.options
        assertEquals(listOf("html", "zip", "mp4", "pdf", "pptx", "image"), loaded.map { it.format })

        // A sheet rebuilt by a rotation asks again; what it shows must not change under it.
        viewModel.loadOptions()
        viewModel.start("html")
        advanceUntilIdle()
        assertEquals(loaded, viewModel.state.value.options)
        viewModel.reset()
        assertEquals(loaded, viewModel.state.value.options)
        assertNull(viewModel.state.value.format)
        assertEquals(1, api.optionLoads)
    }

    @Test
    fun formatsThatDidNotLoadSaySoAndLoadOnRetry() = runTest(dispatcher) {
        val api = FakeExportApi()
        api.optionsAnswer = { throw GatewayException("od_unreachable", "The design service is down.") }
        val viewModel = ExportViewModel("p1") { api }

        viewModel.loadOptions()
        advanceUntilIdle()
        assertEquals("The design service is down.", viewModel.state.value.optionsError)
        assertTrue(viewModel.state.value.options.isEmpty())

        api.optionsAnswer = { exportOptions("headless", emptyList()) }
        viewModel.loadOptions()
        advanceUntilIdle()
        assertNull(viewModel.state.value.optionsError)
        assertEquals(2, api.optionLoads)
        assertTrue(viewModel.state.value.options.first { it.format == "html" }.isAvailable)
    }

    private fun job(status: JobStatus) = Job(id = "j1", kind = JobKinds.OD_EXPORT, status = status)

    private class FakeExportApi : ProjectExportApi {
        val exports = mutableListOf<String>()
        val polls = mutableListOf<String>()
        val jobAnswers = ArrayDeque<Job>()
        var exportAnswer: suspend () -> Job = { error("no export answer") }
        var optionsAnswer: suspend () -> List<ExportOption> = { exportOptions("headless", emptyList()) }
        var optionLoads = 0

        override suspend fun options(projectId: String): List<ExportOption> {
            optionLoads++
            return optionsAnswer()
        }

        override suspend fun export(projectId: String, format: String): Job {
            exports += format
            return exportAnswer()
        }

        override suspend fun job(id: String): Job {
            polls += id
            return jobAnswers.removeFirstOrNull()
                ?: Job(id = id, kind = JobKinds.OD_EXPORT, status = JobStatus.RUNNING)
        }
    }
}
