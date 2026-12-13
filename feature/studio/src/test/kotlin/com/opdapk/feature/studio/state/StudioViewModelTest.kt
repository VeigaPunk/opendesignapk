package com.opdapk.feature.studio.state

import androidx.lifecycle.SavedStateHandle
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrStatus
import com.opdapk.core.model.CostConfirmation
import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.Job
import com.opdapk.core.model.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    // --- navigation ------------------------------------------------------------------------------

    @Test
    fun usingAnAssetAsAReferenceClosesTheOpenJob() = studioTest {
        val handle = SavedStateHandle()
        val vm = StudioViewModel(FakeStudioEnvironment(StudioGateway()), handle)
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
}
