package com.opdapk.feature.design

import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.OdAudioKinds
import com.opdapk.core.model.OdMediaGenerateRequest
import com.opdapk.core.model.OdMediaGenerateResponse
import com.opdapk.core.model.OdMediaModelList
import com.opdapk.core.model.OdMediaSurfaces
import com.opdapk.core.model.OdMediaTaskSnapshot
import com.opdapk.core.model.OdMediaTasks
import com.opdapk.core.model.Status
import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The media screen's state machine: the account/static catalogue choice, the cost gate, the daemon
 * wait cursor, failures carrying `nextStep`, and cancel. The gateway is a fake; nothing here talks
 * to a network or needs a paid call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectMediaViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val jobsState = MutableStateFlow(JobsState())

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    // --- catalogue -------------------------------------------------------------------------------

    @Test
    fun accountCatalogueWinsAndSelectsItsDefault() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.success(
            OdMediaModelList(
                parseObject(
                    """{"source":"account_workspace_catalogue",
                       "image":[{"id":"vela/a","label":"A","provider":"vela","caps":["t2i","i2i"],"default":true},
                                {"id":"vela/b","label":"B","provider":"vela","caps":["t2i"]}],
                       "video":[]}""",
                ),
            ),
        )
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.surfaceSourceIsAccount)
        assertFalse(state.usingFullForSurface)
        assertNull(state.catalogueNote)
        assertNull(state.surfaceFallbackNote)
        assertEquals("vela/a", state.form.modelId)
        assertTrue(state.referenceModels)
        // The full list is read too, so a surface the account lacks can still fall back.
        assertEquals(1, api.staticCalls)
    }

    @Test
    fun failedAccountCatalogueFallsBackToTheFullListHonestly() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.failure(upstream("The account catalogue is unavailable."))
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.hasCatalogue)
        assertFalse(state.surfaceSourceIsAccount)
        assertTrue(state.usingFullForSurface)
        assertTrue(state.catalogueNote.orEmpty().contains("could not be verified"))
        // With no account catalogue at all the screen-wide note explains it; no per-surface echo.
        assertNull(state.surfaceFallbackNote)
        assertEquals("img-default", state.form.modelId)
        assertEquals(1, api.staticCalls)
    }

    @Test
    fun anEmptyAccountCatalogueAlsoFallsBack() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.success(OdMediaModelList(JsonObject(emptyMap())))
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.catalogueNote.orEmpty().contains("no media model"))
        assertEquals("img-default", viewModel.state.value.form.modelId)
        assertTrue(viewModel.state.value.usingFullForSurface)
        assertNull(viewModel.state.value.surfaceFallbackNote)
    }

    @Test
    fun aSurfaceTheAccountLacksUsesTheFullListAndSaysSo() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.success(
            OdMediaModelList(
                parseObject(
                    """{"source":"account_workspace_catalogue",
                       "video":[{"id":"vela/magi-2","label":"magi-2","provider":"vela","caps":["t2v"],"default":true}],
                       "image":[]}""",
                ),
            ),
        )
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        // The default surface is image: the account has none, so the full list supplies it.
        val image = viewModel.state.value
        assertEquals(listOf("img-default"), image.models.map { it.id })
        assertEquals("img-default", image.form.modelId)
        assertTrue(image.usingFullForSurface)
        assertFalse(image.surfaceSourceIsAccount)
        assertNull("the account catalogue was verified, so no screen-wide note", image.catalogueNote)
        val note = image.surfaceFallbackNote.orEmpty()
        assertTrue(note, note.contains("no image model"))
        assertTrue(note, note.contains("provider key"))
        assertEquals(listOf("1:1", "16:9"), image.aspects)

        // The surface the account does confirm stays account-sourced, with its own parameters.
        viewModel.setSurface(OdMediaSurfaces.VIDEO)
        advanceUntilIdle()
        val video = viewModel.state.value
        assertEquals(listOf("vela/magi-2"), video.models.map { it.id })
        assertEquals("vela/magi-2", video.form.modelId)
        assertTrue(video.surfaceSourceIsAccount)
        assertFalse(video.usingFullForSurface)
        assertNull(video.surfaceFallbackNote)
        assertTrue(video.aspects.isEmpty())
    }

    @Test
    fun audioKindsFallBackIndependently() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.success(
            OdMediaModelList(
                parseObject(
                    """{"source":"account_workspace_catalogue",
                       "audio":{"music":[],"speech":[{"id":"acct-tts","label":"acct-tts","provider":"minimax","default":true}],"sfx":[]}}""",
                ),
            ),
        )
        api.staticResult = Result.success(
            OdMediaModelList(
                parseObject(
                    """{"providers":[],"image":[],"video":[],
                       "audio":{"music":[{"id":"full-music","label":"full-music","provider":"suno","default":true}],
                                "speech":[{"id":"full-tts","label":"full-tts","provider":"elevenlabs"}],
                                "sfx":[]},
                       "aspects":[],"videoLengthsSec":[],"audioDurationsSec":[5]}""",
                ),
            ),
        )
        val viewModel = viewModel(api)
        advanceUntilIdle()

        viewModel.setSurface(OdMediaSurfaces.AUDIO)
        advanceUntilIdle()
        val music = viewModel.state.value
        assertEquals(listOf("full-music"), music.models.map { it.id })
        assertTrue(music.usingFullForSurface)
        assertTrue(music.surfaceFallbackNote.orEmpty().contains("no music model"))

        viewModel.setAudioKind(OdAudioKinds.SPEECH)
        advanceUntilIdle()
        val speech = viewModel.state.value
        assertEquals(listOf("acct-tts"), speech.models.map { it.id })
        assertTrue(speech.surfaceSourceIsAccount)
        assertNull(speech.surfaceFallbackNote)
        assertTrue("the account catalogue publishes no duration list", speech.audioDurations.isEmpty())
    }

    @Test
    fun anEmptyFullListLeavesTheAccountSurfaceUsable() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.success(
            OdMediaModelList(
                parseObject(
                    """{"source":"account_workspace_catalogue",
                       "video":[{"id":"vela/magi-2","label":"magi-2","provider":"vela","caps":["t2v"],"default":true}]}""",
                ),
            ),
        )
        api.staticResult = Result.success(OdMediaModelList(JsonObject(emptyMap())))
        val viewModel = viewModel(api)
        advanceUntilIdle()

        val image = viewModel.state.value
        assertTrue(image.hasCatalogue)
        assertNull(image.catalogueError)
        assertTrue(image.models.isEmpty())
        assertFalse(image.usingFullForSurface)
        assertNull(image.surfaceFallbackNote)

        viewModel.setSurface(OdMediaSurfaces.VIDEO)
        advanceUntilIdle()
        assertEquals(listOf("vela/magi-2"), viewModel.state.value.models.map { it.id })
    }

    @Test
    fun a503OnTheAccountCatalogueFallsBackWithTheHonestNote() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.failure(
            GatewayException(
                code = ErrorCodes.NOT_CONFIGURED,
                message = "The design service is not ready.",
                retryable = true,
                httpStatus = 503,
            ),
        )
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertNull(state.catalogueError)
        assertEquals(listOf("img-default"), state.models.map { it.id })
        assertTrue(state.usingFullForSurface)
        assertTrue(state.catalogueNote.orEmpty().contains("could not be verified"))
        // A 503 must never read as an empty list.
        assertFalse(state.models.isEmpty())
    }

    @Test
    fun bothCataloguesFailingIsAnErrorNotAnEmptyList() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.cloudResult = Result.failure(
            GatewayException(
                code = ErrorCodes.NOT_CONFIGURED,
                message = "The account catalogue is not ready.",
                retryable = true,
                httpStatus = 503,
            ),
        )
        api.staticResult = Result.failure(
            GatewayException(
                code = ErrorCodes.UPSTREAM_UNREACHABLE,
                message = "The full catalogue is unreachable.",
                retryable = true,
                httpStatus = 502,
            ),
        )
        val viewModel = viewModel(api)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.hasCatalogue)
        assertTrue(state.models.isEmpty())
        assertNotNull(state.catalogueError)
        assertNull(state.form.modelId)
    }

    // --- the cost gate ---------------------------------------------------------------------------

    @Test
    fun submitStopsAtTheConfirmationAndResendsOnceWithConfirm() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        val requests = mutableListOf<OdMediaGenerateRequest>()
        api.generate = { request ->
            requests += request
            if (request.confirm != true) {
                throw GatewayException(
                    code = ErrorCodes.CONFIRMATION_REQUIRED,
                    message = "Confirm the provider cost.",
                    retryable = false,
                    httpStatus = 409,
                    detail = parseObject(
                        """{"model":"img-default","kind":"image",
                           "estimate":{"kind":"unknown","currency":"USD","basis":"No published price."}}""",
                    ),
                )
            }
            OdMediaGenerateResponse(parseObject("""{"job":${queuedJob()},"taskId":"task-1"}"""))
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()

        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()

        assertEquals(1, requests.size)
        assertNull(requests.single().confirm)
        val confirmation = viewModel.state.value.confirm
        assertNotNull(confirmation)
        assertEquals("img-default", confirmation?.model)
        assertEquals("image", confirmation?.kind)
        assertEquals("unknown", confirmation?.estimate?.kind)
        assertFalse(viewModel.state.value.submitting)

        viewModel.confirmSubmit()
        advanceUntilIdle()

        assertEquals(2, requests.size)
        assertEquals(true, requests.last().confirm)
        assertNull(viewModel.state.value.confirm)
        assertEquals("job-1", viewModel.state.value.acceptedJob?.id)
        assertTrue(viewModel.state.value.notice.orEmpty().contains("keeps working"))
    }

    @Test
    fun aQuoteFromAnotherGatewayIsNeverConfirmed() = runTest(dispatcher) {
        val first = FakeMediaApi()
        first.staticResult = Result.success(staticCatalogue())
        val firstRequests = mutableListOf<OdMediaGenerateRequest>()
        first.generate = { request ->
            firstRequests += request
            throw GatewayException(
                code = ErrorCodes.CONFIRMATION_REQUIRED,
                message = "Confirm the provider cost.",
                retryable = false,
                httpStatus = 409,
                detail = parseObject("""{"model":"img-default","kind":"image"}"""),
            )
        }
        val second = FakeMediaApi()
        var paired: ProjectMediaApi = first
        val viewModel = ProjectMediaViewModel(projectId = PROJECT, api = { paired }, jobsState = jobsState)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.confirm)

        paired = second
        viewModel.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf<Boolean?>(null), firstRequests.map { it.confirm })
        assertNull(viewModel.state.value.confirm)
        assertTrue(viewModel.state.value.submitError.orEmpty().contains("gateway changed"))
    }

    @Test
    fun theGatewayAdapterMatchesOnlyTheClientItWraps() {
        val one = gatewayStub()
        val other = gatewayStub()

        assertEquals(one.asProjectMediaApi(), one.asProjectMediaApi())
        assertNotEquals(one.asProjectMediaApi(), other.asProjectMediaApi())
    }

    @Test
    fun dismissingTheConfirmationSendsNothingElse() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        var calls = 0
        api.generate = {
            calls += 1
            throw GatewayException(
                code = ErrorCodes.CONFIRMATION_REQUIRED,
                message = "Confirm the provider cost.",
                retryable = false,
                httpStatus = 409,
                detail = parseObject("""{"model":"img-default","kind":"image"}"""),
            )
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()
        assertEquals(1, calls)

        viewModel.dismissConfirm()
        advanceUntilIdle()

        assertEquals(1, calls)
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun aFailureShowsTheNextStepVerbatimAndAHint() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        api.generate = {
            throw GatewayException(
                code = ErrorCodes.UPSTREAM_ERROR,
                message = "The provider refused this model.",
                retryable = false,
                httpStatus = 502,
                detail = parseObject("""{"code":"MODEL_DENIED","nextStep":"switch-model"}"""),
            )
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()

        val error = viewModel.state.value.submitError.orEmpty()
        assertTrue(error, error.contains("The provider refused this model."))
        assertTrue(error, error.contains("Next step: switch-model."))
        assertTrue(error, error.contains("switch-model"))
        assertTrue(error, error.contains("Another model may accept this request."))
        assertNull(viewModel.state.value.confirm)
    }

    // --- daemon wait -----------------------------------------------------------------------------

    @Test
    fun theRepositoryRowReplacesTheAcceptedReceipt() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        api.generate = {
            OdMediaGenerateResponse(parseObject("""{"job":${queuedJob()},"taskId":"task-1"}"""))
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()
        assertEquals(JobStatus.QUEUED, viewModel.state.value.projectJobs.single().status)

        jobsState.value = JobsState(
            jobs = listOf(
                Job(
                    id = "job-1",
                    kind = JobKinds.OD_MEDIA,
                    status = JobStatus.FAILED,
                    createdAt = "2026-12-12T00:00:01Z",
                    input = JsonObject(mapOf("projectId" to JsonPrimitive(PROJECT))),
                ),
            ),
            loaded = true,
        )
        advanceUntilIdle()

        val shown = viewModel.state.value.projectJobs.single()
        assertEquals(JobStatus.FAILED, shown.status)
    }

    @Test
    fun waitPollingFeedsEachSnapshotCursorBack() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        api.generate = {
            OdMediaGenerateResponse(parseObject("""{"job":${queuedJob()},"taskId":"task-1"}"""))
        }
        val cursors = mutableListOf<Long>()
        var call = 0
        api.wait = { taskId, since ->
            cursors += since
            call += 1
            when (call) {
                1 -> OdMediaTaskSnapshot(
                    parseObject(
                        """{"taskId":"$taskId","status":"running","progress":["queued"],"nextSince":2}""",
                    ),
                )

                else -> OdMediaTaskSnapshot(
                    parseObject(
                        """{"taskId":"$taskId","status":"failed","progress":["calling provider"],
                           "nextSince":3,"error":{"message":"insufficient_balance",
                           "code":"INSUFFICIENT_BALANCE","nextStep":"add-credit"}}""",
                    ),
                )
            }
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()

        assertEquals(listOf(0L, 2L), cursors)
        val wait = viewModel.state.value.wait
        assertNotNull(wait)
        assertEquals("failed", wait?.status)
        assertEquals(listOf("queued", "calling provider"), wait?.progress)
        assertEquals(3L, wait?.nextSince)
        assertEquals("add-credit", wait?.nextStep)
        assertFalse(wait?.watching == true)
        assertTrue(wait?.isTerminal == true)
    }

    @Test
    fun aFailedWaitStopsWithoutRetrying() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        api.generate = {
            OdMediaGenerateResponse(parseObject("""{"job":${queuedJob()},"taskId":"task-1"}"""))
        }
        var calls = 0
        api.wait = { _, _ ->
            calls += 1
            throw GatewayException.transport(
                GatewayException.TIMEOUT,
                "The gateway did not answer in time.",
            )
        }
        val viewModel = viewModel(api)
        advanceUntilIdle()
        viewModel.setPrompt("a red door")
        viewModel.submit()
        advanceUntilIdle()

        assertEquals(1, calls)
        assertFalse(viewModel.state.value.wait?.watching == true)
        assertTrue(viewModel.state.value.wait?.error.orEmpty().contains("did not answer"))
    }

    // --- cancel ----------------------------------------------------------------------------------

    @Test
    fun cancelIsConfirmedThenExplainsTheProviderMayStillFinish() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        api.cancel = { id ->
            Job(
                id = id,
                kind = JobKinds.OD_MEDIA,
                status = JobStatus.CANCELED,
                input = JsonObject(mapOf("projectId" to JsonPrimitive("project-1"))),
            )
        }
        jobsState.value = JobsState(
            jobs = listOf(
                Job(
                    id = "job-1",
                    kind = JobKinds.OD_MEDIA,
                    status = JobStatus.RUNNING,
                    input = JsonObject(mapOf("projectId" to JsonPrimitive("project-1"))),
                ),
            ),
            loaded = true,
        )
        val viewModel = viewModel(api)
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.projectJobs.size)

        viewModel.requestCancel("job-1")
        assertEquals("job-1", viewModel.state.value.cancelJobId)
        viewModel.confirmCancel()
        advanceUntilIdle()

        assertNull(viewModel.state.value.cancelJobId)
        assertFalse(viewModel.state.value.cancelling)
        assertTrue(viewModel.state.value.notice.orEmpty().contains("may still finish"))
    }

    // --- form ------------------------------------------------------------------------------------

    @Test
    fun switchingKindPicksThatKindAndDropsIncompatibleChoices() = runTest(dispatcher) {
        val api = FakeMediaApi()
        api.staticResult = Result.success(staticCatalogue())
        val viewModel = viewModel(api)
        advanceUntilIdle()

        viewModel.toggleImageRef("ref.png")
        assertEquals(listOf("ref.png"), viewModel.state.value.form.imageRefs)

        viewModel.setSurface(OdMediaSurfaces.AUDIO)
        viewModel.setAudioKind(OdAudioKinds.MUSIC)
        advanceUntilIdle()
        val audio = viewModel.state.value
        assertEquals("audio-default", audio.form.modelId)
        assertTrue(audio.form.imageRefs.isEmpty())

        viewModel.setSurface(OdMediaSurfaces.VIDEO)
        advanceUntilIdle()
        assertEquals("video-default", viewModel.state.value.form.modelId)
        assertNull(viewModel.state.value.form.videoLengthSec)
    }

    // --- fixtures and fakes ----------------------------------------------------------------------

    private fun viewModel(api: FakeMediaApi): ProjectMediaViewModel =
        ProjectMediaViewModel(
            projectId = PROJECT,
            api = { api },
            jobsState = jobsState,
        )

    /** A client with no routes; only its identity matters to the adapter's equality. */
    private fun gatewayStub(): GatewayApi = Proxy.newProxyInstance(
        GatewayApi::class.java.classLoader,
        arrayOf(GatewayApi::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "GatewayApi stub"
            else -> throw UnsupportedOperationException(method.name)
        }
    } as GatewayApi

    private fun queuedJob(): String =
        """{"id":"job-1","kind":"od.media","status":"queued","providerTaskId":"task-1",
            "input":{"projectId":"$PROJECT"}}"""

    private fun upstream(message: String): GatewayException = GatewayException(
        code = ErrorCodes.UPSTREAM_UNREACHABLE,
        message = message,
        retryable = true,
        httpStatus = 502,
    )

    private fun staticCatalogue(): OdMediaModelList = OdMediaModelList(
        parseObject(
            """
            {"providers":[{"id":"vela","label":"OpenDesign Cloud","integrated":true}],
             "image":[{"id":"img-default","label":"Image default","provider":"vela","default":true,
                       "caps":["t2i","i2i"]}],
             "video":[{"id":"video-default","label":"Video default","provider":"vela","caps":["t2v"]}],
             "audio":{"music":[{"id":"audio-default","label":"Audio default","provider":"suno","default":true}],
                      "speech":[],"sfx":[]},
             "aspects":["1:1","16:9"],
             "videoLengthsSec":[5,10],
             "audioDurationsSec":[5,30]}
            """.trimIndent(),
        ),
    )

    private class FakeMediaApi : ProjectMediaApi {
        var cloudResult: Result<OdMediaModelList> = Result.failure(
            GatewayException(
                code = ErrorCodes.UPSTREAM_UNREACHABLE,
                message = "No account catalogue.",
                retryable = true,
                httpStatus = 502,
            ),
        )
        var staticResult: Result<OdMediaModelList> = Result.failure(
            GatewayException(
                code = ErrorCodes.UPSTREAM_UNREACHABLE,
                message = "No static catalogue.",
                retryable = true,
                httpStatus = 502,
            ),
        )
        var tasksResult: Result<OdMediaTasks> = Result.success(OdMediaTasks(JsonObject(emptyMap())))
        var statusResult: Result<Status> = Result.success(Status())
        var generate: (OdMediaGenerateRequest) -> OdMediaGenerateResponse = {
            error("generate was not expected")
        }
        var wait: (String, Long) -> OdMediaTaskSnapshot = { _, _ -> error("wait was not expected") }
        var cancel: (String) -> Job = { error("cancel was not expected") }

        var staticCalls = 0
            private set

        override suspend fun models(projectId: String, cloud: Boolean): OdMediaModelList {
            if (cloud) return cloudResult.getOrThrow()
            staticCalls += 1
            return staticResult.getOrThrow()
        }

        override suspend fun tasks(projectId: String, includeDone: Boolean): OdMediaTasks =
            tasksResult.getOrThrow()

        override suspend fun generate(
            projectId: String,
            request: OdMediaGenerateRequest,
        ): OdMediaGenerateResponse = generate(request)

        override suspend fun waitMediaTask(taskId: String, since: Long): OdMediaTaskSnapshot =
            wait(taskId, since)

        override suspend fun cancelJob(id: String): Job = cancel(id)

        override suspend fun status(): Status = statusResult.getOrThrow()
    }

    private companion object {
        const val PROJECT = "project-1"
    }
}
