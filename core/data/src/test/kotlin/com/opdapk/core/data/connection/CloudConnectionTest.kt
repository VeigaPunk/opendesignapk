package com.opdapk.core.data.connection

import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.FakePairingStore
import com.opdapk.core.data.pairing
import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.repositoryScope
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Health
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import java.io.Closeable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY = "test-key-0123456789"
private const val TOKEN = "device-token"

@OptIn(ExperimentalCoroutinesApi::class)
class CloudConnectionTest {

    @Test
    fun anAcceptedKeyIsStoredAndTheConnectionIsOnline() = runTest {
        val store = FakePairingStore()
        val cloud = PretendCloud()
        val repository = repository(store, cloud)
        advanceUntilIdle()

        assertTrue(repository.connectCloud("  $KEY\n").isSuccess)
        advanceUntilIdle()

        val snapshot = repository.state.value
        assertEquals(ConnectionState.ONLINE, snapshot.state)
        assertTrue(snapshot.isCloud)
        assertEquals(ConnectionMode.CLOUD, store.lastSavedPairing?.mode)
        assertEquals(KEY, store.tokenValue)
        assertSame(cloud.clients.last(), repository.api)
        assertEquals(KEY, cloud.clients.last().key())
        // The client that only tried the key is done with.
        assertTrue(cloud.clients.first().closed)
        assertFalse(cloud.clients.last().closed)
        assertFalse(snapshot.toString().contains(KEY))
    }

    @Test
    fun aRefusedKeyIsNotStoredAndTheGatewayStaysPaired() = runTest {
        val store = FakePairingStore(pairing(), TOKEN)
        val cloud = PretendCloud(answer = { throw GatewayException(ErrorCodes.UNAUTHORIZED, "That key was not accepted.", httpStatus = 401) })
        val repository = repository(store, cloud)
        advanceUntilIdle()
        val before = repository.api

        val failure = repository.connectCloud(KEY).exceptionOrNull() as GatewayException

        assertTrue(failure.isUnauthorized)
        assertEquals("That key was not accepted.", failure.message)
        assertEquals(TOKEN, store.tokenValue)
        assertSame(before, repository.api)
        assertFalse(repository.state.value.isCloud)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
    }

    @Test
    fun anUnreachableServiceStoresNothingAndCanBeTriedAgain() = runTest {
        val store = FakePairingStore()
        val offline = GatewayException.transport(GatewayException.UNREACHABLE, "Open Design Cloud could not be reached.")
        val repository = repository(store, PretendCloud(answer = { throw offline }))
        advanceUntilIdle()

        val failure = repository.connectCloud(KEY).exceptionOrNull() as GatewayException

        assertTrue(failure.isTransport)
        assertTrue(failure.retryable)
        assertNull(store.tokenValue)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
    }

    @Test
    fun aFailureNeverRepeatsTheKey() = runTest {
        val cloud = PretendCloud(answer = { error("header Bearer $KEY is not valid") })
        val failure = repository(FakePairingStore(), cloud).connectCloud(KEY).exceptionOrNull()

        assertNotNull(failure)
        assertFalse(failure!!.stackTraceToString().contains(KEY))
    }

    @Test
    fun textThatCannotBeAKeyIsNeverSent() = runTest {
        val cloud = PretendCloud()
        val repository = repository(FakePairingStore(), cloud)

        listOf("", "short", "two words 123", "clé-0123456789", "x".repeat(600)).forEach { text ->
            val failure = repository.connectCloud(text).exceptionOrNull() as GatewayException
            assertEquals(ErrorCodes.INVALID_REQUEST, failure.code)
        }
        assertTrue(cloud.clients.isEmpty())
    }

    @Test
    fun switchingModesNeverHandsOneServiceTheOthersSecret() = runTest {
        val store = FakePairingStore(pairing(), TOKEN)
        val cloud = PretendCloud()
        var gatewayToken: () -> String? = { null }
        val repository = GatewayRepository(
            pairingStore = store,
            createApi = { _, token -> GatewayStub().also { gatewayToken = token } },
            scope = repositoryScope(),
            cloud = cloud.connection,
        )
        advanceUntilIdle()
        assertEquals(TOKEN, gatewayToken())

        repository.connectCloud(KEY)
        advanceUntilIdle()

        assertNull(gatewayToken())
        assertEquals(KEY, cloud.clients.last().key())
    }

    @Test
    fun removingTheKeyForgetsItAndStopsTheClient() = runTest {
        val store = FakePairingStore()
        val cloud = PretendCloud()
        val repository = repository(store, cloud)
        repository.connectCloud(KEY)
        advanceUntilIdle()
        val client = cloud.clients.last()

        repository.unpair()
        advanceUntilIdle()

        assertNull(store.tokenValue)
        assertNull(client.key())
        assertTrue(client.closed)
        assertNull(repository.api)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
    }

    @Test
    fun aStoredKeyConnectsOnTheNextStart() = runTest {
        val cloud = PretendCloud()
        val stored = Pairing(
            endpoint = cloud.connection.endpoint,
            deviceId = null,
            deviceName = null,
            gatewayName = "Open Design Cloud",
            gatewayVersion = null,
            mode = ConnectionMode.CLOUD,
        )
        val repository = repository(FakePairingStore(stored, KEY), cloud)
        advanceUntilIdle()

        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertTrue(repository.state.value.isCloud)
        assertEquals(1, cloud.clients.size)
        assertEquals(KEY, cloud.clients.single().key())
    }

    @Test
    fun aKeyRefusedLaterIsSaidInTheWordsOfThisMode() = runTest {
        val cloud = PretendCloud()
        val repository = repository(FakePairingStore(), cloud)
        repository.connectCloud(KEY)
        advanceUntilIdle()

        cloud.clients.last().onKeyRejected()

        assertEquals(ConnectionState.UNAUTHORIZED, repository.state.value.state)
        assertTrue(repository.state.value.error.orEmpty().contains("Paste a new one"))
        // The pairing stays, so what is on the phone can still be opened.
        assertNotNull(repository.api)
    }

    private fun TestScope.repository(store: FakePairingStore, cloud: PretendCloud) = GatewayRepository(
        pairingStore = store,
        createApi = { _, _ -> GatewayStub() },
        scope = repositoryScope(),
        cloud = cloud.connection,
    )
}

private class PretendCloud(private val answer: () -> Status = { Status() }) {
    val clients = mutableListOf<CloudStub>()
    val connection = CloudConnection(GatewayEndpoint.parse("https://cloud.test")) { key, onKeyRejected ->
        CloudStub(key, onKeyRejected, answer).also { clients += it }
    }
}

private class CloudStub(
    val key: () -> String?,
    val onKeyRejected: () -> Unit,
    private val answer: () -> Status,
) : FakeGatewayApi(), Closeable {
    var closed = false
        private set

    override suspend fun health(): Health = Health(ok = true)
    override suspend fun status(): Status = answer()
    override fun close() {
        closed = true
    }
}

private class GatewayStub : FakeGatewayApi() {
    override suspend fun health(): Health = Health(ok = true)
    override suspend fun status(): Status = Status()
}
