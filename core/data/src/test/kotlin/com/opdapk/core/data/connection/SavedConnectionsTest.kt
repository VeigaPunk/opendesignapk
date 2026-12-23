package com.opdapk.core.data.connection

import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.FakePairingStore
import com.opdapk.core.data.asset
import com.opdapk.core.data.job
import com.opdapk.core.data.jobs.JobsRepository
import com.opdapk.core.data.pairing
import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.repositoryScope
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Health
import com.opdapk.core.model.Job
import com.opdapk.core.model.Page
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.cloud.CloudWork
import com.opdapk.core.network.cloud.keyFingerprint
import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY_A = "first-key-0123456789-aaaa"
private const val KEY_B = "second-key-0123456789-bbbb"
private const val TOKEN = "device-token"

/** Several saved connections, one in use: what a switch changes, and what it must leave alone. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedConnectionsTest {

    private val work = FakeWork()
    private val clients = mutableListOf<CloudStub>()
    private val gatewayTokens = mutableListOf<() -> String?>()
    private val service = CloudConnection(GatewayEndpoint.parse("https://cloud.test"), work) { key, onKeyRejected ->
        CloudStub(key, onKeyRejected).also { clients += it }
    }
    private val cloudPairing = Pairing(service.endpoint, null, null, "Open Design Cloud", null, ConnectionMode.CLOUD)

    private fun TestScope.repository(store: FakePairingStore) = GatewayRepository(
        pairingStore = store,
        createApi = { _, token -> GatewayStub().also { gatewayTokens += token } },
        scope = repositoryScope(),
        cloud = service,
    )

    /** Two keys, the first in use. */
    private fun twoKeys() = FakePairingStore().apply {
        add(cloudPairing, KEY_A)
        add(cloudPairing, KEY_B)
    }

    @Test
    fun anotherKeyIsAddedBesideTheFirstAndUsed() = runTest {
        val store = FakePairingStore()
        val repository = repository(store)
        repository.connectCloud(KEY_A)
        val added = repository.connectCloud(KEY_B).getOrThrow()
        advanceUntilIdle()

        assertFalse(added.alreadySaved)
        assertEquals(listOf("Open Design key …aaaa", "Open Design key …bbbb"), repository.saved.value.items.map { it.name })
        assertEquals(added.connection.id, repository.state.value.connectionId)
        assertEquals(KEY_B, (repository.api as CloudStub).key())
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
    }

    @Test
    fun theSameKeyTwiceOnlySwitchesToIt() = runTest {
        val repository = repository(twoKeys())
        advanceUntilIdle()

        assertTrue(repository.connectCloud(KEY_B).getOrThrow().alreadySaved)
        advanceUntilIdle()

        assertEquals(2, repository.saved.value.items.size)
        assertEquals("saved-2", repository.state.value.connectionId)
        assertEquals(KEY_B, (repository.api as CloudStub).key())
    }

    @Test
    fun aGatewayAndAKeyLiveSideBySideAndNeverSwapSecrets() = runTest {
        val store = FakePairingStore(pairing(), TOKEN).apply { add(cloudPairing, KEY_A) }
        val repository = repository(store)
        advanceUntilIdle()
        assertEquals(TOKEN, gatewayTokens.single()())

        assertTrue(repository.switchTo("saved-2"))
        advanceUntilIdle()
        assertTrue(repository.state.value.isCloud)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        // The opened token is dropped, not just unused.
        assertNull(gatewayTokens.single()())

        assertTrue(repository.switchTo("saved-1"))
        advanceUntilIdle()
        assertFalse(repository.state.value.isCloud)
        assertEquals(pairing(), repository.state.value.pairing)
        assertEquals(TOKEN, gatewayTokens.last()())
        assertTrue(clients.single().closed)
    }

    @Test
    fun aRunningGenerationKeepsItsOwnKeyAfterASwitch() = runTest {
        val store = twoKeys()
        val repository = repository(store)
        advanceUntilIdle()
        val first = repository.api as CloudStub
        work.unfinished.value = mapOf(keyFingerprint(KEY_A) to 1)

        repository.switchTo("saved-2")
        advanceUntilIdle()

        val second = repository.api as CloudStub
        assertNotSame(first, second)
        assertFalse(first.closed)
        assertEquals(KEY_A, first.key())
        assertEquals(KEY_B, second.key())
        assertEquals("one client per key", 2, clients.size)
        assertEquals(1, first.listeners)
        assertEquals(1, repository.ownWork.first())
        assertEquals(setOf(keyFingerprint(KEY_A), keyFingerprint(KEY_B)) to keyFingerprint(KEY_B), work.accounts)

        // Back again: the same client goes on, so no second one ever works on the job.
        repository.switchTo("saved-1")
        advanceUntilIdle()
        assertSame(first, repository.api)
        assertTrue(second.closed)
        repository.switchTo("saved-2")
        advanceUntilIdle()

        work.unfinished.value = emptyMap()
        advanceUntilIdle()
        assertTrue(first.closed)
        assertEquals(0, repository.ownWork.first())
    }

    @Test
    fun aNewStartFinishesTheWorkOfAKeyThatIsNotInUse() = runTest {
        val store = FakePairingStore(pairing(), TOKEN).apply { add(cloudPairing, KEY_A) }
        work.stored = mapOf(keyFingerprint(KEY_A) to 2)
        val repository = repository(store)
        advanceUntilIdle()

        assertFalse(repository.state.value.isCloud)
        assertEquals(1, clients.single().listeners)
        assertEquals(KEY_A, clients.single().key())
        assertEquals(2, repository.ownWork.first())

        // Refused in the background: the gateway in use is not blamed, and nothing is waited for.
        clients.single().onKeyRejected()
        advanceUntilIdle()
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertEquals(0, repository.ownWork.first())
    }

    @Test
    fun removingAKeyEndsItsClientAlsoWithWorkLeft() = runTest {
        val repository = repository(twoKeys())
        advanceUntilIdle()
        val first = repository.api as CloudStub
        work.unfinished.value = mapOf(keyFingerprint(KEY_A) to 1)

        repository.remove("saved-1")
        advanceUntilIdle()

        assertTrue(first.closed)
        assertNull(first.key())
        assertEquals("saved-2", repository.state.value.connectionId)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertEquals(setOf(keyFingerprint(KEY_B)) to keyFingerprint(KEY_B), work.accounts)

        repository.remove("saved-2")
        advanceUntilIdle()
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNull(repository.api)
    }

    @Test
    fun switchingToASecretThatCannotBeOpenedRemovesOnlyThatOneAndSaysSo() = runTest {
        val store = twoKeys().apply { spoil("saved-2") }
        val repository = repository(store)
        advanceUntilIdle()
        val before = repository.api

        assertFalse(repository.switchTo("saved-2"))
        advanceUntilIdle()

        assertSame(before, repository.api)
        assertEquals(listOf("saved-1"), repository.saved.value.items.map { it.id })
        val notice = repository.notices.first()
        assertTrue(notice, notice.contains("Open Design key …bbbb") && notice.length <= 160)
    }

    @Test
    fun aStartWithASecretThatCannotBeOpenedGoesOnWithTheNextOne() = runTest {
        val store = twoKeys().apply { spoil("saved-1") }
        val repository = repository(store)
        advanceUntilIdle()

        assertEquals("saved-2", repository.state.value.connectionId)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertTrue(repository.notices.first().contains("…aaaa"))
    }

    @Test
    fun aKeyIsNeverTakenAsAName() = runTest {
        val repository = repository(twoKeys())
        advanceUntilIdle()

        listOf(KEY_B, "mine $KEY_A").forEach { name ->
            val failure = repository.rename("saved-1", name).exceptionOrNull() as GatewayException
            assertEquals(ErrorCodes.INVALID_REQUEST, failure.code)
            assertFalse(failure.stackTraceToString().contains(name))
        }
        assertTrue(repository.rename("saved-1", "Work").isSuccess)
        assertEquals("Work", repository.saved.value.items.first().name)
        assertEquals("saved-1", repository.state.value.connectionId)
    }

    @Test
    fun aSlowAnswerFromTheLastConnectionChangesNothing() = runTest {
        val held = CompletableDeferred<Health>()
        val store = FakePairingStore(pairing(), TOKEN).apply { add(cloudPairing, KEY_A) }
        val repository = GatewayRepository(
            store,
            { _, _ -> GatewayStub(health = { held.await() }) },
            repositoryScope(),
            cloud = service,
        )
        advanceUntilIdle()
        assertEquals(ConnectionState.CONNECTING, repository.state.value.state)

        repository.switchTo("saved-2")
        held.completeExceptionally(GatewayException.http(401, "Unauthorized"))
        advanceUntilIdle()

        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertTrue(repository.state.value.isCloud)
    }

    @Test
    fun theListsOfOneGatewayNeverShowUnderAnother() = runTest {
        val late = CompletableDeferred<Page<Job>>()
        val store = FakePairingStore(pairing("https://one.test:8790"), TOKEN).apply {
            add(pairing("https://two.test:8790"), "token-2")
        }
        val one = GatewayStub(jobs = { Page(listOf(job("one", "2026-01-01T00:00:00Z"))) })
        val repository = GatewayRepository(
            store,
            { endpoint, _ -> if (endpoint.host == "one.test") one else GatewayStub() },
            repositoryScope(),
        )
        val jobs = JobsRepository(repository)
        jobs.start(repositoryScope())
        advanceUntilIdle()
        assertEquals(listOf("one"), jobs.state.value.jobs.map { it.id })

        one.jobs = { late.await() }
        val held = launch { jobs.refresh() }
        advanceUntilIdle()
        repository.switchTo("saved-2")
        advanceUntilIdle()
        assertTrue(jobs.state.value.jobs.isEmpty())
        assertTrue("the held request must not keep the new gateway from loading", jobs.state.value.loaded)

        late.complete(Page(listOf(job("one", "2026-01-01T00:00:00Z"))))
        held.join()
        advanceUntilIdle()
        assertTrue(jobs.state.value.jobs.isEmpty())
    }

    @Test
    fun filesOnThePhoneStayListedWhenTheKeyChanges() = runTest {
        val repository = repository(twoKeys())
        val jobs = JobsRepository(repository)
        jobs.start(repositoryScope())
        advanceUntilIdle()
        assertEquals(listOf("shared"), jobs.state.value.assets.map { it.id })

        repository.switchTo("saved-2")
        assertEquals(listOf("shared"), jobs.state.value.assets.map { it.id })
        advanceUntilIdle()
        assertEquals(listOf("shared"), jobs.state.value.assets.map { it.id })
        assertNotNull(repository.api)
    }

    private class FakeWork : CloudWork {
        override val unfinished = MutableStateFlow<Map<String, Int>>(emptyMap())
        var stored: Map<String, Int>? = null
        var accounts: Pair<Set<String>, String?>? = null

        override suspend fun load() {
            stored?.let { unfinished.value = it }
        }

        override fun setAccounts(saved: Set<String>, active: String?) {
            accounts = saved to active
        }
    }

    private class CloudStub(val key: () -> String?, val onKeyRejected: () -> Unit) : FakeGatewayApi(), Closeable {
        var closed = false
            private set
        var listeners = 0
            private set

        override suspend fun health(): Health = Health(ok = true)
        override suspend fun status(): Status = Status()
        override suspend fun jobs(kind: String?, status: String?, limit: Int, cursor: String?): Page<Job> = Page()
        override suspend fun assets(
            kind: AssetKind?,
            origin: AssetOrigin?,
            synthetic: Boolean?,
            limit: Int,
            cursor: String?,
        ): Page<Asset> = Page(listOf(asset("shared", "2026-01-01T00:00:00Z")))

        override fun events(): Flow<GatewayEvent> = flow {
            listeners++
            emit(GatewayEvent.Connected)
            awaitCancellation()
        }

        override fun close() {
            closed = true
        }
    }

    private class GatewayStub(
        private val health: suspend () -> Health = { Health(ok = true) },
        var jobs: suspend () -> Page<Job> = { Page() },
    ) : FakeGatewayApi() {
        override suspend fun health(): Health = health.invoke()
        override suspend fun status(): Status = Status()
        override suspend fun jobs(kind: String?, status: String?, limit: Int, cursor: String?): Page<Job> = jobs.invoke()
        override suspend fun assets(
            kind: AssetKind?,
            origin: AssetOrigin?,
            synthetic: Boolean?,
            limit: Int,
            cursor: String?,
        ): Page<Asset> = Page()

        override fun events(): Flow<GatewayEvent> = flow {
            emit(GatewayEvent.Connected)
            awaitCancellation()
        }
    }
}
