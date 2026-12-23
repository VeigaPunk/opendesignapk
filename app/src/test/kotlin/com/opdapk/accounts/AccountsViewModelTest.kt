package com.opdapk.accounts

import com.opdapk.FakeGatewayApi
import com.opdapk.FakePairingStore
import com.opdapk.ISSUED_TOKEN
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.gatewayRepository
import com.opdapk.storedPairing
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val KEY = "saved-key-0123456789-wxyz"

/** The account list and its actions over the production repository. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountsViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher
    private val endpoint = GatewayEndpoint.parse("https://cloud.test")
    private val store = FakePairingStore(storedPairing(), ISSUED_TOKEN).apply {
        add(Pairing(endpoint, null, null, "Open Design Cloud", null, ConnectionMode.CLOUD), KEY)
    }

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun accountsTest(body: suspend TestScope.(AccountsViewModel, GatewayRepository) -> Unit) =
        runTest(mainDispatcher.scheduler) {
            val cloud = CloudConnection(endpoint) { _, _ -> FakeGatewayApi() }
            val repository = gatewayRepository(store, FakeGatewayApi(), cloud = cloud)
            try {
                val model = AccountsViewModel(repository)
                advanceUntilIdle()
                body(model, repository)
            } finally {
                repository.close()
            }
        }

    @Test
    fun `the list names every account, marks the one in use and holds no secret`() = accountsTest { model, _ ->
        val rows = model.accounts.value
        assertEquals(listOf("opdgw", "Open Design key …wxyz"), rows.map { it.name })
        assertEquals(listOf(true, false), rows.map { it.active })
        assertEquals("gateway.test:8790", rows.first().detail)
        assertFalse(rows.toString().contains(KEY) || rows.toString().contains(ISSUED_TOKEN))
    }

    @Test
    fun `switching says what is used now and does nothing for the current one`() = accountsTest { model, repository ->
        assertNull(model.switchTo("saved-1"))
        assertEquals("Open Design key …wxyz", model.switchTo("saved-2"))
        advanceUntilIdle()
        assertTrue(repository.state.value.isCloud)
        assertEquals(listOf(false, true), model.accounts.value.map { it.active })
    }

    @Test
    fun `an account that cannot be opened leaves the list and the current one stays`() = accountsTest { model, repository ->
        store.spoil("saved-2")
        assertNull(model.switchTo("saved-2"))
        advanceUntilIdle()
        assertEquals(listOf("opdgw"), model.accounts.value.map { it.name })
        assertFalse(repository.state.value.isCloud)
    }

    @Test
    fun `a rename shows at once and a key is refused as a name`() = accountsTest { model, _ ->
        assertNull(model.rename("saved-2", "Work"))
        advanceUntilIdle()
        assertEquals("Work", model.accounts.value.last().name)

        assertNotNull(model.rename("saved-2", KEY))
        advanceUntilIdle()
        assertEquals("Work", model.accounts.value.last().name)
    }

    @Test
    fun `removing says where the app goes next`() = accountsTest { model, repository ->
        assertEquals(RemoveOutcome.SwitchedTo("Open Design key …wxyz"), model.remove("saved-1"))
        advanceUntilIdle()
        assertTrue(repository.state.value.isCloud)
        assertEquals(RemoveOutcome.NoneLeft, model.remove("saved-2"))
        assertNull(repository.api)
    }

    @Test
    fun `removing an account that is not in use changes nothing else`() = accountsTest { model, repository ->
        val before = repository.api
        assertEquals(RemoveOutcome.Removed, model.remove("saved-2"))
        advanceUntilIdle()
        assertEquals(before, repository.api)
    }

    @Test
    fun `the confirmation says what stays, what still runs and what comes next`() {
        val key = AccountRow("1", "Work", "", isCloud = true, active = true, running = 1)
        val gateway = AccountRow("2", "Desk", "", isCloud = false, active = false)
        val text = removalText(key, gateway)
        assertTrue(text, text.contains("stay on this phone"))
        assertTrue(text, text.contains("A generation is still running"))
        assertTrue(text, text.contains("“Desk”"))
        assertFalse(removalText(gateway, key).contains("“Work”"))
        assertFalse(removalText(key.copy(running = 0), null).contains("running"))
    }
}
