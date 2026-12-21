package com.opdapk.core.data.connection

import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.Health
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Everything the UI may know about the gateway link. There is deliberately no token field: the
 * bearer stays inside [PairingStore] and the client's token provider.
 */
data class ConnectionSnapshot(
    val state: ConnectionState,
    val pairing: Pairing?,
    val health: Health?,
    val status: Status?,
    val error: String?,
    val checkedAt: Long?,
    /** True once the stored pairing has been read at least once, so a gate can wait instead of guessing. */
    val loaded: Boolean = false,
)

/**
 * Owns the device's connection to one gateway: pairing, token lifetime and the online/offline
 * state machine.
 *
 * [createApi] is injected so this module never names a concrete client. The production app passes a
 * factory building its pinned client; tests pass a fake. The factory receives the endpoint and a
 * synchronous token provider, called on network threads, that reads an in-memory copy only.
 *
 * State transitions:
 * - no stored pairing → [ConnectionState.UNPAIRED];
 * - [pair] → CONNECTING → ONLINE (or OFFLINE when health/status fails after a successful exchange);
 * - [refresh] → CONNECTING → ONLINE when health reports `ok` and `/v1/status` answers;
 *   OFFLINE with the failure message on a transport or server error; UNAUTHORIZED on a 401, with
 *   the pairing kept so the user can scan a new code;
 * - [noteUnauthorized] flips any paired state to UNAUTHORIZED when another caller sees a 401;
 * - a stored pairing to a plain-http address on the network (accepted by older builds) is
 *   UNAUTHORIZED with no client at all, so its token is never sent; pairing again replaces it.
 */
