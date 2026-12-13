package com.opdapk.onboarding

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.opdapk.FakeGatewayApi
import com.opdapk.FakePairingStore
import com.opdapk.GATEWAY_PIN
import com.opdapk.ISSUED_TOKEN
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.PairResponse
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.opdapk.gatewayRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The pairing exchange as the screen drives it, over the production [GatewayRepository] with an
 * in-memory store and a scripted gateway: what is sent, what is stored and what the person sees.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PairingViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher

    private val store = FakePairingStore()
    private val api = FakeGatewayApi()
    private val clients = mutableListOf<GatewayEndpoint>()

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun pairingTest(body: suspend TestScope.(GatewayRepository) -> Unit) =
        runTest(mainDispatcher.scheduler) {
            val repository = gatewayRepository(store, api, clients)
            try {
                body(repository)
            } finally {
                repository.close()
            }
        }

    private fun assertNothingStored(repository: GatewayRepository) {
        assertEquals("nothing may be saved", 0, store.saveCount)
        assertNull(store.token)
        assertNull(repository.state.value.pairing)
        assertNull(repository.api)
    }

    @Test
    fun `a scanned link pairs and pins the certificate from the QR`() = pairingTest { repository ->
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN.uppercase())
        advanceUntilIdle()

        assertTrue(vm.paired)
        assertFalse(vm.pairing)
        assertNull(vm.error)
        assertEquals(listOf("12345678"), api.pairCalls)
        val saved = store.pairing.value
        assertNotNull(saved)
        assertEquals("https://studio.local:8790", saved!!.endpoint.baseUrl)
        assertEquals(GATEWAY_PIN, saved.endpoint.pinSha256)
        assertEquals(ISSUED_TOKEN, store.token)
        assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        assertFalse(
            "the token must stay out of the state the screens read",
            repository.state.value.toString().contains(ISSUED_TOKEN),
        )
    }

    @Test
    fun `typed details are trimmed, assume https and carry no pin`() = pairingTest { repository ->
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("  studio.local:8790/ ", " 12345678 ", null)
        advanceUntilIdle()

        assertTrue(vm.paired)
        assertEquals(listOf("12345678"), api.pairCalls)
        assertEquals(GatewayEndpoint("https://studio.local:8790", null), store.pairing.value?.endpoint)
    }

    @Test
    fun `a USB gateway pairs over plain http with the QR's none fingerprint`() = pairingTest { repository ->
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("http://127.0.0.1:8790", "12345678", "none")
        advanceUntilIdle()

        assertTrue(vm.paired)
        assertEquals(GatewayEndpoint("http://127.0.0.1:8790", null), store.pairing.value?.endpoint)
    }

    @Test
    fun `plain http to a gateway on the network is refused before the code is sent`() = pairingTest { repository ->
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("http://192.168.1.20:8790", "12345678", null)
        advanceUntilIdle()

        assertFalse("an address on the network must not pair over http", vm.paired)
        assertFalse(vm.pairing)
        assertTrue("the code must not be sent", api.pairCalls.isEmpty())
        assertTrue("no client may be built for the address", clients.isEmpty())
        val error = vm.error
        assertNotNull(error)
        assertTrue(error, error!!.contains("USB") && error.contains("https://"))
        assertNothingStored(repository)
    }

    @Test
    fun `a wrong or expired code shows the gateway's answer and allows another try`() = pairingTest { repository ->
        api.onPair = {
            throw GatewayException.fromErrorBody(
                ErrorBody(ErrorCodes.UNAUTHORIZED, "Pairing code is invalid or expired."),
                httpStatus = 401,
            )
        }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "11111111", GATEWAY_PIN)
        advanceUntilIdle()

        assertFalse(vm.paired)
        assertFalse(vm.pairing)
        assertEquals("Pairing code is invalid or expired.", vm.error)
        assertNothingStored(repository)

        api.onPair = { PairResponse(token = ISSUED_TOKEN, deviceId = "device-new") }
        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        advanceUntilIdle()

        assertEquals(listOf("11111111", "12345678"), api.pairCalls)
        assertTrue(vm.paired)
    }

    @Test
    fun `a rate limit names its wait and nothing retries on its own`() = pairingTest { repository ->
        api.onPair = {
            throw GatewayException.fromErrorBody(
                ErrorBody(
                    code = ErrorCodes.RATE_LIMITED,
                    message = "Too many pairing attempts; try again shortly.",
                    retryable = true,
                    detail = JsonObject(mapOf("retryAfterSec" to JsonPrimitive(45))),
                ),
                httpStatus = 429,
            )
        }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        advanceUntilIdle()

        assertEquals("Too many pairing attempts. Try again in 45 seconds.", vm.error)
        assertFalse(vm.pairing)

        advanceTimeBy(10 * 60 * 1000L)
        runCurrent()

        assertEquals("the exchange must not be retried behind the person's back", 1, api.pairCalls.size)
        assertFalse(vm.paired)
        assertNothingStored(repository)
    }

    @Test
    fun `a certificate that does not match the QR is refused and nothing is stored`() = pairingTest { repository ->
        // What the client throws when the pinned trust manager rejects the gateway's leaf.
        api.onPair = {
            throw GatewayException.transport(
                GatewayException.TLS_REJECTED,
                "The gateway's certificate does not match the fingerprint saved when pairing. " +
                    "Pair with the gateway again to accept its current certificate.",
                retryable = false,
            )
        }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        advanceUntilIdle()

        assertFalse(vm.paired)
        val error = vm.error
        assertNotNull(error)
        assertTrue(error, error!!.contains("does not match the QR code"))
        assertFalse("nothing was saved yet, so the message may not say so", error.contains("saved"))
        assertNothingStored(repository)
    }

    @Test
    fun `an untrusted certificate on a typed address asks for the QR`() = pairingTest { repository ->
        api.onPair = {
            throw GatewayException.transport(GatewayException.TLS_REJECTED, "handshake failed", retryable = false)
        }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", null)
        advanceUntilIdle()

        val error = vm.error
        assertNotNull(error)
        assertTrue(error, error!!.contains("Scan the QR code"))
        assertNothingStored(repository)
    }

    @Test
    fun `a double tap on Pair sends one request`() = pairingTest { repository ->
        val reply = CompletableDeferred<PairResponse>()
        api.onPair = { reply.await() }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        runCurrent()

        assertTrue(vm.pairing)
        assertEquals(1, api.pairCalls.size)

        reply.complete(PairResponse(token = ISSUED_TOKEN, deviceId = "device-new"))
        advanceUntilIdle()

        assertEquals(1, api.pairCalls.size)
        assertTrue(vm.paired)
        assertEquals(1, store.saveCount)
    }

    @Test
    fun `a reply that arrives after the details were edited does not pair`() = pairingTest { repository ->
        val reply = CompletableDeferred<PairResponse>()
        api.onPair = { reply.await() }
        val vm = PairingViewModel(repository, "Test phone")

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        runCurrent()
        assertTrue(vm.pairing)

        vm.detailsChanged()
        assertFalse("the button comes back for the new details", vm.pairing)

        reply.complete(PairResponse(token = ISSUED_TOKEN, deviceId = "device-new"))
        advanceUntilIdle()

        assertFalse("a reply for edited details must not pair", vm.paired)
        assertNull(vm.error)
        assertNothingStored(repository)
    }

    @Test
    fun `a reply that arrives after the person left does not pair`() = pairingTest { repository ->
        val reply = CompletableDeferred<PairResponse>()
        api.onPair = { reply.await() }
        val owner = ViewModelStore()
        val vm = ViewModelProvider.create(
            owner,
            viewModelFactory { initializer { PairingViewModel(repository, "Test phone") } },
        )[PairingViewModel::class]

        vm.pair("https://studio.local:8790", "12345678", GATEWAY_PIN)
        runCurrent()
        owner.clear()

        reply.complete(PairResponse(token = ISSUED_TOKEN, deviceId = "device-new"))
        advanceUntilIdle()

        assertFalse(vm.paired)
        assertNothingStored(repository)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
    }
}
