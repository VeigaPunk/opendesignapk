package com.opdapk

import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.data.pairing.SaveResult
import com.opdapk.core.data.pairing.SavedConnection
import com.opdapk.core.data.pairing.SavedConnections
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.Device
import com.opdapk.core.model.GatewayInfo
import com.opdapk.core.model.Health
import com.opdapk.core.model.Page
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.cloud.keyFingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.lang.reflect.Proxy

/** The token a fake gateway hands out; tests look for it where it must never appear. */
internal const val ISSUED_TOKEN = "issued-device-token-0001"

internal const val GATEWAY_PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

/**
 * A gateway that answers the pairing, connection and device routes; every other route fails loudly.
 * Each answer is a replaceable suspend function, so a test can hold a reply back or fail it.
 */
internal class FakeGatewayApi : GatewayApi by unsupportedGatewayApi() {

    val pairCalls = mutableListOf<String>()
    var onPair: suspend (code: String) -> PairResponse = {
        PairResponse(token = ISSUED_TOKEN, deviceId = "device-new", gateway = GatewayInfo("opdgw", "1.0.0"))
    }

    var deviceCalls = 0
        private set
    var onDevices: suspend () -> Page<Device> = { Page() }

    val revokedIds = mutableListOf<String>()
    var onRevoke: suspend (id: String) -> Unit = {}

    var onHealth: suspend () -> Health = { Health(ok = true, name = "opdgw", version = "1.0.0") }

    override suspend fun pair(code: String, deviceName: String): PairResponse {
        pairCalls += code
        return onPair(code)
    }

    override suspend fun health(): Health = onHealth()

    var onStatus: suspend () -> Status = { Status() }

    override suspend fun status(): Status = onStatus()

    override suspend fun devices(): Page<Device> {
        deviceCalls++
        return onDevices()
    }

    override suspend fun revokeDevice(id: String) {
        revokedIds += id
        onRevoke(id)
    }
}

private fun unsupportedGatewayApi(): GatewayApi = Proxy.newProxyInstance(
    GatewayApi::class.java.classLoader,
    arrayOf(GatewayApi::class.java),
) { _, method, _ -> throw UnsupportedOperationException("${method.name} is not part of this test") } as GatewayApi

/** An in-memory [PairingStore] that records what was saved, as the DataStore one would persist it. */
internal class FakePairingStore(initialPairing: Pairing? = null, initialToken: String? = null) : PairingStore {

    private val rows = MutableStateFlow(SavedConnections())
    private val secrets = HashMap<String, String?>()
    private var nextId = 0

    init {
        if (initialPairing != null) add(initialPairing, initialToken)
    }

    override val connections: StateFlow<SavedConnections> = rows.asStateFlow()

    /** Adds a connection as if it had been saved before; the first one added is in use. */
    fun add(pairing: Pairing, secret: String?, name: String? = null): String {
        val id = "saved-${++nextId}"
        val cloud = pairing.mode == ConnectionMode.CLOUD
        val row = SavedConnection(
            id = id,
            pairing = pairing,
            customName = name,
            keyHint = secret?.takeLast(4)?.takeIf { cloud },
            keyFingerprint = secret?.takeIf { cloud }?.let(::keyFingerprint),
        )
        secrets[id] = secret
        rows.update { it.copy(items = it.items + row, activeId = it.activeId ?: id) }
        return id
    }

    /** The stored secret of [id] can no longer be opened. */
    fun spoil(id: String) {
        secrets[id] = null
    }

    override fun secretOf(id: String): String? = secrets[id]

    override suspend fun activate(id: String) = rows.update { it.copy(activeId = id) }

    override suspend fun rename(id: String, name: String?) = rows.update { saved ->
        saved.copy(items = saved.items.map { if (it.id == id) it.copy(customName = name?.ifEmpty { null }) else it })
    }

    override suspend fun remove(id: String) {
        secrets -= id
        rows.update { saved ->
            val rest = saved.items.filterNot { it.id == id }
            SavedConnections(rest, if (saved.activeId == id) rest.firstOrNull()?.id else saved.activeId)
        }
    }

    private fun put(pairing: Pairing, token: String?, replacing: String?): SaveResult {
        val mark = token?.takeIf { pairing.mode == ConnectionMode.CLOUD }?.let(::keyFingerprint)
        val same = rows.value.items.firstOrNull {
            it.pairing.mode == pairing.mode && it.keyFingerprint == mark && it.pairing.endpoint.displayName == pairing.endpoint.displayName
        }
        val id = same?.id ?: add(pairing, token)
        secrets[id] = token
        rows.update { saved ->
            SavedConnections(
                saved.items.filterNot { it.id == replacing && it.id != id }.map { if (it.id == id) it.copy(pairing = pairing) else it },
                id,
            )
        }
        return SaveResult(rows.value.active!!, alreadySaved = same != null)
    }

    /** The pairing in use. Read from the rows, so a test sees a change at once. */
    val pairing = InUse()

    inner class InUse {
        val value: Pairing? get() = rows.value.active?.pairing
    }

    val token: String? get() = rows.value.activeId?.let(secrets::get)

    var saveCount = 0
        private set

    override suspend fun token(): String? = token

    override suspend fun save(pairing: Pairing, token: String?, replacing: String?): SaveResult {
        saveCount++
        return put(pairing, token, replacing)
    }

    override suspend fun clear() {
        rows.value.activeId?.let { remove(it) }
    }
}

internal fun storedPairing(deviceId: String = "device-this-phone"): Pairing = Pairing(
    endpoint = GatewayEndpoint.parse("https://gateway.test:8790", GATEWAY_PIN),
    deviceId = deviceId,
    deviceName = "Test phone",
    gatewayName = "opdgw",
    gatewayVersion = "1.0.0",
)

/**
 * The production repository over the fakes, on the test scheduler. [clients] receives every endpoint
 * a client is built for, so a test can tell that nothing was ever dialled.
 */
internal fun TestScope.gatewayRepository(
    store: FakePairingStore,
    api: FakeGatewayApi,
    clients: MutableList<GatewayEndpoint> = mutableListOf(),
    cloud: CloudConnection? = null,
): GatewayRepository = GatewayRepository(
    pairingStore = store,
    createApi = { endpoint, _ ->
        clients += endpoint
        api
    },
    scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    cloud = cloud,
)
