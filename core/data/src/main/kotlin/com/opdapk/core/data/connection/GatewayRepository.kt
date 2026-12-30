package com.opdapk.core.data.connection

import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.data.pairing.SaveResult
import com.opdapk.core.data.pairing.SavedConnection
import com.opdapk.core.data.pairing.SavedConnections
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Health
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_NAME
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.cloud.CloudWork
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    /** Which saved connection [pairing] belongs to. */
    val connectionId: String? = null,
) {
    /** True while the phone talks to Open Design Cloud itself, so what needs a gateway is not there. */
    val isCloud: Boolean get() = pairing?.mode == ConnectionMode.CLOUD
}

/** How to talk to Open Design Cloud without a gateway. Like the gateway client, `:app` provides it. */
class CloudConnection(
    /** The fixed address the connection is remembered under. */
    val endpoint: GatewayEndpoint,
    /** The generations this phone has not finished yet, by the key they belong to. */
    val work: CloudWork = CloudWork.None,
    /** Builds the client from a key provider and what to call when the service refuses the key. */
    val createApi: (key: () -> String?, onKeyRejected: () -> Unit) -> GatewayApi,
)

/**
 * Owns the device's connections: the saved ones, which of them is in use, and the online/offline
 * state machine of that one.
 *
 * [createApi] is injected so this module never names a concrete client. The production app passes a
 * factory building its pinned client; tests pass a fake. The factory receives the endpoint and a
 * synchronous token provider, called on network threads.
 *
 * State transitions:
 * - no stored pairing → [ConnectionState.UNPAIRED];
 * - [pair] → CONNECTING → ONLINE (or OFFLINE when health/status fails after a successful exchange);
 * - [refresh] → CONNECTING → ONLINE when health reports `ok` and `/v1/status` answers;
 *   OFFLINE with the failure message on a transport or server error; UNAUTHORIZED on a 401, with
 *   the pairing kept so the user can scan a new code;
 * - [noteUnauthorized] flips any paired state to UNAUTHORIZED when another caller sees a 401;
 * - [connectCloud] is the same path for Open Design Cloud, with the person's own key as the token;
 * - [switchTo], [remove] and a secret that cannot be opened bring another saved connection in, which
 *   starts at CONNECTING, or UNPAIRED when none is left;
 * - a stored pairing to a plain-http address on the network (accepted by older builds) is
 *   UNAUTHORIZED with no client at all, so its token is never sent; pairing again replaces it.
 *
 * Every client is bound to one connection id, and a secret is only ever handed to the client of its
 * own connection. The opened secret of the connection in use is the only one kept in memory. A key
 * that is not in use but still has generations running keeps its client until they end; that client
 * opens the sealed key for each request and nothing holds on to it.
 */
