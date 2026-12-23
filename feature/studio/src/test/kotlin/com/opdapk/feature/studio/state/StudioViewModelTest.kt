package com.opdapk.feature.studio.state

import androidx.lifecycle.SavedStateHandle
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrStatus
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.CostConfirmation
import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Platform
import com.opdapk.core.model.Status
import com.opdapk.core.model.parseObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StudioViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun studioTest(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcher.scheduler) { body() }

    /** A loaded Studio with a clean image form, ready to submit. */
    private fun TestScope.readyStudio(
        env: FakeStudioEnvironment,
        handle: SavedStateHandle = SavedStateHandle(),
        prompt: String = "a harbour at dusk",
    ): StudioViewModel {
        val vm = StudioViewModel(env, handle)
        advanceUntilIdle()
        vm.setPrompt(prompt)
        assertTrue(vm.state.value.canSubmit)
        return vm
    }

    // --- cost gate -------------------------------------------------------------------------------

    @Test
    fun anUnconfirmedSubmitShowsTheGatewaysQuoteAndConfirmingSendsOneConfirmedCall() = studioTest {
        val gateway = StudioGateway()
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        assertTrue(vm.state.value.submitting)
        advanceUntilIdle()

        assertEquals(listOf(false), gateway.confirmFlags)
        assertFalse(vm.state.value.submitting)
        assertEquals(
            CostConfirmation(model = "img-1", kind = "image", estimate = FIXED_ESTIMATE),
            vm.state.value.confirm,
        )

        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertNull(vm.state.value.confirm)
        assertEquals(StudioTab.JOBS, vm.state.value.tab)
        assertEquals("job-1", vm.state.value.selectedJobId)
    }

    @Test
    fun anUnknownGatewayEstimateFallsBackToTheModelsPublishedPrice() = studioTest {
        val published = CostEstimate(kind = "fixed", min = 0.02, unit = "image")
        val gateway = StudioGateway(
            catalogue = { AmrModelList(listOf(imageModel(estimate = published))) },
            onImage = { throw confirmationRequired(estimate = CostEstimate()) },
        )
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        advanceUntilIdle()

        assertEquals(published, vm.state.value.confirm?.estimate)
    }

    @Test
    fun aQuoteWithNoKnownPriceAnywhereStaysUnknownInsteadOfZero() = studioTest {
        val gateway = StudioGateway(onImage = { throw confirmationRequired(estimate = null) })
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        advanceUntilIdle()

        val estimate = vm.state.value.confirm?.estimate
        assertNotNull(estimate)
        assertFalse(estimate!!.isKnown)
        assertNull(estimate.label())
    }

    @Test
    fun aCostGateWithoutDetailShowsAnErrorAndCannotBeConfirmed() = studioTest {
        val gateway = StudioGateway(onImage = { throw confirmationRequired(withDetail = false) })
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals("Confirm the cost", vm.state.value.submitError?.title)
        assertEquals(listOf(false), gateway.confirmFlags)
    }

    @Test
    fun confirmingTwiceSendsOneConfirmedCall() = studioTest {
        val created = CompletableDeferred<Job>()
        val gateway = StudioGateway(onImage = { request ->
            if (request.confirm) created.await() else quoteOrJob(confirm = false)
        })
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()

        vm.confirmSubmit()
        vm.confirmSubmit()
        advanceUntilIdle()
        assertEquals(listOf(false, true), gateway.confirmFlags)

        created.complete(quoteOrJob(confirm = true))
        advanceUntilIdle()

        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertEquals("job-1", vm.state.value.selectedJobId)
    }

    @Test
    fun confirmingBeforeAnyQuoteIsShownSendsNothingConfirmed() = studioTest {
        val gateway = StudioGateway()
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false), gateway.confirmFlags)
        assertNotNull(vm.state.value.confirm)
    }

    @Test
    fun confirmingWhileTheQuoteIsStillInFlightIsIgnoredAndTheLateQuoteStaysUsable() = studioTest {
        val quote = CompletableDeferred<Unit>()
        val gateway = StudioGateway(onImage = { request ->
            if (!request.confirm) quote.await()
            quoteOrJob(request.confirm)
        })
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.submit()
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()
        assertEquals(listOf(false), gateway.confirmFlags)

        quote.complete(Unit)
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        vm.confirmSubmit()
        advanceUntilIdle()
        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertEquals("job-1", vm.state.value.selectedJobId)
    }

    @Test
    fun aSecondSubmitWhileTheFirstIsInFlightKeepsTheQuoteAndTheConfirmedRequestTogether() = studioTest {
        val quote = CompletableDeferred<Unit>()
        val gateway = StudioGateway(onImage = { request ->
            if (!request.confirm) quote.await()
            quoteOrJob(request.confirm)
        })
        val vm = readyStudio(FakeStudioEnvironment(gateway), prompt = "first prompt")

        vm.submit()
        advanceUntilIdle()
        vm.setPrompt("second prompt")
        vm.submit()
        advanceUntilIdle()
        assertEquals(listOf(false), gateway.confirmFlags)

        quote.complete(Unit)
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertEquals(listOf("first prompt", "first prompt"), gateway.imageRequests.map { it.prompt })
    }

    // --- gateway changes -------------------------------------------------------------------------

    @Test
    fun aQuoteFromAnotherGatewayIsNeverConfirmed() = studioTest {
        val first = StudioGateway()
        val second = StudioGateway()
        val env = FakeStudioEnvironment(first)
        val vm = readyStudio(env)
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        env.api = second
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false), first.confirmFlags)
        assertTrue(second.imageRequests.isEmpty())
        assertNull(vm.state.value.confirm)
        assertEquals("Gateway changed", vm.state.value.submitError?.title)
    }

    @Test
    fun pairingAnotherGatewayClosesTheCostSheet() = studioTest {
        val first = StudioGateway()
        val env = FakeStudioEnvironment(first)
        val vm = readyStudio(env)
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        env.repair(StudioGateway())
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals(listOf(false), first.confirmFlags)
    }

    @Test
    fun aLateQuoteFromTheOldGatewayDoesNotReopenTheCostSheet() = studioTest {
        val quote = CompletableDeferred<Unit>()
        val first = StudioGateway(onImage = { request ->
            quote.await()
            quoteOrJob(request.confirm)
        })
        val second = StudioGateway()
        val env = FakeStudioEnvironment(first)
        val vm = readyStudio(env)
        vm.submit()
        advanceUntilIdle()

        env.repair(second)
        advanceUntilIdle()
        assertFalse(vm.state.value.submitting)

        quote.complete(Unit)
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals(listOf(false), first.confirmFlags)
        assertTrue(second.imageRequests.isEmpty())
    }

    @Test
    fun submittingWithoutAGatewaySaysSoAndLeavesNothingToConfirm() = studioTest {
        val gateway = StudioGateway()
        val env = FakeStudioEnvironment(gateway)
        val vm = readyStudio(env)

        env.api = null
        vm.submit()
        advanceUntilIdle()
        env.api = gateway
        vm.confirmSubmit()
        advanceUntilIdle()

        assertTrue(gateway.imageRequests.isEmpty())
        assertNull(vm.state.value.confirm)
        assertFalse(vm.state.value.submitting)
        assertEquals("No gateway", vm.state.value.submitError?.title)
    }

    @Test
    fun confirmingAfterTheGatewayIsUnpairedClosesTheSheetAndStaysUnconfirmed() = studioTest {
        val gateway = StudioGateway()
        val env = FakeStudioEnvironment(gateway)
        val vm = readyStudio(env)
        vm.submit()
        advanceUntilIdle()

        env.api = null
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals("No gateway", vm.state.value.submitError?.title)

        env.api = gateway
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false), gateway.confirmFlags)
    }

    // --- a quote that no longer matches the form ---------------------------------------------------

    private fun twoImageModels() = AmrModelList(listOf(imageModel("img-1"), imageModel("img-2")))

    @Test
    fun choosingAnotherModelWhileTheCostIsShownClosesItAndConfirmsNothing() = studioTest {
        val gateway = StudioGateway(catalogue = { twoImageModels() })
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        vm.setModel("img-2")
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals(listOf(false), gateway.confirmFlags)
    }

    @Test
    fun choosingAnotherKindWhileTheCostIsShownClosesItAndConfirmsNothing() = studioTest {
        val gateway = StudioGateway()
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        vm.setKind(GenerationKind.VIDEO)
        vm.setKind(GenerationKind.IMAGE)
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals(listOf(false), gateway.confirmFlags)
    }

    @Test
    fun aRefreshThatChangesTheModelClosesTheCostAndSaysWhy() = studioTest {
        val gateway = StudioGateway(catalogue = { twoImageModels() })
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        gateway.catalogue = { AmrModelList(listOf(imageModel("img-2"))) }
        vm.refresh()
        advanceUntilIdle()
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals("img-2", vm.state.value.form.modelId)
        assertNull(vm.state.value.confirm)
        assertEquals("Model changed", vm.state.value.submitError?.title)
        assertEquals(listOf(false), gateway.confirmFlags)
    }

    @Test
    fun aRefreshThatKeepsTheModelKeepsTheCostConfirmable() = studioTest {
        val gateway = StudioGateway(catalogue = { twoImageModels() })
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()

        vm.refresh()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertEquals("job-1", vm.state.value.selectedJobId)
    }

    // --- prompt drafting -------------------------------------------------------------------------

    @Test
    fun aPromptEditedWhileTheDraftIsWrittenIsKept() = studioTest {
        val drafted = CompletableDeferred<DraftResponse>()
        val gateway = StudioGateway().apply { onDraft = { drafted.await() } }
        val vm = readyStudio(FakeStudioEnvironment(gateway), prompt = "rough notes")

        vm.improvePrompt()
        advanceUntilIdle()
        vm.setPrompt("my own words")
        drafted.complete(DraftResponse(model = "text-1", text = "a polished prompt"))
        advanceUntilIdle()

        assertEquals("my own words", vm.state.value.form.prompt)
        assertFalse(vm.state.value.drafting)
        assertTrue(vm.state.value.draftNote.orEmpty().contains("your text was kept"))
    }

    @Test
    fun anUntouchedPromptTakesTheDraft() = studioTest {
        val gateway = StudioGateway()
        val vm = readyStudio(FakeStudioEnvironment(gateway), prompt = "rough notes")

        vm.improvePrompt()
        advanceUntilIdle()

        assertEquals("a drafted prompt", vm.state.value.form.prompt)
        assertEquals("rough notes", gateway.draftRequests.single().context?.notes)
    }

    @Test
    fun improvingTwiceWhileADraftIsInFlightSendsOneRequest() = studioTest {
        val drafted = CompletableDeferred<DraftResponse>()
        val gateway = StudioGateway().apply { onDraft = { drafted.await() } }
        val vm = readyStudio(FakeStudioEnvironment(gateway))

        vm.improvePrompt()
        advanceUntilIdle()
        vm.improvePrompt()
        advanceUntilIdle()
        drafted.complete(DraftResponse(model = "text-1", text = "a polished prompt"))
        advanceUntilIdle()

        assertEquals(1, gateway.draftRequests.size)
        assertEquals("a polished prompt", vm.state.value.form.prompt)
    }

    // --- references ------------------------------------------------------------------------------

    @Test
    fun aLibraryImageTheCacheDoesNotHoldYetIsCheckedThenAdded() = studioTest {
        val gateway = StudioGateway().apply { onAsset = { id -> Asset(id = id, kind = AssetKind.IMAGE) } }
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        vm.useAsReference("as_old")
        advanceUntilIdle()

        assertEquals(listOf("as_old"), gateway.assetLookups)
        assertEquals(listOf("as_old"), vm.state.value.form.referenceIds)
        assertEquals(StudioTab.GENERATE, vm.state.value.tab)
    }

    @Test
    fun anUnknownAssetThatIsNotAnImageIsRefused() = studioTest {
        val gateway = StudioGateway().apply { onAsset = { id -> Asset(id = id, kind = AssetKind.VIDEO) } }
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        vm.useAsReference("as_clip")
        advanceUntilIdle()

        assertTrue(vm.state.value.form.referenceIds.isEmpty())
        assertEquals("Reference not added", vm.state.value.submitError?.title)
    }

    @Test
    fun anAssetTheGatewayCannotFindIsRefused() = studioTest {
        val gateway = StudioGateway()
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        vm.useAsReference("as_gone")
        advanceUntilIdle()

        assertTrue(vm.state.value.form.referenceIds.isEmpty())
        assertEquals("Reference not added", vm.state.value.submitError?.title)
    }

    // --- jobs ------------------------------------------------------------------------------------

    @Test
    fun aRefusedStopRequestIsShown() = studioTest {
        val env = FakeStudioEnvironment(StudioGateway())
        env.cancelFailure = IllegalStateException("The gateway is unreachable.")
        val vm = StudioViewModel(env, SavedStateHandle())
        advanceUntilIdle()

        vm.cancelJob("job-3")
        advanceUntilIdle()

        assertEquals(listOf("job-3"), env.canceled)
        assertTrue(vm.state.value.pushNote.orEmpty().contains("still waiting"))
    }

    // --- navigation ------------------------------------------------------------------------------

    @Test
    fun usingAnAssetAsAReferenceClosesTheOpenJob() = studioTest {
        val handle = SavedStateHandle()
        val jobs = MutableStateFlow(JobsState(assets = listOf(Asset(id = "as_1", kind = AssetKind.IMAGE))))
        val vm = StudioViewModel(FakeStudioEnvironment(StudioGateway(), jobsFlow = jobs), handle)
        advanceUntilIdle()
        vm.selectTab(StudioTab.JOBS)
        vm.openJob("job-9")

        vm.useAsReference("as_1")

        assertEquals(StudioTab.GENERATE, vm.state.value.tab)
        assertNull(vm.state.value.selectedJobId)
        assertEquals(listOf("as_1"), vm.state.value.form.referenceIds)

        val restored = StudioViewModel(FakeStudioEnvironment(StudioGateway()), handle)
        assertNull(restored.state.value.selectedJobId)
        assertEquals(StudioTab.GENERATE, restored.state.value.tab)
    }

    // --- missing fields and the cover platform ---------------------------------------------------

    @Test
    fun sendingAnEmptyFormSaysWhatIsMissingAndSendsNothing() = studioTest {
        val gateway = StudioGateway()
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()
        assertNull(vm.state.value.shownIssues.first)

        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.shownIssues.prompt)
        assertTrue(gateway.imageRequests.isEmpty())

        vm.setPrompt("a harbour at dusk")
        assertTrue(vm.state.value.shownIssues.isClean)
    }

    @Test
    fun aCoverStartsWithoutAPlatformUntilOneWasUsed() = studioTest {
        val gateway = StudioGateway().apply {
            platformList = listOf(Platform(id = "alpha", name = "Alpha"), Platform(id = "youtube", name = "YouTube"))
        }
        val env = FakeStudioEnvironment(gateway)
        val vm = StudioViewModel(env, SavedStateHandle())
        advanceUntilIdle()
        vm.selectTab(StudioTab.COVER)
        assertNull(vm.state.value.cover.platformId)
        assertNull(vm.state.value.shownCoverIssues.platform)

        env.jobsFlow.value = JobsState(
            jobs = listOf(finished(JobKinds.COMPOSE_COVER, """{"title":"Tide","platform":"youtube"}""")),
        )
        advanceUntilIdle()
        vm.selectTab(StudioTab.GENERATE)
        vm.selectTab(StudioTab.COVER)
        assertEquals("youtube", vm.state.value.cover.platformId)

        vm.setCoverPlatform("alpha")
        vm.selectTab(StudioTab.COVER)
        assertEquals("alpha", vm.state.value.cover.platformId)
    }

    @Test
    fun aFailedDraftIsSaidUnderThePrompt() = studioTest {
        val gateway = StudioGateway().apply { onDraft = { throw IllegalStateException("no text model") } }
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.improvePrompt()
        advanceUntilIdle()
        assertFalse(vm.state.value.drafting)
        assertTrue(vm.state.value.draftNote!!.contains("no text model"))
        assertEquals("a harbour at dusk", vm.state.value.form.prompt)
    }

    // --- catalogue -------------------------------------------------------------------------------

    @Test
    fun withoutAGatewayRefreshCallsNothing() = studioTest {
        val gateway = StudioGateway()
        val env = FakeStudioEnvironment(null)
        val vm = StudioViewModel(env, SavedStateHandle())
        advanceUntilIdle()

        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.models.isEmpty())

        env.api = gateway
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, gateway.catalogueCalls)
        assertEquals(listOf("img-1"), vm.state.value.models.map { it.id })
    }

    @Test
    fun aLoadedCatalogueKeepsTheChosenModelAcrossARefresh() = studioTest {
        val status = Status(amr = AmrStatus(configured = true))
        val gateway = StudioGateway(
            catalogue = { AmrModelList(listOf(imageModel("img-1"), imageModel("img-2"))) },
        ).apply { statusResult = { status } }
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        assertTrue(vm.state.value.loading)
        advanceUntilIdle()

        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.catalogueError)
        assertEquals(listOf("img-1", "img-2"), vm.state.value.models.map { it.id })
        assertEquals("img-1", vm.state.value.form.modelId)
        assertEquals(status, vm.state.value.status)

        vm.setModel("img-2")
        vm.refresh()
        advanceUntilIdle()

        assertEquals(2, gateway.catalogueCalls)
        assertEquals("img-2", vm.state.value.form.modelId)
    }

    @Test
    fun aFirstCatalogueFailureLeavesNothingToSubmit() = studioTest {
        val gateway = StudioGateway(catalogue = { throw IllegalStateException("offline") })
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        assertNotNull(vm.state.value.catalogueError)
        assertTrue(vm.state.value.models.isEmpty())
        assertNull(vm.state.value.form.modelId)
        vm.setPrompt("a harbour at dusk")
        vm.submit()
        advanceUntilIdle()
        assertTrue(gateway.imageRequests.isEmpty())
    }

    @Test
    fun aFailedRefreshKeepsTheCatalogueTheChosenModelAndTheLastStatus() = studioTest {
        val status = Status(amr = AmrStatus(configured = true))
        val gateway = StudioGateway(
            catalogue = { AmrModelList(listOf(imageModel("img-1"), imageModel("img-2"))) },
        ).apply { statusResult = { status } }
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()
        vm.setModel("img-2")

        gateway.catalogue = { throw IllegalStateException("offline") }
        gateway.statusResult = { throw IllegalStateException("offline") }
        vm.refresh()
        advanceUntilIdle()

        assertNotNull(vm.state.value.catalogueError)
        assertEquals(listOf("img-1", "img-2"), vm.state.value.models.map { it.id })
        assertEquals("img-2", vm.state.value.form.modelId)
        assertEquals(status, vm.state.value.status)
    }

    @Test
    fun aCatalogueThatFailedOfflineLoadsItselfWhenTheGatewayIsBack() = studioTest {
        var reachable = false
        val gateway = StudioGateway(
            catalogue = { if (reachable) AmrModelList(listOf(imageModel())) else error("unreachable") },
        )
        val env = FakeStudioEnvironment(gateway, MutableStateFlow(connectionSnapshot(ConnectionState.OFFLINE)))
        val vm = StudioViewModel(env, SavedStateHandle())
        advanceUntilIdle()
        assertNotNull(vm.state.value.catalogueError)

        reachable = true
        env.connectionFlow.value = connectionSnapshot(ConnectionState.ONLINE)
        advanceUntilIdle()

        assertNull(vm.state.value.catalogueError)
        assertEquals("img-1", vm.state.value.form.modelId)

        // Later snapshots of the same connection do not load it again.
        val calls = gateway.catalogueCalls
        env.connectionFlow.value = connectionSnapshot(ConnectionState.ONLINE, checkedAt = 5)
        advanceUntilIdle()
        assertEquals(calls, gateway.catalogueCalls)
    }

    // --- reuse -----------------------------------------------------------------------------------

    private fun finished(kind: String, input: String) =
        Job(id = "old", kind = kind, status = JobStatus.SUCCEEDED, input = parseObject(input))

    @Test
    fun reusingAnImageJobFillsTheFormAndSendsNothing() = studioTest {
        val gateway = StudioGateway(catalogue = { twoImageModels() })
        val handle = SavedStateHandle()
        val env = FakeStudioEnvironment(gateway)
        val vm = readyStudio(env, handle)
        vm.selectTab(StudioTab.JOBS)

        vm.reuseJob(
            finished(
                JobKinds.AMR_IMAGE,
                """{"model":"img-2","prompt":"a lighthouse","platform":"youtube","refAssetIds":["a1"],
                   "seed":42,"params":{"quality":"high"}}""",
            ),
        )
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(StudioTab.GENERATE, state.tab)
        assertNull(state.selectedJobId)
        assertEquals("img-2", state.form.modelId)
        assertEquals("a lighthouse", state.form.prompt)
        assertEquals("youtube", state.form.platformId)
        assertEquals(listOf("a1"), state.form.referenceIds)
        assertEquals("42", state.form.seedText)
        assertEquals(parseObject("""{"quality":"high"}"""), state.form.params)
        assertTrue(gateway.imageRequests.isEmpty())

        // The filled form survives process death like a typed one.
        val restored = StudioViewModel(env, handle)
        assertEquals(state.form, restored.state.value.form)
    }

    @Test
    fun reusingAJobWhileACostIsShownClosesTheQuote() = studioTest {
        val gateway = StudioGateway()
        val vm = readyStudio(FakeStudioEnvironment(gateway))
        vm.submit()
        advanceUntilIdle()
        assertNotNull(vm.state.value.confirm)

        vm.reuseJob(finished(JobKinds.AMR_IMAGE, """{"model":"img-1","prompt":"other"}"""))
        vm.confirmSubmit()
        advanceUntilIdle()

        assertNull(vm.state.value.confirm)
        assertEquals(listOf(false), gateway.confirmFlags)
    }

    @Test
    fun videoAndAudioJobsKeepTheirOwnSettings() {
        val video = formOf(finished(JobKinds.AMR_VIDEO, """{"model":"v","prompt":"waves","durationSec":8.0}"""))!!
        assertEquals(GenerationKind.VIDEO, video.kind)
        assertEquals(8, video.durationSec)

        val speech = formOf(
            finished(JobKinds.AMR_AUDIO, """{"model":"s","voice":"ada","params":{"text":"Hello","speed":1.2}}"""),
        )!!
        assertEquals("Hello", speech.prompt)
        assertEquals("ada", speech.voice)
        assertEquals(parseObject("""{"speed":1.2}"""), speech.params)

        val music = formOf(finished(JobKinds.AMR_AUDIO, """{"model":"m","params":{"prompt":"slow piano"}}"""))!!
        assertEquals("slow piano", music.prompt)
        assertTrue(music.params.isEmpty())
    }

    @Test
    fun aJobTheFormCannotDescribeOffersNoReuse() = studioTest {
        val vm = readyStudio(FakeStudioEnvironment(StudioGateway()))
        assertFalse(vm.canReuse(finished(JobKinds.COMPOSE_COVER, """{"title":"T"}""")))
        assertFalse(vm.canReuse(finished(JobKinds.AMR_IMAGE, """{"prompt":"no model"}""")))
        assertFalse(vm.canReuse(Job(id = "x", kind = JobKinds.AMR_IMAGE, status = JobStatus.FAILED)))
    }

    // --- without a gateway -----------------------------------------------------------------------

    @Test
    fun theFormLoadsWithoutAGatewayAndDropsAPlatformChosenWithOne() = studioTest {
        val gateway = StudioGateway().apply { mediaOnly = true }
        val env = FakeStudioEnvironment(gateway, connectionFlow = MutableStateFlow(cloudSnapshot()))
        val vm = readyStudio(env, SavedStateHandle(mapOf("studio.platform" to "youtube")))

        assertTrue(vm.state.value.standalone)
        assertNull(vm.state.value.catalogueError)
        assertNull(vm.state.value.form.platformId)

        vm.submit()
        advanceUntilIdle()
        assertNotNull("the price is still confirmed first", vm.state.value.confirm)
        vm.confirmSubmit()
        advanceUntilIdle()

        assertEquals(listOf(false, true), gateway.confirmFlags)
        assertTrue(gateway.imageRequests.all { it.platform == null })
    }

    @Test
    fun aListAGatewayFailsToSendIsStillAnError() = studioTest {
        val gateway = StudioGateway(catalogue = { throw notFound("models") })
        val vm = StudioViewModel(FakeStudioEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        assertNotNull(vm.state.value.catalogueError)
    }

    @Test
    fun aFailureWithoutAGatewayNeverSpeaksOfOne() {
        val codes = listOf("unauthorized", "quota_exceeded", "rate_limited", "invalid_request", "conflict", "job_failed", "internal")
        codes.forEach { code ->
            val message = StudioErrors.from(
                com.opdapk.core.network.GatewayException(code, "The service said no.", httpStatus = 400),
                GenerationKind.VIDEO,
                standalone = true,
            )
            val text = "${message.title} ${message.body} ${message.detail.orEmpty()}"
            assertFalse("$code: $text", text.contains("gateway", ignoreCase = true) || text.contains("host", ignoreCase = true))
        }
        val offline = com.opdapk.core.network.GatewayException.transport(
            com.opdapk.core.network.GatewayException.UNREACHABLE,
            "Open Design Cloud could not be reached.",
        )
        assertEquals("Open Design is out of reach", StudioErrors.from(offline, standalone = true).title)
        val needs = StudioErrors.from(com.opdapk.core.network.GatewayException.needsGateway(), standalone = true)
        assertTrue(needs.needsSetup)
    }
}
