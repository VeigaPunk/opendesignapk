package com.opdapk.onboarding

import com.opdapk.FakeGatewayApi
import com.opdapk.FakePairingStore
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.opdapk.gatewayRepository
import com.opdapk.settings.DevicesUiState
import com.opdapk.settings.SettingsViewModel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val KEY = "pasted-key-0123456789"

/** The key screen's state over the production repository, with a scripted service. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudKeyViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher
    private val store = FakePairingStore()
    private val service = FakeGatewayApi()

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun keyTest(body: suspend TestScope.(CloudKeyViewModel, SettingsViewModel) -> Unit) =
        runTest(mainDispatcher.scheduler) {
            val cloud = CloudConnection(GatewayEndpoint.parse("https://cloud.test")) { _, _ -> service }
            val repository = gatewayRepository(store, FakeGatewayApi(), cloud = cloud)
            try {
                body(CloudKeyViewModel(repository), SettingsViewModel(repository))
            } finally {
                repository.close()
            }
        }

    @Test
    fun `an accepted key is stored and leaves the screen's memory`() = keyTest { model, settings ->
        assertFalse(model.canSubmit)
        model.setKeyText(" $KEY\n")
        model.connect()
        assertTrue(model.checking)
        advanceUntilIdle()

        assertTrue(model.connected)
        assertEquals("", model.key)
        assertEquals(KEY, store.token)
        assertEquals(ConnectionMode.CLOUD, store.pairing.value?.mode)

        // Paired devices are a gateway's list, so nobody is asked for one.
        settings.load()
        advanceUntilIdle()
        assertTrue((settings.devices.value as DevicesUiState.Failed).needsPairing)
        assertEquals(0, service.deviceCalls)
    }

    @Test
    fun `a refused key says so and stores nothing`() = keyTest { model, _ ->
        service.onStatus = { throw GatewayException(ErrorCodes.UNAUTHORIZED, "That key was not accepted.", httpStatus = 401) }
        model.setKeyText(KEY)
        model.connect()
        advanceUntilIdle()

        assertEquals("That key was not accepted.", model.error)
        assertFalse(model.canRetry)
        assertFalse(model.connected)
        assertNull(store.token)
    }

    @Test
    fun `without a network the same key can be tried again`() = keyTest { model, _ ->
        service.onStatus = { throw GatewayException.transport(GatewayException.UNREACHABLE, "Open Design Cloud could not be reached.") }
        model.setKeyText(KEY)
        model.connect()
        advanceUntilIdle()
        assertTrue(model.canRetry)
        assertEquals(KEY, model.key)

        service.onStatus = { com.opdapk.core.model.Status() }
        model.connect()
        advanceUntilIdle()
        assertTrue(model.connected)
    }

    @Test
    fun `a second key is added and the first pasted again is only used`() = keyTest { model, _ ->
        suspend fun add(key: String): String? {
            model.paste(key)
            model.connect()
            advanceUntilIdle()
            assertTrue(model.connected)
            return model.consumeConnected()
        }
        assertNull(add(KEY))
        assertEquals("Now using “Open Design key …zzzz”.", add("another-key-0123-zzzz"))
        assertEquals("That key was already saved. Now using “Open Design key …6789”.", add(KEY))
        assertEquals(2, store.connections.value.items.size)
        assertEquals(KEY, store.token)
    }

    @Test
    fun `an empty clipboard is said and changes nothing`() = keyTest { model, _ ->
        model.setKeyText(KEY)
        model.paste(" ")
        assertTrue(model.error!!.contains("nothing to paste"))
        assertEquals(KEY, model.key)
        assertFalse(model.checking)
    }

    @Test
    fun `editing the key drops the check of the old one`() = keyTest { model, _ ->
        val held = CompletableDeferred<com.opdapk.core.model.Status>()
        service.onStatus = { held.await() }
        model.setKeyText(KEY)
        model.connect()
        advanceUntilIdle()

        model.setKeyText("another-key-0123456")
        held.complete(com.opdapk.core.model.Status())
        advanceUntilIdle()

        assertFalse(model.connected)
        assertNull(store.token)
        assertTrue(model.canSubmit)
    }
}
