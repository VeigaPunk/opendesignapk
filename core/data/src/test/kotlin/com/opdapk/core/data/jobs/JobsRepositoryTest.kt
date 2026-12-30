package com.opdapk.core.data.jobs

import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.FakePairingStore
import com.opdapk.core.data.asset
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.job
import com.opdapk.core.data.pairing
import com.opdapk.core.data.repositoryScope
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Health
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Page
import com.opdapk.core.model.Status
import com.opdapk.core.network.BytesUploadSource
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class JobsRepositoryTest {

    @Test
    fun anAssetEventLandsOnTopAndTheSameIdReplacesIt() = runTest {
        val api = LibraryApi()
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.AssetChanged(asset("a1", "2026-12-11T10:00:00Z")))
        advanceUntilIdle()
        assertEquals(listOf("a1"), jobs.state.value.assets.map { it.id })

        api.eventStream.tryEmit(GatewayEvent.AssetChanged(asset("a2", "2026-12-11T10:05:00Z", name = "newer")))
        advanceUntilIdle()
        assertEquals(listOf("a2", "a1"), jobs.state.value.assets.map { it.id })

        api.eventStream.tryEmit(GatewayEvent.AssetChanged(asset("a1", "2026-12-11T10:00:00Z", name = "renamed")))
        advanceUntilIdle()
        assertEquals(listOf("a2", "a1"), jobs.state.value.assets.map { it.id })
        assertEquals("renamed", jobs.state.value.assets.single { it.id == "a1" }.name)
        assertEquals(0, api.assetCalls)
    }

    @Test
    fun connectedRefetchesBothListsIncludingTheFirstConnect() = runTest {
        val api = LibraryApi().apply {
            jobItems = listOf(job("j1", "2026-12-11T10:00:00Z"))
            assetItems = listOf(asset("a1", "2026-12-11T10:00:00Z"))
        }
        val jobs = connectedJobs(api)
        assertEquals(0, api.jobsCalls)
        assertEquals(0, api.assetCalls)

        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()

        assertEquals(1, api.jobsCalls)
        assertEquals(1, api.assetCalls)
        assertTrue(jobs.state.value.loaded)
        assertEquals(listOf("j1"), jobs.state.value.jobs.map { it.id })
        assertEquals(listOf("a1"), jobs.state.value.assets.map { it.id })

        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()
        assertEquals(2, api.jobsCalls)
        assertEquals(2, api.assetCalls)
    }

    @Test
    fun aDisconnectKeepsTheLastKnownLists() = runTest {
        val api = LibraryApi().apply {
            jobItems = listOf(job("j1", "2026-12-11T10:00:00Z"))
            assetItems = listOf(asset("a1", "2026-12-11T10:00:00Z"))
        }
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()

        api.eventStream.tryEmit(GatewayEvent.Disconnected("stream dropped"))
        advanceUntilIdle()

        assertEquals(listOf("j1"), jobs.state.value.jobs.map { it.id })
        assertEquals(listOf("a1"), jobs.state.value.assets.map { it.id })
        assertEquals(1, api.jobsCalls)
    }

    @Test
    fun anUnreadableSourceDoesNotMarkTheGatewayOffline() = runTest {
        val api = LibraryApi().apply {
            uploadFailure = GatewayException.transport(
                GatewayException.SOURCE_UNREADABLE,
                "That file could not be read.",
                retryable = false,
            )
        }
        val (gateway, jobs) = connectedSession(api)

        val result = jobs.upload(BytesUploadSource("plain text".toByteArray(), fileName = "notes.txt"))

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as GatewayException
        assertEquals(GatewayException.SOURCE_UNREADABLE, failure.code)
        assertEquals("That file could not be read.", failure.message)
        assertEquals("That file could not be read.", jobs.state.value.error)
        assertEquals(ConnectionState.ONLINE, gateway.state.value.state)
    }

    @Test
    fun aTransportFailureOnUploadStillMarksTheGatewayOffline() = runTest {
        val api = LibraryApi().apply {
            uploadFailure = GatewayException.transport(
                GatewayException.UNREACHABLE,
                "The gateway could not be reached.",
            )
        }
        val (gateway, jobs) = connectedSession(api)

        val result = jobs.upload(BytesUploadSource("plain text".toByteArray(), fileName = "notes.txt"))

        assertTrue(result.isFailure)
        assertEquals(GatewayException.UNREACHABLE, (result.exceptionOrNull() as GatewayException).code)
        assertEquals(ConnectionState.OFFLINE, gateway.state.value.state)
        assertEquals("The gateway could not be reached.", gateway.state.value.error)
    }

    @Test
    fun aStoppedJobLandsInTheCacheWithoutAnEvent() = runTest {
        val api = LibraryApi().apply { jobItems = listOf(job("j1", "2026-12-11T10:00:00Z").copy(status = JobStatus.RUNNING)) }
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()
        assertEquals(JobStatus.RUNNING, jobs.state.value.jobs.single().status)
        api.cancelResult = { id -> job(id, "2026-12-11T10:00:00Z").copy(status = JobStatus.CANCELED) }

        jobs.cancelJob("j1")

        assertEquals(listOf("j1"), api.cancelCalls)
        assertEquals(JobStatus.CANCELED, jobs.state.value.jobs.single().status)
    }

    @Test
    fun aRefusedStopThrowsAndLeavesTheJobRunning() = runTest {
        val api = LibraryApi().apply { jobItems = listOf(job("j1", "2026-12-11T10:00:00Z").copy(status = JobStatus.RUNNING)) }
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()
        api.cancelResult = { throw GatewayException(code = "conflict", message = "Already finishing.", httpStatus = 409) }

        val thrown = runCatching { jobs.cancelJob("j1") }.exceptionOrNull()

        assertEquals("Already finishing.", (thrown as GatewayException).message)
        assertEquals("Already finishing.", jobs.state.value.error)
        assertEquals(JobStatus.RUNNING, jobs.state.value.jobs.single().status)
    }

    @Test
    fun stoppingWhileUnpairedThrowsInsteadOfDoingNothing() = runTest {
        val api = LibraryApi()
        val gateway = GatewayRepository(FakePairingStore(), { _, _ -> api }, repositoryScope())
        val jobs = JobsRepository(gateway)
        advanceUntilIdle()

        val thrown = runCatching { jobs.cancelJob("j1") }.exceptionOrNull()

        assertEquals("not_paired", (thrown as GatewayException).code)
        assertTrue(api.cancelCalls.isEmpty())
    }

    @Test
    fun aDeletedAssetLeavesTheCache() = runTest {
        val api = LibraryApi().apply { assetItems = listOf(asset("a1", "2026-12-11T10:00:00Z")) }
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()

        jobs.deleteAsset("a1")

        assertEquals(listOf("a1"), api.deleteCalls)
        assertTrue(jobs.state.value.assets.isEmpty())
    }

    @Test
    fun aRefusedDeleteThrowsAndKeepsTheAssetListed() = runTest {
        val api = LibraryApi().apply { assetItems = listOf(asset("a1", "2026-12-11T10:00:00Z")) }
        val jobs = connectedJobs(api)
        api.eventStream.tryEmit(GatewayEvent.Connected)
        advanceUntilIdle()
        api.deleteFailure = GatewayException(code = "conflict", message = "The asset is in use.", httpStatus = 409)

        val thrown = runCatching { jobs.deleteAsset("a1") }.exceptionOrNull()

        assertEquals("The asset is in use.", (thrown as GatewayException).message)
        assertEquals("The asset is in use.", jobs.state.value.error)
        assertEquals(listOf("a1"), jobs.state.value.assets.map { it.id })
    }

    @Test
    fun deletingWhileUnpairedThrowsInsteadOfDoingNothing() = runTest {
        val api = LibraryApi()
        val jobs = JobsRepository(GatewayRepository(FakePairingStore(), { _, _ -> api }, repositoryScope()))
        advanceUntilIdle()

        val thrown = runCatching { jobs.deleteAsset("a1") }.exceptionOrNull()

        assertEquals("not_paired", (thrown as GatewayException).code)
        assertTrue(api.deleteCalls.isEmpty())
    }

    @Test
    fun eventsAreIgnoredWhileUnpaired() = runTest {
        val api = LibraryApi()
        val gateway = GatewayRepository(FakePairingStore(), { _, _ -> api }, repositoryScope())
        val jobs = JobsRepository(gateway)
        jobs.start(repositoryScope())
        advanceUntilIdle()

        api.eventStream.tryEmit(GatewayEvent.AssetChanged(asset("a1", "2026-12-11T10:00:00Z")))
        advanceUntilIdle()

        assertTrue(jobs.state.value.assets.isEmpty())
        assertTrue(jobs.state.value.jobs.isEmpty())
    }

    @Test
    fun a401OnTheEventStreamMarksTheGatewayUnauthorizedWithoutLoopingAndResubscribesAfterRetry() = runTest {
        val api = LibraryApi().apply {
            eventFailure = GatewayException(
                code = GatewayException.STREAM_ENDED,
                message = "The gateway rejected this device's token.",
                httpStatus = 401,
            )
        }
        val (gateway, jobs) = connectedSession(api)

        assertEquals(ConnectionState.UNAUTHORIZED, gateway.state.value.state)
        assertEquals(1, api.eventCalls)

        api.eventFailure = null
        gateway.refresh()
        advanceUntilIdle()

        assertEquals(ConnectionState.ONLINE, gateway.state.value.state)
        assertEquals(2, api.eventCalls)
        api.eventStream.tryEmit(GatewayEvent.AssetChanged(asset("a1", "2026-12-11T10:00:00Z")))
        advanceUntilIdle()
        assertEquals(listOf("a1"), jobs.state.value.assets.map { it.id })
    }

    /** A paired gateway whose API is the given fake, already subscribed and idle. */
    private fun TestScope.connectedJobs(api: LibraryApi): JobsRepository = connectedSession(api).second

    /** A paired gateway plus the idle repository over it, for tests that inspect the link itself. */
    private fun TestScope.connectedSession(api: LibraryApi): Pair<GatewayRepository, JobsRepository> {
        val gateway = GatewayRepository(
            FakePairingStore(initialPairing = pairing(), initialToken = "tok"),
            { _, _ -> api },
            repositoryScope(),
        )
        advanceUntilIdle()
        val jobs = JobsRepository(gateway)
        jobs.start(repositoryScope())
        advanceUntilIdle()
        return gateway to jobs
    }

    private class LibraryApi : FakeGatewayApi() {

        val eventStream = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 64)
        var eventFailure: GatewayException? = null
        var eventCalls = 0

        var jobsCalls = 0
        var assetCalls = 0
        var jobItems: List<Job> = emptyList()
        var assetItems: List<Asset> = emptyList()
        var uploadFailure: GatewayException? = null
        var cancelResult: (String) -> Job = { error("cancel was not expected") }
        val cancelCalls = mutableListOf<String>()

        override suspend fun cancelJob(id: String): Job {
            cancelCalls += id
            return cancelResult(id)
        }

        val deleteCalls = mutableListOf<String>()
        var deleteFailure: GatewayException? = null

        override suspend fun deleteAsset(id: String) {
            deleteCalls += id
            deleteFailure?.let { throw it }
        }

        override fun events(): Flow<GatewayEvent> = flow {
            eventCalls++
            eventFailure?.let { throw it }
            eventStream.collect { emit(it) }
        }

        override suspend fun health(): Health = Health(ok = true, name = "opdgw", version = "1.0.0")

        override suspend fun status(): Status = Status()

        override suspend fun pair(code: String, deviceName: String): PairResponse =
            PairResponse(token = "tok", deviceId = "device-1")

        override suspend fun jobs(
            kind: String?,
            status: String?,
            limit: Int,
            cursor: String?,
        ): Page<Job> {
            jobsCalls++
            return Page(jobItems)
        }

        override suspend fun assets(
            kind: AssetKind?,
            origin: AssetOrigin?,
            synthetic: Boolean?,
            limit: Int,
            cursor: String?,
        ): Page<Asset> {
            assetCalls++
            return Page(assetItems)
        }

        override suspend fun uploadAsset(
            source: UploadSource,
            name: String?,
            onProgress: (Long, Long) -> Unit,
        ): Asset = throw checkNotNull(uploadFailure) { "uploadFailure is not set" }
    }
}
