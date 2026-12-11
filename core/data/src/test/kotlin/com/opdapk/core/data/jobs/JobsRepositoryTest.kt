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
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Health
import com.opdapk.core.model.Job
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Page
import com.opdapk.core.model.Status
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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

    /** A paired gateway whose API is the given fake, already subscribed and idle. */
    private fun TestScope.connectedJobs(api: LibraryApi): JobsRepository {
        val gateway = GatewayRepository(
            FakePairingStore(initialPairing = pairing(), initialToken = "tok"),
            { _, _ -> api },
            repositoryScope(),
        )
        advanceUntilIdle()
        val jobs = JobsRepository(gateway)
        jobs.start(repositoryScope())
        advanceUntilIdle()
        return jobs
    }

    private class LibraryApi : FakeGatewayApi() {

        val eventStream = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 64)

        var jobsCalls = 0
        var assetCalls = 0
        var jobItems: List<Job> = emptyList()
        var assetItems: List<Asset> = emptyList()

        override fun events(): Flow<GatewayEvent> = eventStream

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
    }
}
