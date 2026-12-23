package com.opdapk.settings

import com.opdapk.FakeGatewayApi
import com.opdapk.FakePairingStore
import com.opdapk.ISSUED_TOKEN
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.Device
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Page
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.opdapk.gatewayRepository
import com.opdapk.storedPairing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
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

/**
 * The paired-device list and the ways a device stops being paired, over the production
 * [GatewayRepository] with an in-memory store and a scripted gateway.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher

    private val api = FakeGatewayApi()
    private val thisPhone = Device(id = "device-this-phone", name = "Test phone", current = true)
    private val tablet = Device(id = "device-tablet", name = "Tablet", current = false)
    private val laptop = Device(id = "device-laptop", name = "Laptop", current = false)

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun settingsTest(
        store: FakePairingStore = FakePairingStore(storedPairing(), ISSUED_TOKEN),
        body: suspend TestScope.(FakePairingStore, GatewayRepository) -> Unit,
    ) = runTest(mainDispatcher.scheduler) {
        val repository = gatewayRepository(store, api)
        try {
            body(store, repository)
        } finally {
            repository.close()
        }
    }

    private fun TestScope.loadedViewModel(repository: GatewayRepository, vararg devices: Device): SettingsViewModel {
        api.onDevices = { Page(devices.toList()) }
        advanceUntilIdle()
        return SettingsViewModel(repository).also {
            it.load()
            advanceUntilIdle()
        }
    }

    private fun assertForgotten(store: FakePairingStore, repository: GatewayRepository) {
        assertNull(store.pairing.value)
        assertNull(store.token)
        assertNull(repository.api)
        assertEquals(ConnectionState.UNPAIRED, repository.state.value.state)
    }

    @Test
    fun `the device list loads from the gateway`() = settingsTest { _, repository ->
        val vm = loadedViewModel(repository, thisPhone, tablet)

        assertEquals(DevicesUiState.Loaded(listOf(thisPhone, tablet)), vm.devices.value)
        assertEquals(1, api.deviceCalls)
    }

    @Test
    fun `a failed load shows the gateway's reason and a refresh recovers`() = settingsTest { _, repository ->
        advanceUntilIdle()
        val unreachable = "The gateway at gateway.test:8790 could not be reached."
        api.onDevices = { throw GatewayException.transport(GatewayException.UNREACHABLE, unreachable) }
        val vm = SettingsViewModel(repository)

        vm.load()
        advanceUntilIdle()
        assertEquals(DevicesUiState.Failed(unreachable), vm.devices.value)

        api.onDevices = { Page(listOf(thisPhone)) }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(DevicesUiState.Loaded(listOf(thisPhone)), vm.devices.value)
    }

    @Test
    fun `a load on a cold start waits for the stored pairing`() = settingsTest { _, repository ->
        api.onDevices = { Page(listOf(thisPhone)) }
        // A screen restored after the process died asks before the stored pairing has been read.
        val vm = SettingsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        assertEquals(DevicesUiState.Loaded(listOf(thisPhone)), vm.devices.value)
        assertEquals(1, api.deviceCalls)
    }

    @Test
    fun `without a pairing the list says to pair and asks nobody`() =
        settingsTest(store = FakePairingStore()) { _, repository ->
            val vm = SettingsViewModel(repository)

            vm.load()
            advanceUntilIdle()

            assertEquals(
                DevicesUiState.Failed("Pair a gateway to see its devices.", needsPairing = true),
                vm.devices.value,
            )
            assertEquals(0, api.deviceCalls)
        }

    @Test
    fun `revoking another device removes only that one and keeps this phone paired`() =
        settingsTest { store, repository ->
            val vm = loadedViewModel(repository, thisPhone, tablet, laptop)

            val outcome = vm.revoke(tablet.id)
            advanceUntilIdle()

            assertEquals(RevokeOutcome.Revoked(thisPhone = false), outcome)
            assertEquals(listOf(tablet.id), api.revokedIds)
            assertEquals(DevicesUiState.Loaded(listOf(thisPhone, laptop)), vm.devices.value)
            assertNotNull(store.pairing.value)
            assertEquals(ISSUED_TOKEN, store.token)
            assertFalse(vm.revoking.value)
        }

    @Test
    fun `a second revoke while one is in flight sends nothing`() = settingsTest { _, repository ->
        val vm = loadedViewModel(repository, thisPhone, tablet, laptop)
        val reply = CompletableDeferred<Unit>()
        api.onRevoke = { reply.await() }

        launch { vm.revoke(tablet.id) }
        launch { vm.revoke(tablet.id) }
        launch { vm.revoke(laptop.id) }
        runCurrent()

        assertEquals(listOf(tablet.id), api.revokedIds)
        assertTrue(vm.revoking.value)

        reply.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(tablet.id), api.revokedIds)
        assertFalse(vm.revoking.value)
        assertEquals(DevicesUiState.Loaded(listOf(thisPhone, laptop)), vm.devices.value)
    }

    @Test
    fun `a refused revoke keeps the list and surfaces the gateway's message`() = settingsTest { store, repository ->
        val vm = loadedViewModel(repository, thisPhone, tablet)
        api.onRevoke = {
            throw GatewayException.fromErrorBody(ErrorBody(ErrorCodes.FORBIDDEN, "This device may not do that."), 403)
        }

        val outcome = vm.revoke(tablet.id)

        assertEquals(RevokeOutcome.Failed("This device may not do that."), outcome)
        assertEquals(DevicesUiState.Loaded(listOf(thisPhone, tablet)), vm.devices.value)
        assertFalse(vm.revoking.value)
        assertNotNull(store.pairing.value)
    }

    @Test
    fun `revoking the device the gateway marks current forgets this phone's pairing`() =
        settingsTest { store, repository ->
            // The gateway's flag wins even when the stored id is stale.
            val marked = Device(id = "device-renamed", name = "Test phone", current = true)
            val vm = loadedViewModel(repository, marked, tablet)

            val outcome = vm.revoke(marked.id)
            advanceUntilIdle()

            assertEquals(RevokeOutcome.Revoked(thisPhone = true), outcome)
            assertForgotten(store, repository)
        }

    @Test
    fun `revoking this phone leaves the other accounts alone`() =
        settingsTest { store, repository ->
            store.add(storedPairing().copy(endpoint = GatewayEndpoint.parse("https://second.test:8790")), "second-token")
            val vm = loadedViewModel(repository, thisPhone)

            assertEquals(RevokeOutcome.Revoked(thisPhone = true), vm.revoke(thisPhone.id))
            advanceUntilIdle()

            assertEquals("second.test", store.pairing.value?.endpoint?.host)
            assertEquals("second-token", store.token)
            assertEquals(ConnectionState.ONLINE, repository.state.value.state)
        }

    @Test
    fun `an older gateway without the flag is matched by the stored device id`() =
        settingsTest { store, repository ->
            val unflagged = Device(id = "device-this-phone", name = "Test phone", current = null)
            val vm = loadedViewModel(repository, unflagged, tablet)

            val outcome = vm.revoke(unflagged.id)
            advanceUntilIdle()

            assertEquals(RevokeOutcome.Revoked(thisPhone = true), outcome)
            assertForgotten(store, repository)
        }

    @Test
    fun `forgetting the gateway clears local credentials even when it cannot be reached`() =
        settingsTest { store, repository ->
            api.onHealth = {
                throw GatewayException.transport(GatewayException.UNREACHABLE, "The gateway could not be reached.")
            }
            advanceUntilIdle()
            assertEquals(ConnectionState.OFFLINE, repository.state.value.state)
            val vm = SettingsViewModel(repository)

            val result = vm.forget()
            advanceUntilIdle()

            assertTrue(result.isSuccess)
            assertForgotten(store, repository)
            assertTrue("forgetting never needs the gateway", api.revokedIds.isEmpty())
        }
}