class GatewayRepository(
    private val pairingStore: PairingStore,
    private val createApi: (GatewayEndpoint, () -> String?) -> GatewayApi,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    private val _state = MutableStateFlow(
        ConnectionSnapshot(
            state = ConnectionState.UNPAIRED,
            pairing = null,
            health = null,
            status = null,
            error = null,
            checkedAt = null,
        ),
    )

    val state: StateFlow<ConnectionSnapshot> = _state.asStateFlow()

    @Volatile
    private var tokenCache: String? = null

    @Volatile
    private var cachedApi: GatewayApi? = null

    @Volatile
    private var cachedEndpoint: GatewayEndpoint? = null

    /** Bumped whenever the pairing identity changes, so an in-flight refresh cannot resurrect it. */
    private val epoch = AtomicLong(0)

    /** Non-null only while a pairing exists; it survives OFFLINE and UNAUTHORIZED. */
    val api: GatewayApi? get() = cachedApi

    private val watcher: Job = scope.launch {
        pairingStore.pairing.collect { pairing ->
            if (pairing == null) onPairingCleared() else onPairingLoaded(pairing)
        }
    }

    /**
     * Exchanges [code] for a device token, stores it and verifies the new link. A failure leaves the
     * previous pairing (if any) untouched and returns the exception to the caller.
     *
     * [pinSha256] is the lowercase hex SHA-256 of the gateway's leaf certificate, as carried by the
     * pairing QR (`none` for a loopback HTTP gateway). It is validated and stored with the endpoint
     * so every later client pins the same certificate.
     *
     * Plain http is only accepted for loopback and the emulator's host: anything else fails with
     * [GatewayException.CLEARTEXT_REFUSED] before a client exists, so the code never leaves the phone.
     */
    suspend fun pair(
        baseUrl: String,
        code: String,
        deviceName: String,
        pinSha256: String? = null,
    ): Result<PairResponse> {
        val endpoint = try {
            GatewayEndpoint.parse(baseUrl, pinSha256)
        } catch (e: IllegalArgumentException) {
            _state.update { it.copy(error = e.message) }
            return Result.failure(e)
        }
        if (endpoint.isCleartextOverNetwork) {
            val refused = GatewayException.transport(
                GatewayException.CLEARTEXT_REFUSED,
                "Plain http:// is only for a gateway reached over USB. Use the https:// address the gateway shows.",
                retryable = false,
            )
            _state.update { it.copy(error = refused.message) }
            return Result.failure(refused)
        }
        val previous = _state.value
        val startedAt = epoch.get()
        // A throwaway client: nothing is remembered unless the gateway accepts the code.
        val candidate = createApi(endpoint) { tokenCache }
        _state.update { it.copy(state = ConnectionState.CONNECTING, error = null) }
        return try {
            val response = candidate.pair(code, deviceName)
            val pairing = Pairing(
                endpoint = endpoint,
                deviceId = response.deviceId,
                deviceName = deviceName.trim().takeUnless { it.isEmpty() },
                gatewayName = response.gateway.name.takeUnless { it.isBlank() },
                gatewayVersion = response.gateway.version.takeUnless { it.isBlank() },
            )
            pairingStore.save(pairing, response.token)
            tokenCache = response.token
            synchronized(this) {
                cachedEndpoint = endpoint
                cachedApi = candidate
            }
            epoch.incrementAndGet()
            _state.value = ConnectionSnapshot(
                state = ConnectionState.CONNECTING,
                pairing = pairing,
                health = null,
                status = null,
                error = null,
                checkedAt = null,
                loaded = true,
            )
            refresh()
            Result.success(response)
        } catch (e: CancellationException) {
            if (epoch.get() == startedAt) _state.value = previous
            throw e
        } catch (e: GatewayException) {
            if (epoch.get() == startedAt) _state.value = previous.copy(error = e.message)
            Result.failure(e)
        } catch (e: Exception) {
            if (epoch.get() == startedAt) _state.value = previous.copy(error = e.message ?: "The pairing could not be completed.")
            Result.failure(e)
        }
    }

    /**
     * Re-checks the link: health first (the only unauthenticated read), then the authenticated
     * status route. Unpaired stores are left UNPAIRED; a pairing whose token can no longer be
     * decrypted is cleared and surfaces as unpaired.
     */
    suspend fun refresh() {
        val pairing = _state.value.pairing ?: pairingStore.pairing.first()
        if (pairing == null) {
            onPairingCleared()
            return
        }
        val token = tokenCache ?: pairingStore.token()
        if (token == null) {
            pairingStore.clear()
            onPairingCleared()
            return
        }
        if (pairing.endpoint.isCleartextOverNetwork) {
            refuseCleartext(pairing)
            return
        }
        tokenCache = token
        val api = ensureApi(pairing)
        val startedAt = epoch.get()
        if (epoch.get() != startedAt) return
        _state.update { snapshot -> snapshot.copy(state = ConnectionState.CONNECTING, error = null) }
        try {
            val health = api.health()
            if (epoch.get() != startedAt) return
            if (!health.ok) {
                _state.value = ConnectionSnapshot(
                    state = ConnectionState.OFFLINE,
                    pairing = pairing,
                    health = health,
                    status = null,
                    error = "The gateway is not ready yet.",
                    checkedAt = now(),
                    loaded = true,
                )
                return
            }
            val status = api.status()
            if (epoch.get() != startedAt) return
            _state.value = ConnectionSnapshot(
                state = ConnectionState.ONLINE,
                pairing = pairing,
                health = health,
                status = status,
                error = null,
                checkedAt = now(),
                loaded = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            if (epoch.get() != startedAt) return
            _state.value = ConnectionSnapshot(
                state = if (e.isUnauthorized) ConnectionState.UNAUTHORIZED else ConnectionState.OFFLINE,
                pairing = pairing,
                health = null,
                status = null,
                error = e.message,
                checkedAt = now(),
                loaded = true,
            )
        } catch (e: Exception) {
            if (epoch.get() != startedAt) return
            _state.value = ConnectionSnapshot(
                state = ConnectionState.OFFLINE,
                pairing = pairing,
                health = null,
                status = null,
                error = e.message ?: "The gateway could not be reached.",
                checkedAt = now(),
                loaded = true,
            )
        }
    }

    /**
     * Records that the gateway could not be reached by a real call, without dropping the pairing.
     * A later successful [refresh] moves the state back to ONLINE.
     */
    fun noteUnreachable(message: String?) {
        _state.update { snapshot ->
            if (snapshot.state == ConnectionState.UNPAIRED || snapshot.pairing == null) {
                snapshot
            } else {
                snapshot.copy(
                    state = ConnectionState.OFFLINE,
                    error = message ?: "The gateway could not be reached.",
                    checkedAt = now(),
                    loaded = true,
                )
            }
        }
    }

    /** Called by any request that receives a 401: the token is stale, the pairing is not. */
    fun noteUnauthorized() {
        _state.update { snapshot ->
            if (snapshot.state == ConnectionState.UNPAIRED) {
                snapshot
            } else {
                snapshot.copy(
                    state = ConnectionState.UNAUTHORIZED,
                    error = "The gateway rejected this device. Pair it again to continue.",
                    checkedAt = now(),
                )
            }
        }
    }

    /** Forgets the gateway; the next [refresh] reports UNPAIRED. */
    suspend fun unpair() {
        pairingStore.clear()
        onPairingCleared()
    }

    /** Stops the pairing watcher. The injected scope itself is owned by the caller. */
    fun close() {
        watcher.cancel()
    }

    private suspend fun onPairingLoaded(pairing: Pairing) {
        val token = pairingStore.token()
        if (token == null) {
            // The pairing is unusable without its token: forget it instead of pretending to be paired.
            pairingStore.clear()
            onPairingCleared()
            return
        }
        if (pairing.endpoint.isCleartextOverNetwork) {
            epoch.incrementAndGet()
            refuseCleartext(pairing)
            return
        }
        tokenCache = token
        ensureApi(pairing)
        val current = _state.value.pairing
        val sameDevice = current != null && current.endpoint == pairing.endpoint && current.deviceId == pairing.deviceId
        if (!sameDevice) epoch.incrementAndGet()
        _state.update { snapshot ->
            if (sameDevice) {
                snapshot.copy(pairing = pairing, loaded = true)
            } else {
                snapshot.copy(
                    pairing = pairing,
                    // The store has answered. A gate waiting on this must not also wait for the
                    // network check below, which an unreachable gateway holds until its timeout.
                    loaded = true,
                    state = if (snapshot.state == ConnectionState.UNPAIRED) ConnectionState.CONNECTING else snapshot.state,
                )
            }
        }
        // A pairing that appears (at startup, or after re-pairing) is the only thing that triggers
        // the first check: doing it here keeps the epoch bump and the check in one order.
        if (!sameDevice) scope.launch { refresh() }
    }

    private fun onPairingCleared() {
        epoch.incrementAndGet()
        tokenCache = null
        synchronized(this) {
            cachedApi = null
            cachedEndpoint = null
        }
        _state.update { snapshot ->
            if (snapshot.pairing == null && snapshot.state == ConnectionState.UNPAIRED && snapshot.loaded) {
                snapshot
            } else {
                ConnectionSnapshot(
                    state = ConnectionState.UNPAIRED,
                    pairing = null,
                    health = null,
                    status = null,
                    error = null,
                    checkedAt = System.currentTimeMillis(),
                    loaded = true,
                )
            }
        }
    }

    /**
     * A pairing whose bearer would travel unencrypted is kept, so the shell can say why, but it gets
     * no client: the only way forward is pairing again over https.
     */
    private fun refuseCleartext(pairing: Pairing) {
        tokenCache = null
        synchronized(this) {
            cachedApi = null
            cachedEndpoint = null
        }
        _state.value = ConnectionSnapshot(
            state = ConnectionState.UNAUTHORIZED,
            pairing = pairing,
            health = null,
            status = null,
            error = "This gateway was paired over plain http://, which would send this device's key " +
                "unencrypted. Pair again with the https:// address the gateway shows.",
            checkedAt = now(),
            loaded = true,
        )
    }

    private fun ensureApi(pairing: Pairing): GatewayApi {
        synchronized(this) {
            val current = cachedApi
            if (current != null && cachedEndpoint == pairing.endpoint) return current
            val created = createApi(pairing.endpoint) { tokenCache }
            cachedEndpoint = pairing.endpoint
            cachedApi = created
            return created
        }
    }
}
