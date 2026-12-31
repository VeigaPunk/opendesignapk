package com.opdapk.feature.library

import androidx.lifecycle.SavedStateHandle
import com.opdapk.core.data.connect.sharedFileName
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Page
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the Library shows and sends when it is driven by the gateway and the live cache. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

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

    /** The lists are `WhileSubscribed`, so something must collect them before they compute. */
    private fun TestScope.startCollecting(vm: LibraryViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.assets.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.jobs.collect { } }
    }

    @Test
    fun comingBackOnlineReloadsBothLists() = libraryTest {
        val gateway = TestGateway()
        val environment = FakeLibraryEnvironment(
            gateway,
            connectionFlow = MutableStateFlow(connectionSnapshot(ConnectionState.OFFLINE)),
        )
        val vm = LibraryViewModel(environment, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        assertEquals(1, gateway.assetCalls.size)
        assertEquals(1, gateway.jobCalls.size)

        // The gateway is reachable again: refresh() reports ONLINE after the failed attempt.
        environment.connectionFlow.value = connectionSnapshot(ConnectionState.CONNECTING)
        advanceUntilIdle()
        assertEquals("connecting alone must not re-read the lists", 1, gateway.assetCalls.size)
        environment.connectionFlow.value = connectionSnapshot(ConnectionState.ONLINE)
        advanceUntilIdle()

        assertEquals(2, gateway.assetCalls.size)
        assertEquals(2, gateway.jobCalls.size)
    }

    @Test
    fun filtersGoToTheGatewayAndEachFilterChangeReloadsTheFirstPage() = libraryTest {
        val gateway = TestGateway()
        gateway.onAssets = { Page(items = listOf(asset("a1", name = "First")), nextCursor = null) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        assertEquals(1, gateway.assetCalls.size)
        val initial = gateway.assetCalls.single()
        assertNull(initial.kind)
        assertNull(initial.origin)
        assertNull(initial.synthetic)
        assertNull(initial.cursor)

        vm.setKind(AssetKind.AUDIO)
        advanceUntilIdle()
        assertEquals(2, gateway.assetCalls.size)
        val byKind = gateway.assetCalls.last()
        assertEquals(AssetKind.AUDIO, byKind.kind)
        assertNull(byKind.origin)
        assertNull(byKind.cursor)

        vm.setOrigin(AssetOrigin.RENDER)
        advanceUntilIdle()
        assertEquals(3, gateway.assetCalls.size)
        val byOrigin = gateway.assetCalls.last()
        assertEquals(AssetKind.AUDIO, byOrigin.kind)
        assertEquals(AssetOrigin.RENDER, byOrigin.origin)
        assertNull(byOrigin.cursor)

        vm.setSynthetic(SyntheticFilter.NOT_SYNTHETIC)
        advanceUntilIdle()
        assertEquals(4, gateway.assetCalls.size)
        val bySynthetic = gateway.assetCalls.last()
        assertEquals(false, bySynthetic.synthetic)
        assertNull(bySynthetic.cursor)
    }

    @Test
    fun clearingTheFiltersKeepsTheSearchAndTheOrder() = libraryTest {
        val gateway = TestGateway()
        gateway.onAssets = { Page(items = listOf(asset("a1", name = "First")), nextCursor = null) }
        val saved = SavedStateHandle()
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), saved)
        startCollecting(vm)
        advanceUntilIdle()
        vm.setKind(AssetKind.AUDIO)
        vm.setOrigin(AssetOrigin.RENDER)
        vm.setSynthetic(SyntheticFilter.ONLY_SYNTHETIC)
        vm.setSearch("first")
        vm.setSort(AssetSort.NAME)
        advanceUntilIdle()

        vm.clearFilterChoices()
        advanceUntilIdle()

        val expected = AssetQuery(search = "first", sort = AssetSort.NAME)
        assertEquals(expected, vm.query.value)
        val last = gateway.assetCalls.last()
        assertNull(last.kind)
        assertNull(last.origin)
        assertNull(last.synthetic)
        assertEquals(expected, LibraryViewModel(FakeLibraryEnvironment(gateway), saved).query.value)
    }

    @Test
    fun aLiveAssetAppearsWithoutAFetchAndADeletedAssetStaysGone() = libraryTest {
        val gateway = TestGateway()
        gateway.onAssets = { Page(items = listOf(asset("a1", name = "First")), nextCursor = null) }
        gateway.onAsset = { id -> asset(id, name = "First") }
        val env = FakeLibraryEnvironment(gateway)
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        assertEquals(1, gateway.assetCalls.size)

        env.assetCache.value = listOf(asset("live-1", name = "Pushed by the gateway"))
        advanceUntilIdle()
        assertTrue(vm.assets.value.any { it.id == "live-1" })
        assertEquals("a live row must not trigger a fetch", 1, gateway.assetCalls.size)

        assertTrue("the first page is on screen before the delete", vm.assets.value.any { it.id == "a1" })
        vm.openAsset("a1")
        advanceUntilIdle()
        vm.deleteOpenAsset()
        advanceUntilIdle()

        assertEquals(listOf("a1"), gateway.deletedAssetIds)
        assertFalse(vm.assets.value.any { it.id == "a1" })

        env.assetCache.value = listOf(
            asset("a1", name = "A stale event"),
            asset("live-1", name = "Pushed by the gateway"),
        )
        advanceUntilIdle()
        assertFalse("a deleted asset must not return from the live cache", vm.assets.value.any { it.id == "a1" })
    }

    @Test
    fun retryingAFailedJobCreatesANewJobThroughTheSameRoute() = libraryTest {
        val gateway = TestGateway()
        val failed = job(
            id = "job-1",
            kind = JobKinds.MEDIA_PROBE,
            status = JobStatus.FAILED,
            input = jsonObject("""{"assetId":"asset-1"}"""),
            error = ErrorBody(
                code = "upstream_error",
                message = "The probe could not read the file.",
                retryable = true,
                detail = jsonObject("""{"stage":"probe","ffprobe":"not found"}"""),
            ),
        )
        gateway.onJob = { failed }
        gateway.onProbe = { job(id = "job-2", kind = JobKinds.MEDIA_PROBE, status = JobStatus.QUEUED) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)

        vm.openJob("job-1")
        advanceUntilIdle()
        assertEquals(listOf("job-1"), gateway.requestedJobIds)
        assertEquals(JobStatus.FAILED, vm.jobDetail.value.job?.status)

        vm.retryOpenJob()
        advanceUntilIdle()

        assertEquals(listOf("asset-1"), gateway.probedAssetIds)
        val outcome = vm.jobDetail.value.outcome
        assertNotNull(outcome)
        assertTrue("the outcome must say a new job was created: $outcome", outcome!!.contains("new job"))
        assertTrue(vm.jobs.value.any { it.id == "job-2" })
        assertFalse(vm.jobDetail.value.acting)
    }

    @Test
    fun cancellingAnActiveJobUsesTheGatewayAndMarksItCancelledInTheList() = libraryTest {
        val gateway = TestGateway()
        val running = job(
            id = "job-1",
            kind = JobKinds.MEDIA_RENDER,
            status = JobStatus.RUNNING,
            input = jsonObject("""{"assetId":"asset-1","platform":"youtube"}"""),
        )
        gateway.onJob = { running }
        gateway.onCancelJob = { running.copy(status = JobStatus.CANCELED) }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)

        vm.openJob("job-1")
        advanceUntilIdle()
        assertTrue(vm.jobDetail.value.canCancel)

        vm.cancelOpenJob()
        advanceUntilIdle()

        assertEquals(listOf("job-1"), gateway.cancelledJobIds)
        assertEquals(JobStatus.CANCELED, vm.jobs.value.first { it.id == "job-1" }.status)
        assertEquals("Stopped waiting for this job.", vm.jobDetail.value.outcome)
    }

    @Test
    fun anUploadReportsProgressFinishesDoneAndAddsItsAsset() = libraryTest {
        val gateway = TestGateway()
        gateway.uploadProgress = 10L to 100L
        gateway.uploadedAsset = asset("uploaded-1", name = "cover.png")
        val gate = CompletableDeferred<Unit>()
        gateway.uploadGate = gate
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        vm.enqueueUpload(TestUploadSource(fileName = "cover.png", sizeBytes = 100))
        runCurrent()

        val running = vm.uploads.value.single()
        assertEquals(UploadStatus.RUNNING, running.status)
        assertEquals(10L, running.bytesSent)
        assertEquals(100L, running.totalBytes)
        assertEquals(0.1f, running.fraction!!, 0.001f)

        gate.complete(Unit)
        advanceUntilIdle()

        val done = vm.uploads.value.single()
        assertEquals(UploadStatus.DONE, done.status)
        assertEquals("uploaded-1", done.assetId)
        assertTrue(vm.assets.value.any { it.id == "uploaded-1" })
        assertEquals(1, gateway.uploadedSources.size)
    }

    @Test
    fun cancellingAnUploadMarksItCancelledAndStoresNothing() = libraryTest {
        val gateway = TestGateway()
        gateway.uploadedAsset = asset("never-created", name = "never.png")
        gateway.uploadGate = CompletableDeferred()
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        vm.enqueueUpload(TestUploadSource(fileName = "large.mov", sizeBytes = 50))
        runCurrent()
        val id = vm.uploads.value.single().id

        vm.cancelUpload(id)
        advanceUntilIdle()

        val cancelled = vm.uploads.value.single()
        assertEquals(UploadStatus.CANCELED, cancelled.status)
        assertEquals("Cancelled. Nothing was stored.", cancelled.message)
        assertFalse(vm.assets.value.any { it.id == "never-created" })
        assertEquals(1, gateway.uploadedSources.size)
    }

    @Test
    fun anOversizedSourceIsRefusedWithoutARequest() = libraryTest {
        val gateway = TestGateway()
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()

        val source = TestUploadSource(fileName = "huge.mov", sizeBytes = 4L * 1024 * 1024 * 1024 + 1)
        assertNotNull(refuseUpload(source))
        vm.enqueueUpload(source)
        advanceUntilIdle()

        val refused = vm.uploads.value.single()
        assertEquals(UploadStatus.FAILED, refused.status)
        assertTrue("the message must explain the limit: ${refused.message}", refused.message!!.contains("4 GB"))
        assertTrue(gateway.uploadedSources.isEmpty())
    }

    @Test
    fun selectionsAndTheOpenAssetSurviveANewViewModelWithTheSameSavedState() = libraryTest {
        val saved = SavedStateHandle()
        val gateway = TestGateway()
        gateway.onAssets = { Page(items = listOf(asset("a1", name = "First")), nextCursor = null) }
        gateway.onAsset = { id -> asset(id, name = "First") }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), saved)
        startCollecting(vm)
        advanceUntilIdle()

        vm.setKind(AssetKind.AUDIO)
        advanceUntilIdle()
        vm.setOrigin(AssetOrigin.RENDER)
        advanceUntilIdle()
        vm.setSynthetic(SyntheticFilter.ONLY_SYNTHETIC)
        advanceUntilIdle()
        vm.setSearch("sunset")
        vm.setSort(AssetSort.NAME)
        vm.selectTab(LibraryTab.JOBS)
        vm.setLayout(AssetLayout.LIST)
        vm.openAsset("a1")
        advanceUntilIdle()

        val restored = LibraryViewModel(FakeLibraryEnvironment(TestGateway()), saved)
        advanceUntilIdle()

        assertEquals(
            AssetQuery(
                kind = AssetKind.AUDIO,
                origin = AssetOrigin.RENDER,
                synthetic = SyntheticFilter.ONLY_SYNTHETIC,
                search = "sunset",
                sort = AssetSort.NAME,
            ),
            restored.query.value,
        )
        assertEquals(LibraryTab.JOBS, restored.tab.value)
        assertEquals(AssetLayout.LIST, restored.layout.value)
        assertEquals("a1", restored.openAssetId.value)
    }

    @Test
    fun openingADeletedAssetMarksItMissingAndRemovesItFromTheList() = libraryTest {
        val gateway = TestGateway()
        val gone = asset("gone", name = "Removed")
        gateway.onAssets = { Page(items = listOf(gone), nextCursor = null) }
        gateway.onAsset = {
            throw GatewayException(code = "not_found", message = "That asset no longer exists.", httpStatus = 404)
        }
        val env = FakeLibraryEnvironment(gateway)
        env.assetCache.value = listOf(gone)
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        advanceUntilIdle()
        assertTrue(vm.assets.value.any { it.id == "gone" })

        vm.openAsset("gone")
        advanceUntilIdle()

        assertTrue(vm.assetDetail.value.missing)
        assertNull(vm.assetDetail.value.asset)
        assertFalse(vm.assets.value.any { it.id == "gone" })
    }

    @Test
    fun deletingWithoutAGatewaySaysTheFileLeftThisPhone() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { asset("a1") }
        val env = FakeLibraryEnvironment(gateway, connectionFlow = MutableStateFlow(cloudSnapshot()))
        val vm = LibraryViewModel(env, SavedStateHandle())
        startCollecting(vm)
        vm.openAsset("a1")
        advanceUntilIdle()

        vm.deleteOpenAsset()
        advanceUntilIdle()

        assertEquals("Deleted from this phone.", vm.notice.first().text)
    }

    @Test
    fun sharingHandsOverTheOpenAssetOnceAndSaysWhyItFailed() = libraryTest {
        val gateway = TestGateway()
        gateway.onAsset = { asset("a1") }
        val vm = LibraryViewModel(FakeLibraryEnvironment(gateway), SavedStateHandle())
        startCollecting(vm)
        vm.openAsset("a1")
        advanceUntilIdle()
        val handed = mutableListOf<String>()
        val answer = kotlinx.coroutines.CompletableDeferred<String?>()

        repeat(2) {
            vm.shareOpenAsset { _, target ->
                handed += target.id
                answer.await()
            }
            advanceUntilIdle()
        }
        assertEquals(listOf("a1"), handed)
        assertTrue(vm.assetDetail.value.sharing)

        answer.complete("No app on this phone can take this file.")
        advanceUntilIdle()
        assertFalse(vm.assetDetail.value.sharing)
        assertEquals("No app on this phone can take this file.", vm.notice.first().text)
    }

    @Test
    fun noticesSentBeforeTheScreenCollectsAreAllKept() = libraryTest {
        val vm = LibraryViewModel(FakeLibraryEnvironment(TestGateway()), SavedStateHandle())
        vm.notify("First")
        vm.notify("Second")
        vm.notify("Third")

        val received = mutableListOf<String>()
        vm.notice.take(3).collect { received += it.text }

        assertEquals(listOf("First", "Second", "Third"), received)
    }

    @Test
    fun noticesArrivingWhileOneIsOnScreenAreShownInOrder() = libraryTest {
        val vm = LibraryViewModel(FakeLibraryEnvironment(TestGateway()), SavedStateHandle())
        val shown = mutableListOf<String>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.notice.collect { current ->
                shown += current.text
                delay(4_000)
            }
        }

        vm.notify("First")
        runCurrent()
        assertEquals(listOf("First"), shown)

        // Sent while the first snackbar's four seconds are still running: none may replace it.
        vm.notify("Second")
        vm.notify("Third")
        runCurrent()
        assertEquals(listOf("First"), shown)

        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(listOf("First", "Second", "Third"), shown)
        collector.cancel()
    }

    @Test
    fun aSharedFileNameIsSafeAndKeepsItsType() {
        fun name(name: String, mime: String) = sharedFileName(asset("a1", name = name).copy(mime = mime))
        assertEquals("harbour.png", name("harbour.png", "image/png"))
        assertEquals("a_b_c.mp4", name("a/b c", "video/mp4"))
        assertEquals("asset.png", name("", "image/png"))
        assertFalse(name("../../x.png", "image/png").contains('/'))
        assertFalse(name("..", "image/png").startsWith("."))
    }
}