class GatewayRepository(
    private val pairingStore: PairingStore,
    private val createApi: (GatewayEndpoint, () -> String?) -> GatewayApi,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val cloud: CloudConnection? = null,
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

    private val _saved = MutableStateFlow(SavedConnections())

    /** Every saved connection and which one is in use. */
    val saved: StateFlow<SavedConnections> = _saved.asStateFlow()

    private val noticeQueue = Channel<String>(Channel.BUFFERED)

    /** What the person has to be told although nothing they did just now caused it. Each is delivered once. */
    val notices: Flow<String> = noticeQueue.receiveAsFlow()

    /** The connection in use and its opened secret. Not a data class: it must never print itself. */
    private class Active(val id: String, val secret: String?)

    @Volatile
    private var active: Active? = null

    @Volatile
    private var cachedApi: GatewayApi? = null

    /** One client per Open Design key: the one in use, and those whose generations are still running. */
    private val cloudClients = HashMap<String, CloudClient>()

    private class CloudClient(val api: GatewayApi) {
        /** Set while the client works in the background; listening is what makes it work. */
        var listener: Job? = null
    }

    /** Keys the service refused while they were not in use. Their generations wait. */
    private val refused = MutableStateFlow<Set<String>>(emptySet())

    /** Bumped whenever the connection in use changes, so an in-flight refresh cannot resurrect it. */
    private val epoch = AtomicLong(0)

    /** Held while the store and the connection in use change together. */
    private val transitions = Mutex()

    /** Non-null only while a pairing exists; it survives OFFLINE and UNAUTHORIZED. */
    val api: GatewayApi? get() = cachedApi

    private val work: CloudWork = cloud?.work ?: CloudWork.None

    /** Unfinished generations of this phone by key fingerprint. */
    val running: StateFlow<Map<String, Int>> get() = work.unfinished

    /**
     * How many generations this phone is watching itself, under any saved key. A gateway finishes its
     * work whether or not the phone is there, and nothing moves under a key that is refused.
     */
    val ownWork: Flow<Int> = combine(_saved, work.unfinished, _state, refused) { saved, unfinished, current, refused ->
        unfinished.entries.sumOf { (account, count) ->
            val owner = saved.items.firstOrNull { it.keyFingerprint == account } ?: saved.active?.takeIf { it.isCloud }
            val stuck = owner == null || owner.id in refused ||
                (owner.id == current.connectionId && current.state == ConnectionState.UNAUTHORIZED)
            if (stuck) 0 else count
        }
    }.distinctUntilChanged()

    private val watcher: Job = scope.launch {
        launch { work.load() }
        combine(pairingStore.connections, work.unfinished) { _, _ -> }.collect {
            transitions.withLock { follow() }
        }
    }

    /**
     * Exchanges [code] for a device token, stores it and verifies the new link. The gateway is saved
     * beside the other connections and becomes the one in use; one at the same address is updated. A
     * failure leaves everything as it was and returns the exception to the caller.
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
        val owner = AtomicReference<String?>()
        val candidate = createApi(endpoint) { owner.get()?.let(::tokenFor) }
        var adopted = false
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
            transitions.withLock {
                val connection = pairingStore.save(pairing, response.token).connection
                owner.set(connection.id)
                use(connection, response.token, candidate)
                adopted = true
                settle()
            }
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
        } finally {
            if (!adopted) (candidate as? java.io.Closeable)?.close()
        }
    }

    /**
     * Connects to Open Design Cloud with the person's own workspace [key]. The key is tried with a
     * free call first and stored only when the service accepts it; until then the current connection
     * stays as it is. A key that is already saved is not saved twice, only used. [replacing] names a
     * saved key the new one takes the place of. The key never appears in the returned failure.
     */
    suspend fun connectCloud(key: String, replacing: String? = null): Result<SaveResult> {
        val service = cloud ?: return Result.failure(GatewayException.needsGateway())
        val secret = key.trim()
        if (!isPlausibleKey(secret)) {
            return Result.failure(GatewayException(ErrorCodes.INVALID_REQUEST, KEY_SHAPE, httpStatus = 400))
        }
        val candidate = service.createApi({ secret }, {})
        return try {
            val status = candidate.status()
            val pairing = Pairing(
                endpoint = service.endpoint,
                deviceId = null,
                deviceName = null,
                gatewayName = OPEN_DESIGN_CLOUD_NAME,
                gatewayVersion = null,
                mode = ConnectionMode.CLOUD,
            )
            transitions.withLock {
                val result = pairingStore.save(pairing, secret, replacing)
                shareWork()
                use(result.connection, secret, cloudClient(result.connection.id).api)
                _state.value = snapshot(ConnectionState.ONLINE, status = status, checkedAt = now())
                settle()
                // Its own client was not the one that tried the key, and may hold work that waited for it.
                if (result.alreadySaved) scope.launch { refresh() }
                Result.success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            Result.failure(e)
        } catch (e: Exception) {
            // Whatever failed here had the key in hand, so its own words are not passed on.
            Result.failure(GatewayException(ErrorCodes.INTERNAL, "The key could not be saved on this phone.", httpStatus = 500))
        } finally {
            (candidate as? java.io.Closeable)?.close()
        }
    }

    /** Printable ASCII without spaces: anything else is a paste gone wrong, and no header could carry it. */
    private fun isPlausibleKey(key: String): Boolean =
        key.length in MIN_KEY_CHARS..MAX_KEY_CHARS && key.all { it.code in 0x21..0x7E }

    /**
     * Uses saved connection [id] from now on and checks it in the background. Generations that run
     * under the key in use until now go on under that key. When the secret of [id] can no longer be
     * opened, only [id] is removed, a notice says so, and the connection in use stays.
     */
    suspend fun switchTo(id: String): Boolean = transitions.withLock {
        val target = pairingStore.connections.first().items.firstOrNull { it.id == id } ?: return@withLock false
        if (id == active?.id) return@withLock true
        if (pairingStore.secretOf(id) == null) {
            pairingStore.remove(id)
            follow()
            tellLost(target)
            return@withLock false
        }
        pairingStore.activate(id)
        follow()
        active?.id == id
    }

    /** Names saved connection [id]; blank gives it its default name back. */
    suspend fun rename(id: String, name: String): Result<Unit> = transitions.withLock {
        val chosen = name.trim()
        // A key pasted into the wrong field would be stored and shown in plain text.
        val isSecret = chosen.length >= MIN_KEY_CHARS && _saved.value.items.any { connection ->
            pairingStore.secretOf(connection.id)?.let { it in chosen || chosen in it } == true
        }
        if (isSecret) {
            return@withLock Result.failure(
                GatewayException(ErrorCodes.INVALID_REQUEST, "That is the key itself. Choose another name.", httpStatus = 400),
            )
        }
        pairingStore.rename(id, chosen.take(MAX_NAME_CHARS))
        follow()
        Result.success(Unit)
    }

    /**
     * Forgets saved connection [id] and its secret. When it was in use, another saved one takes over,
     * or the state is UNPAIRED. Files and jobs on the phone stay.
     */
    suspend fun remove(id: String) = transitions.withLock {
        pairingStore.remove(id)
        follow()
        // Jobs of a removed key are the current key's to settle now; a check picks them up.
        if (_state.value.isCloud) scope.launch { refresh() }
        Unit
    }

    /** [remove] for the connection in use. */
    suspend fun unpair() = transitions.withLock {
        pairingStore.clear()
        follow()
    }

    /**
     * Re-checks the link: health first (the only unauthenticated read), then the authenticated
     * status route. Unpaired stores are left UNPAIRED; a connection whose secret can no longer be
     * opened is removed, and what takes its place is checked instead.
     */
    suspend fun refresh() {
        val startedAt = transitions.withLock {
            if (active == null) follow(check = false)
            epoch.get()
        }
        val api = cachedApi ?: return
        fun report(next: ConnectionSnapshot) = _state.update { if (epoch.get() == startedAt) next else it }
        _state.update { if (epoch.get() == startedAt) it.copy(state = ConnectionState.CONNECTING, error = null) else it }
        try {
            val health = api.health()
            if (!health.ok) {
                report(snapshot(ConnectionState.OFFLINE, health = health, error = "The gateway is not ready yet.", checkedAt = now()))
                return
            }
            val status = api.status()
            report(snapshot(ConnectionState.ONLINE, health = health, status = status, checkedAt = now()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            val state = if (e.isUnauthorized) ConnectionState.UNAUTHORIZED else ConnectionState.OFFLINE
            report(snapshot(state, error = e.message, checkedAt = now()))
        } catch (e: Exception) {
            report(snapshot(ConnectionState.OFFLINE, error = e.message ?: "The gateway could not be reached.", checkedAt = now()))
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
                    error = if (snapshot.isCloud) {
                        "Open Design did not accept the key on this phone. Paste a new one to continue."
                    } else {
                        "The gateway rejected this device. Pair it again to continue."
                    },
                    checkedAt = now(),
                )
            }
        }
    }

    /** Stops the watcher and the clients. The injected scope itself is owned by the caller. */
    fun close() {
        watcher.cancel()
        val current = cachedApi
        cachedApi = null
        closeRetiredApi(current)
        synchronized(cloudClients) { cloudClients.keys.toList() }.forEach(::dropCloudClient)
    }

    // --- the connection in use. Everything below runs with [transitions] held. ----------------------

    /**
     * Makes this object match the store: loads the connection in use when it is another one than
     * before, or none, and tidies the clients. A connection whose secret cannot be opened is removed
     * and the next one tried. [check] asks the new connection whether it answers.
     */
    private suspend fun follow(check: Boolean = true) {
        while (true) {
            val current = pairingStore.connections.first().active
            if (current == null) {
                if (active != null || cachedApi != null || !_state.value.loaded) forget()
                break
            }
            if (current.id == active?.id) {
                _state.update { it.copy(pairing = current.pairing, loaded = true) }
                break
            }
            // Dropped before the next one is opened, so there is never more than one in memory.
            active = null
            val secret = pairingStore.token()
            if (secret == null) {
                pairingStore.clear()
                tellLost(current)
                continue
            }
            shareWork()
            use(current, secret, clientFor(current))
            if (current.pairing.endpoint.isCleartextOverNetwork) {
                refuseCleartext()
            } else if (check) {
                // Started from here, so the epoch bump and the check are in one order.
                scope.launch { refresh() }
            }
            break
        }
        settle()
    }

    /** A pairing whose bearer would travel unencrypted gets no client. */
    private fun clientFor(connection: SavedConnection): GatewayApi? = when {
        connection.pairing.endpoint.isCleartextOverNetwork -> null
        connection.isCloud -> cloudClient(connection.id).api
        else -> createApi(connection.pairing.endpoint) { tokenFor(connection.id) }
    }

    /** Puts [connection] in use. The state starts over: what was known belonged to another one. */
    private fun use(connection: SavedConnection, secret: String, api: GatewayApi?) {
        val previous = cachedApi
        epoch.incrementAndGet()
        active = Active(connection.id, secret.takeIf { api != null })
        refused.update { it - connection.id }
        cachedApi = api
        _state.value = ConnectionSnapshot(
            state = ConnectionState.CONNECTING,
            pairing = connection.pairing,
            health = null,
            status = null,
            error = null,
            checkedAt = null,
            // The store has answered. A gate waiting on this must not also wait for the network
            // check, which an unreachable gateway holds until its timeout.
            loaded = true,
            connectionId = connection.id,
        )
        if (previous !== api) closeRetiredApi(previous)
    }

    private fun forget() {
        val previous = cachedApi
        epoch.incrementAndGet()
        active = null
        cachedApi = null
        _state.value = ConnectionSnapshot(
            state = ConnectionState.UNPAIRED,
            pairing = null,
            health = null,
            status = null,
            error = null,
            checkedAt = now(),
            loaded = true,
        )
        closeRetiredApi(previous)
    }

    /** The current connection in another state. */
    private fun snapshot(
        state: ConnectionState,
        health: Health? = null,
        status: Status? = null,
        error: String? = null,
        checkedAt: Long? = null,
    ): ConnectionSnapshot = _state.value.copy(
        state = state,
        health = health,
        status = status,
        error = error,
        checkedAt = checkedAt,
        loaded = true,
    )

    /** The pairing is kept, so the shell can say why, but the only way forward is pairing again over https. */
    private fun refuseCleartext() {
        _state.value = snapshot(
            ConnectionState.UNAUTHORIZED,
            error = "This gateway was paired over plain http://, which would send this device's key " +
                "unencrypted. Pair again with the https:// address the gateway shows.",
            checkedAt = now(),
        )
    }

    private fun tellLost(connection: SavedConnection) {
        val what = if (connection.isCloud) "Add the key again" else "Pair it again"
        noticeQueue.trySend("“${connection.name}” could no longer be opened on this phone, so it was removed. $what to use it.")
    }

    // --- secrets and cloud clients -------------------------------------------------------------------

    /** A gateway's token, for its own client and only while it is in use. */
    private fun tokenFor(id: String): String? = active?.takeIf { it.id == id }?.secret

    /** A key, for its own client. One that is not in use is opened for this one request. */
    private fun keyFor(id: String): String? = tokenFor(id) ?: pairingStore.secretOf(id)

    private fun cloudClient(id: String): CloudClient = synchronized(cloudClients) {
        cloudClients.getOrPut(id) {
            val service = checkNotNull(cloud) { "This build has no Open Design Cloud connection." }
            CloudClient(service.createApi({ keyFor(id) }, { noteKeyRejected(id) }))
        }
    }

    private fun dropCloudClient(id: String) {
        val client = synchronized(cloudClients) { cloudClients.remove(id) } ?: return
        client.listener?.cancel()
        (client.api as? java.io.Closeable)?.close()
    }

    /** A cached cloud client may still belong to [cloudClients], which closes it in [dropCloudClient]. */
    private fun closeRetiredApi(client: GatewayApi?) {
        if (client == null) return
        val sharedWithCloud = synchronized(cloudClients) {
            cloudClients.values.any { it.api === client }
        }
        if (!sharedWithCloud) (client as? java.io.Closeable)?.close()
    }

    /** A refused key only concerns the banner when it is the one in use. */
    private fun noteKeyRejected(id: String) {
        if (id == active?.id) noteUnauthorized() else refused.update { it + id }
    }

    /** Tells the job store which key looks after what, before a client could pick up another key's job. */
    private suspend fun shareWork() {
        val saved = pairingStore.connections.first()
        work.setAccounts(saved.items.mapNotNull { it.keyFingerprint }.toSet(), saved.active?.keyFingerprint)
    }

    /**
     * Keeps a client for every key that has unfinished generations, and closes the others. This is
     * what lets a generation end under the key it began with, also after a switch or a new start.
     */
    private suspend fun settle() {
        shareWork()
        val saved = pairingStore.connections.first()
        _saved.value = saved
        val unfinished = work.unfinished.value
        val busy = saved.items.filter { it.id != saved.activeId && (unfinished[it.keyFingerprint] ?: 0) > 0 }
        val keep = busy.map { it.id } + listOfNotNull(saved.activeId)
        synchronized(cloudClients) { cloudClients.keys.filter { it !in keep } }.forEach(::dropCloudClient)
        busy.forEach { connection ->
            val client = cloudClient(connection.id)
            if (client.listener?.isActive == true) return@forEach
            if (pairingStore.secretOf(connection.id) == null) refused.update { it + connection.id }
            client.listener = scope.launch { client.api.events().collect { } }
        }
        refused.update { ids -> ids.filterTo(HashSet()) { id -> saved.items.any { it.id == id } } }
    }

    private companion object {
        const val MIN_KEY_CHARS = 8
        const val MAX_KEY_CHARS = 512
        const val MAX_NAME_CHARS = 40
        const val KEY_SHAPE = "That does not look like an API key. Copy it again from the Cloud Console."
    }
}
