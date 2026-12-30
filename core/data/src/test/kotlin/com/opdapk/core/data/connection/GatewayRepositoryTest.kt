package com.opdapk.core.data.connection

import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.FakePairingStore
import com.opdapk.core.data.pairing
import com.opdapk.core.data.repositoryScope
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.GatewayInfo
import com.opdapk.core.model.Health
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayRepositoryTest {

    @Test
    fun withoutAPairingTheStateIsUnpaired() = runTest {
        val repository = GatewayRepository(FakePairingStore(), { _, _ -> HealthyApi() }, repositoryScope())
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNull(repository.state.value.pairing)
        assertNull(repository.api)

        advanceUntilIdle()
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNull(repository.api)
    }

    @Test
    fun pairingStoresTheTokenAndGoesOnline() = runTest {
        val store = FakePairingStore()
        val api = HealthyApi()
        val repository = GatewayRepository(store, { _, _ -> api }, repositoryScope())

        val result = repository.pair("https://gateway.test:8790", "12345678", "Pixel 9")

        assertTrue(result.isSuccess)
        assertEquals("secret-token", result.getOrNull()?.token)
        assertEquals("secret-token", store.lastSavedToken)
        val snapshot = repository.state.value
        assertEquals(ConnectionState.ONLINE, snapshot.state)
        assertEquals("device-9", snapshot.pairing?.deviceId)
        assertEquals("Pixel 9", snapshot.pairing?.deviceName)
        assertEquals("opdgw", snapshot.pairing?.gatewayName)
        assertEquals("1.0.0", snapshot.pairing?.gatewayVersion)
        assertNotNull(snapshot.health)
        assertNotNull(snapshot.status)
        assertNull(snapshot.error)
        assertNotNull(snapshot.checkedAt)
        assertNotNull(repository.api)

        // The store watcher also sees the saved pairing; it must not undo the online state.
        advanceUntilIdle()
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertNotNull(repository.api)
    }

    @Test
    fun theCertificatePinOfThePairingQrIsStoredWithTheEndpoint() = runTest {
        val store = FakePairingStore()
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())
        val pin = "0123456789abcdef".repeat(4)

        val result = repository.pair("https://gateway.test:8790", "12345678", "Pixel 9", pin)

        assertTrue(result.isSuccess)
        assertEquals(pin, store.lastSavedPairing?.endpoint?.pinSha256)
        assertEquals(pin, repository.state.value.pairing?.endpoint?.pinSha256)
    }

    @Test
    fun aTransportFailureGoesOfflineWithTheMessage() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = "tok")
        val message = "The gateway could not be reached."
        val api = object : FakeGatewayApi() {
            override suspend fun health(): Health =
                throw GatewayException.transport(GatewayException.UNREACHABLE, message)
        }
        val repository = GatewayRepository(store, { _, _ -> api }, repositoryScope())

        repository.refresh()

        val snapshot = repository.state.value
        assertEquals(ConnectionState.OFFLINE, snapshot.state)
        assertEquals(message, snapshot.error)
        assertEquals(pairing(), snapshot.pairing)
        assertNotNull(snapshot.checkedAt)
    }

    @Test
    fun aStoredPairingIsLoadedBeforeTheGatewayAnswers() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = "tok")
        val answer = CompletableDeferred<Health>()
        val api = object : FakeGatewayApi() {
            override suspend fun health(): Health = answer.await()
        }
        val repository = GatewayRepository(store, { _, _ -> api }, repositoryScope())

        runCurrent()

        val snapshot = repository.state.value
        assertTrue("the start gate must not wait for the network", snapshot.loaded)
        assertEquals(ConnectionState.CONNECTING, snapshot.state)
        assertEquals(pairing(), snapshot.pairing)
        assertNotNull(repository.api)
    }

    @Test
    fun aRejectedTokenGoesUnauthorizedAndKeepsThePairing() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = "tok")
        val api = object : FakeGatewayApi() {
            override suspend fun health(): Health = Health(ok = true, name = "opdgw", version = "1.0.0")

            override suspend fun status(): Status = throw GatewayException.http(401, "Unauthorized")
        }
        val repository = GatewayRepository(store, { _, _ -> api }, repositoryScope())

        repository.refresh()

        val snapshot = repository.state.value
        assertEquals(ConnectionState.UNAUTHORIZED, snapshot.state)
        assertEquals(pairing(), snapshot.pairing)
        assertNotNull(repository.api)
        assertEquals(0, store.clearCount)
    }

    @Test
    fun noteUnauthorizedFlipsAnyPairedState() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = "tok")
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())

        repository.refresh()
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)

        repository.noteUnauthorized()

        assertEquals(ConnectionState.UNAUTHORIZED, repository.state.value.state)
        assertEquals(pairing(), repository.state.value.pairing)
        assertNotNull(repository.api)
    }

    @Test
    fun unpairClearsTheStoreAndTheApi() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = "tok")
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())
        repository.refresh()

        repository.unpair()

        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNull(repository.state.value.pairing)
        assertNull(repository.api)
        assertNull(store.tokenValue)
        assertEquals(1, store.clearCount)
    }

    @Test
    fun aPairingWhoseTokenCannotBeOpenedIsClearedAndUnpaired() = runTest {
        val store = FakePairingStore(initialPairing = pairing(), initialToken = null)
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())

        advanceUntilIdle()

        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNull(repository.state.value.pairing)
        assertNull(repository.api)
        assertNull(store.tokenValue)
        assertTrue(store.clearCount > 0)
    }

    @Test
    fun anInvalidAddressFailsWithoutTouchingThePairing() = runTest {
        val store = FakePairingStore()
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())

        val result = repository.pair("ftp://gateway.test", "12345678", "Pixel 9")

        assertTrue(result.isFailure)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
        assertNotNull(repository.state.value.error)
        assertNull(store.tokenValue)
    }

    @Test
    fun plainHttpOnTheNetworkIsRefusedBeforeAnyClientExists() = runTest {
        val store = FakePairingStore()
        var clients = 0
        val repository = GatewayRepository(store, { _, _ -> clients++; HealthyApi() }, repositoryScope())

        val result = repository.pair("http://192.168.1.20:8790", "12345678", "Pixel 9")

        assertEquals(GatewayException.CLEARTEXT_REFUSED, (result.exceptionOrNull() as GatewayException).code)
        assertEquals("no client may carry the code", 0, clients)
        assertNull(store.lastSavedPairing)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
    }

    @Test
    fun plainHttpStillPairsOverUsbAndTheEmulatorHost() = runTest {
        for (address in listOf("http://127.0.0.1:8790", "http://localhost:8790", "http://10.0.2.2:8790")) {
            val store = FakePairingStore()
            val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())

            val result = repository.pair(address, "12345678", "Pixel 9", "none")

            assertTrue(address, result.isSuccess)
            assertEquals(address, store.lastSavedPairing?.endpoint?.baseUrl)
        }
    }

    @Test
    fun aStoredPlainHttpPairingOnTheNetworkNeverGetsAClient() = runTest {
        val store = FakePairingStore(initialPairing = pairing("http://192.168.1.20:8790"), initialToken = "secret-token")
        val tokensSeen = mutableListOf<String?>()
        var clients = 0
        val repository = GatewayRepository(
            store,
            { _, token ->
                clients++
                object : FakeGatewayApi() {
                    override suspend fun health(): Health = Health(ok = true).also { tokensSeen += token() }

                    override suspend fun status(): Status = Status().also { tokensSeen += token() }
                }
            },
            repositoryScope(),
        )

        advanceUntilIdle()
        repository.refresh()
        advanceUntilIdle()

        assertEquals("no client may carry the token", 0, clients)
        assertTrue(tokensSeen.isEmpty())
        assertNull(repository.api)
        val snapshot = repository.state.value
        assertEquals(ConnectionState.UNAUTHORIZED, snapshot.state)
        assertEquals("http://192.168.1.20:8790", snapshot.pairing?.endpoint?.baseUrl)
        assertTrue(snapshot.error, snapshot.error!!.contains("https://"))
    }

    @Test
    fun pairingAgainOverHttpsReplacesAStoredPlainHttpPairing() = runTest {
        val store = FakePairingStore(initialPairing = pairing("http://192.168.1.20:8790"), initialToken = "old-token")
        val repository = GatewayRepository(store, { _, _ -> HealthyApi() }, repositoryScope())
        advanceUntilIdle()

        val result = repository.pair("https://192.168.1.20:8790", "12345678", "Pixel 9")
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertNotNull(repository.api)
        assertEquals("secret-token", store.tokenValue)
    }

    @Test
    fun aFailedPairClosesItsCandidateAndKeepsTheCurrentClientUntilClose() = runTest {
        val store = FakePairingStore(pairing(), "tok")
        val current = CloseableApi()
        val candidate = CloseableApi(pairFails = true)
        val clients = ArrayDeque(listOf(current, candidate))
        val repository = GatewayRepository(store, { _, _ -> clients.removeFirst() }, repositoryScope())
        advanceUntilIdle()

        val result = repository.pair("https://gateway.test:8790", "bad-code", "Pixel 9")

        assertTrue(result.isFailure)
        assertEquals(1, candidate.closeCount)
        assertEquals(0, current.closeCount)
        assertSame(current, repository.api)

        repository.close()
        assertEquals(1, current.closeCount)
    }

    @Test
    fun aSuccessfulPairClosesTheReplacedClientAndUnpairClosesTheAdoptedOneOnce() = runTest {
        val store = FakePairingStore(pairing("https://old.test:8790"), "old-token")
        val previous = CloseableApi()
        val candidate = CloseableApi()
        val again = CloseableApi()
        val clients = ArrayDeque(listOf(previous, candidate, again))
        val repository = GatewayRepository(store, { _, _ -> clients.removeFirst() }, repositoryScope())
        advanceUntilIdle()

        val result = repository.pair("https://new.test:8790", "12345678", "Pixel 9")
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertSame(candidate, repository.api)
        assertFalse(candidate.closed)
        assertEquals(1, previous.closeCount)

        repository.unpair()
        advanceUntilIdle()

        assertEquals(1, candidate.closeCount)
        assertSame(again, repository.api)
        repository.close()
        assertEquals(1, candidate.closeCount)
    }

    private class CloseableApi(private val pairFails: Boolean = false) : FakeGatewayApi(), java.io.Closeable {
        var closeCount = 0
            private set
        val closed: Boolean get() = closeCount > 0

        override suspend fun health(): Health = Health(ok = true)

        override suspend fun status(): Status = Status()

        override suspend fun pair(code: String, deviceName: String): PairResponse {
            if (pairFails) throw GatewayException.http(401, "Unauthorized")
            return PairResponse(
                token = "secret-token",
                deviceId = "device-9",
                gateway = GatewayInfo(name = "opdgw", version = "1.0.0"),
            )
        }

        override fun close() {
            closeCount++
        }
    }

    private class HealthyApi : FakeGatewayApi() {
        override suspend fun health(): Health = Health(ok = true, name = "opdgw", version = "1.0.0", tls = true)

        override suspend fun status(): Status = Status()

        override suspend fun pair(code: String, deviceName: String): PairResponse = PairResponse(
            token = "secret-token",
            deviceId = "device-9",
            gateway = GatewayInfo(name = "opdgw", version = "1.0.0"),
        )
    }
}
