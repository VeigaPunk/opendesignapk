package com.opdapk.feature.library

import androidx.lifecycle.SavedStateHandle
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Page
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * What the Library does when answers arrive late, taps arrive twice or the gateway changes: a
 * request is sent once, and an answer only lands on the list, asset or job it was asked for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryStaleAnswerTest {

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

    private fun libraryTest(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcher.scheduler) { body() }

    private fun TestScope.startCollecting(vm: LibraryViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.assets.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.jobs.collect { } }
    }

    @Test
    fun aFilterChosenWhileTheFirstPageLoadsIsSentAndTheOldAnswerIsDropped() = libraryTest {
        val gateway = TestGateway()
        val firstPage = CompletableDeferred<Unit>()
        gateway.onAssets = { call ->
            if (call.kind == null) {
                firstPage.await()
                Page(items = listOf(asset("image-1"), asset("video-old", kind = AssetKind.VIDEO)), nextCursor = "unfiltered-2")
            } else {
                Page(items = listOf(asset("video-1", kind = AssetKind.VIDEO)), nextCursor = null)
            }
        }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        runCurrent()

        vm.setKind(AssetKind.VIDEO)
        runCurrent()
        assertEquals(listOf<AssetKind?>(null, AssetKind.VIDEO), gateway.assetCalls.map { it.kind })

        firstPage.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("video-1"), vm.assets.value.map { it.id })
        assertFalse("the unfiltered cursor must not be kept", vm.assetPage.value.hasMore)
        assertFalse(vm.assetPage.value.busy)
    }

    @Test
    fun anAnswerForTheAssetOpenedBeforeIsNotShownOrDeletedAsTheOneOpenNow() = libraryTest {
        val gateway = TestGateway()
        val gates = mapOf("a1" to CompletableDeferred<Unit>(), "b1" to CompletableDeferred<Unit>())
        gateway.onAsset = { id ->
            gates.getValue(id).await()
            asset(id, name = "Asset $id")
        }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        vm.openAsset("a1")
        runCurrent()
        vm.closeAsset()
        vm.openAsset("b1")
        runCurrent()
        gates.getValue("b1").complete(Unit)
        runCurrent()
        gates.getValue("a1").complete(Unit)
        advanceUntilIdle()

        assertEquals("b1", vm.openAssetId.value)
        assertEquals("b1", vm.assetDetail.value.asset?.id)

        vm.deleteOpenAsset()
        advanceUntilIdle()
        assertEquals(listOf("b1"), gateway.deletedAssetIds)
    }

    @Test
    fun confirmingADeleteTwiceSendsOneRequestAndClosesTheViewer() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { id -> asset(id) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()

        vm.deleteOpenAsset()
        vm.deleteOpenAsset()
        advanceUntilIdle()

        assertEquals(listOf("a1"), gateway.deletedAssetIds)
        assertNull("the viewer of a deleted asset closes", vm.openAssetId.value)
        assertNull(vm.assetDetail.value.error)
        assertEquals("Deleted from the gateway.", vm.notice.first().text)
    }

    @Test
    fun aDeleteGoesThroughTheSharedCacheOnceAndARefusedOneKeepsTheAsset() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { id -> asset(id) }
        val env = FakeLibraryEnvironment(gateway)
        env.assetCache.value = listOf(asset("a1"), asset("b1"))
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        gateway.onDeleteAsset = {
            throw GatewayException(code = "conflict", message = "A job is still using this file.", httpStatus = 409)
        }
        vm.openAsset("b1")
        advanceUntilIdle()
        vm.deleteOpenAsset()
        advanceUntilIdle()
        assertEquals("A job is still using this file.", vm.assetDetail.value.error)
        assertFalse(vm.assetDetail.value.deleting)
        assertEquals("b1", vm.openAssetId.value)
        assertTrue(env.assetCache.value.any { it.id == "b1" })
        assertTrue(vm.assets.value.any { it.id == "b1" })

        gateway.onDeleteAsset = {}
        vm.closeAsset()
        vm.openAsset("a1")
        advanceUntilIdle()
        vm.deleteOpenAsset()
        vm.deleteOpenAsset()
        advanceUntilIdle()

        assertEquals(listOf("b1", "a1"), env.deleteRequests)
        assertEquals(listOf("b1"), env.assetCache.value.map { it.id })
        assertFalse(vm.assets.value.any { it.id == "a1" })
        assertNull(vm.openAssetId.value)
    }

    @Test
    fun aDeleteThatFinishesAfterAnotherAssetOpenedLeavesThatAssetOpen() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { id -> asset(id) }
        val deleteGate = CompletableDeferred<Unit>()
        val gated = object : GatewayApi by gateway {
            override suspend fun deleteAsset(id: String) {
                gateway.deleteAsset(id)
                deleteGate.await()
            }
        }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gated), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()
        vm.deleteOpenAsset()
        runCurrent()

        vm.closeAsset()
        vm.openAsset("b1")
        advanceUntilIdle()
        deleteGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("b1", vm.openAssetId.value)
        assertEquals("b1", vm.assetDetail.value.asset?.id)
        assertFalse(vm.assetDetail.value.deleting)
    }

    @Test
    fun confirmingASendAgainTwiceCreatesOneJob() = libraryTest {
        val gateway = TestGateway()
        gateway.onJob = {
            job(
                id = "job-1",
                kind = JobKinds.MEDIA_PROBE,
                status = JobStatus.FAILED,
                input = jsonObject("""{"assetId":"asset-1"}"""),
                error = ErrorBody(code = "upstream_error", message = "The probe failed.", retryable = true),
            )
        }
        gateway.onProbe = { job(id = "job-2", status = JobStatus.QUEUED) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        vm.openJob("job-1")
        advanceUntilIdle()

        vm.retryOpenJob()
        vm.retryOpenJob()
        advanceUntilIdle()

        assertEquals(listOf("asset-1"), gateway.probedAssetIds)
    }

    @Test
    fun confirmingAStopTwiceSendsOneCancel() = libraryTest {
        val gateway = TestGateway()
        val running = job(id = "job-1", kind = JobKinds.MEDIA_RENDER, status = JobStatus.RUNNING)
        gateway.onJob = { running }
        gateway.onCancelJob = { running.copy(status = JobStatus.CANCELED) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        vm.openJob("job-1")
        advanceUntilIdle()

        vm.cancelOpenJob()
        vm.cancelOpenJob()
        advanceUntilIdle()

        assertEquals(listOf("job-1"), gateway.cancelledJobIds)
        assertNull(vm.jobDetail.value.error)
    }

    @Test
    fun aCancelAnswerForTheJobOpenedBeforeIsNotShownOnTheOneOpenNow() = libraryTest {
        val gateway = TestGateway()
        val first = job(id = "job-1", kind = JobKinds.MEDIA_RENDER, status = JobStatus.RUNNING)
        val second = job(id = "job-2", kind = JobKinds.MEDIA_PROBE, status = JobStatus.SUCCEEDED)
        gateway.onJob = { id -> if (id == "job-1") first else second }
        val cancelGate = CompletableDeferred<Unit>()
        gateway.onCancelJob = {
            cancelGate.await()
            first.copy(status = JobStatus.CANCELED)
        }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        vm.openJob("job-1")
        advanceUntilIdle()
        vm.cancelOpenJob()
        runCurrent()

        vm.closeJob()
        vm.openJob("job-2")
        advanceUntilIdle()
        cancelGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("job-2", vm.jobDetail.value.job?.id)
        assertNull(vm.jobDetail.value.outcome)
        assertEquals(JobStatus.CANCELED, vm.jobs.value.first { it.id == "job-1" }.status)
    }

    @Test
    fun aDownloadShowsProgressOnlyOnItsOwnAssetAndReportsWhenItEnds() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { id -> asset(id, name = "$id.png") }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()

        val saved = mutableListOf<String>()
        val finish = CompletableDeferred<Unit>()
        lateinit var report: (Float?) -> Unit
        val save: suspend (GatewayApi, Asset, (Float?) -> Unit) -> Result<String> = { _, target, onProgress ->
            saved += target.id
            report = onProgress
            finish.await()
            Result.success(target.name)
        }
        vm.downloadOpenAsset(save)
        vm.downloadOpenAsset(save)
        runCurrent()
        assertEquals("a second tap must not save the file twice", listOf("a1"), saved)
        report(0.5f)
        assertEquals(0.5f, vm.assetDetail.value.downloadFraction!!, 0.001f)

        vm.closeAsset()
        vm.openAsset("b1")
        advanceUntilIdle()
        report(0.75f)
        assertFalse("another asset is not the one downloading", vm.assetDetail.value.downloading)
        assertNull(vm.assetDetail.value.downloadFraction)

        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals("Saved to Downloads as a1.png", vm.notice.first().text)
        assertFalse(vm.assetDetail.value.downloading)
    }

    @Test
    fun aFailedDownloadSaysWhy() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { id -> asset(id) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()

        vm.downloadOpenAsset { _, _, _ -> Result.failure(IllegalStateException("The download stopped before the file was complete.")) }
        advanceUntilIdle()

        assertEquals("The download stopped before the file was complete.", vm.notice.first().text)
        assertFalse(vm.assetDetail.value.downloading)
    }

    @Test
    fun anotherGatewayReReadsTheOpenAssetInsteadOfShowingTheOldOne() = libraryTest {
        val first = TestGateway()
        first.onAssets = { Page(items = listOf(asset("a1"), asset("only-on-first")), nextCursor = null) }
        first.onAsset = { id -> asset(id, name = "On the first gateway") }
        val second = TestGateway()
        second.onAssets = { Page(items = listOf(asset("only-on-second")), nextCursor = null) }
        val env = FakeLibraryEnvironment(first)
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()
        assertEquals("On the first gateway", vm.assetDetail.value.asset?.name)

        // A new pairing is published as CONNECTING with the new client, then ONLINE once checked.
        env.api = second
        env.connectionFlow.value = connectionSnapshot(ConnectionState.CONNECTING)
        runCurrent()
        env.connectionFlow.value = connectionSnapshot(ConnectionState.ONLINE)
        advanceUntilIdle()

        assertEquals(listOf("a1"), second.requestedAssetIds)
        assertNull(vm.assetDetail.value.asset)
        assertTrue("the new gateway does not have it", vm.assetDetail.value.missing)
        assertEquals(listOf("only-on-second"), vm.assets.value.map { it.id })
    }

    @Test
    fun aLateAnswerFromThePreviousGatewayIsNotShown() = libraryTest {
        val first = TestGateway()
        val late = CompletableDeferred<Unit>()
        first.onAsset = { id ->
            late.await()
            asset(id, name = "On the first gateway")
        }
        val second = TestGateway()
        val env = FakeLibraryEnvironment(first)
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        runCurrent()

        env.api = second
        env.connectionFlow.value = connectionSnapshot(ConnectionState.CONNECTING)
        advanceUntilIdle()
        late.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.assetDetail.value.asset)
        assertTrue(vm.assetDetail.value.missing)
    }

    @Test
    fun unpairingClearsTheOpenAssetAndTheLists() = libraryTest {
        val gateway = TestGateway()
        gateway.onAssets = { Page(items = listOf(asset("a1")), nextCursor = null) }
        gateway.onAsset = { id -> asset(id) }
        val env = FakeLibraryEnvironment(gateway)
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        vm.openAsset("a1")
        advanceUntilIdle()

        env.api = null
        env.connectionFlow.value = connectionSnapshot(ConnectionState.UNPAIRED)
        advanceUntilIdle()

        assertNull(vm.assetDetail.value.asset)
        assertTrue(vm.assets.value.isEmpty())
    }
}
