package com.opdapk.core.data.pairing

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.opdapk.core.data.token.TokenCipher
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.OpdJson
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.cloud.keyFingerprint
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * What the device remembers about its gateway after pairing. The bearer token deliberately is not
 * part of this type: it is only readable through [PairingStore.token] so it can never be slipped
 * into a UI state, a log line or an error message by accident.
 */
data class Pairing(
    val endpoint: GatewayEndpoint,
    val deviceId: String?,
    val deviceName: String?,
    val gatewayName: String?,
    val gatewayVersion: String?,
    /** [ConnectionMode.CLOUD] means the sealed token is the person's own Open Design key. */
    val mode: ConnectionMode = ConnectionMode.GATEWAY,
)

/** One connection the person saved: an Open Design key or a paired gateway. Never carries the secret. */
data class SavedConnection(
    /** Random, and the same for as long as the connection is saved. */
    val id: String,
    val pairing: Pairing,
    /** What the person called it, or null while it has its default name. */
    val customName: String? = null,
    /** The last characters of an Open Design key, kept so it can be recognised without opening it. */
    val keyHint: String? = null,
    /** Tells one Open Design key from another (see [keyFingerprint]). */
    val keyFingerprint: String? = null,
) {
    val isCloud: Boolean get() = pairing.mode == ConnectionMode.CLOUD

    /** The name every screen shows. */
    val name: String
        get() = customName ?: when {
            !isCloud -> pairing.gatewayName ?: "Gateway"
            keyHint == null -> DEFAULT_KEY_NAME
            else -> "$DEFAULT_KEY_NAME …$keyHint"
        }

    private companion object {
        const val DEFAULT_KEY_NAME = "Open Design key"
    }
}

/** Every saved connection, in the order they were added, and which one the app uses. */
data class SavedConnections(
    val items: List<SavedConnection> = emptyList(),
    val activeId: String? = null,
) {
    val active: SavedConnection? get() = items.firstOrNull { it.id == activeId }
}

/** The outcome of [PairingStore.save]: the row it ended up in, and whether that row was there before. */
data class SaveResult(val connection: SavedConnection, val alreadySaved: Boolean)

/**
 * Persistence seam for the saved connections. The device always talks to this interface; the
 * DataStore implementation writes only sealed secrets, and the in-memory fakes used by tests hold
 * the same contract without touching preferences or the keystore.
 *
 * It keeps no opened secret: whoever asks for one decides how long to hold it.
 */
interface PairingStore {
    /** Every saved connection. Emits after every change. */
    val connections: Flow<SavedConnections>

    /**
     * Opens the secret of the connection in use. Null when there is none or it can no longer be
     * opened; the caller then drops that connection with [clear].
     */
    suspend fun token(): String?

    /**
     * Opens the secret of connection [id], also when it is not in use. Null when it is not saved or
     * cannot be opened. Not suspending, because a network client asks for it on its own thread.
     */
    fun secretOf(id: String): String?

    /**
     * Saves [pairing] with its [token] and makes it the one in use, in one atomic write. The same
     * Open Design key, or a gateway at the same address, updates its row and keeps its name instead
     * of being saved twice. [replacing] names a connection the new one takes the place of.
     */
    suspend fun save(pairing: Pairing, token: String?, replacing: String? = null): SaveResult

    /** Uses connection [id] from now on; nothing happens when it is not saved. */
    suspend fun activate(id: String)

    /** Names connection [id]; null or blank gives it its default name back. */
    suspend fun rename(id: String, name: String?)

    /** Forgets connection [id] and its secret. When it was in use, another saved one takes over. */
    suspend fun remove(id: String)

    /** [remove] for the connection in use. */
    suspend fun clear()
}

/** The one DataStore handle for the gateway file; a second instance per process would throw. */
private val Context.gatewayDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "gateway",
    produceMigrations = { listOf(SingleSlotMigration()) },
)

/**
 * [PairingStore] over the `gateway` preferences file: one JSON list of connections and the id of the
 * one in use. Addresses, pins and labels are stored as text; each secret is stored only as its own
 * Base64 envelope produced by [TokenCipher], so no plaintext ever reaches disk.
 */
class DataStorePairingStore internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: TokenCipher,
) : PairingStore {

    constructor(context: Context, cipher: TokenCipher) : this(context.applicationContext.gatewayDataStore, cipher)

    /** The last known rows, still sealed, for [secretOf]. */
    @Volatile
    private var latest: List<StoredConnection> = emptyList()

    override val connections: Flow<SavedConnections> = store.data
        .map { preferences -> read(preferences) }
        .distinctUntilChanged()

    override suspend fun token(): String? {
        val id = read(store.data.first()).activeId ?: return null
        val plain = secretOf(id) ?: return null
        val row = latest.firstOrNull { it.id == id }
        // A key saved before there were several has no mark yet, and only the opened key can give it one.
        if (row?.mode == MODE_CLOUD && row.keyFingerprint == null) {
            change { rows, active -> rows.replace(id) { it.marked(plain) } to active }
        }
        return plain
    }

    override fun secretOf(id: String): String? =
        latest.firstOrNull { it.id == id }?.sealed?.let(cipher::decrypt)

    override suspend fun save(pairing: Pairing, token: String?, replacing: String?): SaveResult {
        // Encrypt before the edit so a keystore failure leaves the saved connections untouched.
        val sealed = token?.let(cipher::encrypt)
        val fresh = StoredConnection.of(UUID.randomUUID().toString(), pairing, sealed).let {
            if (pairing.mode == ConnectionMode.CLOUD && token != null) it.marked(token) else it
        }
        var known = false
        var id = fresh.id
        val saved = change { rows, _ ->
            val same = rows.firstOrNull { it.isSameAccountAs(fresh) }
            val old = rows.firstOrNull { it.id == replacing }
            known = same != null
            id = same?.id ?: fresh.id
            val row = fresh.copy(id = id, name = same?.name ?: old?.name)
            // The new row stands where the row it updates or replaces stood.
            val at = rows.indexOfFirst { it === (same ?: old) }
            val next = if (at < 0) rows + row else rows.toMutableList().also { it[at] = row }
            next.filterNot { it.id == replacing && it.id != id } to id
        }
        return SaveResult(checkNotNull(saved.items.firstOrNull { it.id == id }), alreadySaved = known)
    }

    override suspend fun activate(id: String) {
        change { rows, active -> rows to if (rows.any { it.id == id }) id else active }
    }

    override suspend fun rename(id: String, name: String?) {
        change { rows, active -> rows.replace(id) { it.copy(name = name?.trim()?.ifEmpty { null }) } to active }
    }

    override suspend fun remove(id: String) {
        change { rows, active ->
            val rest = rows.filterNot { it.id == id }
            rest to if (active == id) rest.firstOrNull()?.id else active
        }
    }

    override suspend fun clear() {
        change { rows, active ->
            val rest = rows.filterNot { it.id == active }
            rest to rest.firstOrNull()?.id
        }
    }

    /** One atomic step from the stored rows and the active id to new ones. */
    private suspend fun change(
        step: (rows: List<StoredConnection>, active: String?) -> Pair<List<StoredConnection>, String?>,
    ): SavedConnections = read(
        store.edit { preferences ->
            val (rows, active) = step(rowsOf(preferences), activeOf(preferences))
            preferences.write(rows, active)
        },
    )

    private fun read(preferences: Preferences): SavedConnections {
        val rows = rowsOf(preferences)
        latest = rows
        return SavedConnections(rows.mapNotNull { it.toSaved() }, activeOf(preferences))
    }
}

/**
 * One row as it is stored. [sealed] is the only form a secret takes here. [toString] is the id alone,
 * so a row that ends up in a message says nothing.
 */
@Serializable
internal data class StoredConnection(
    val id: String,
    val name: String? = null,
    /** `cloud`, or absent for a gateway. */
    val mode: String? = null,
    val baseUrl: String,
    val pinSha256: String? = null,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val gatewayName: String? = null,
    val gatewayVersion: String? = null,
    val sealed: String? = null,
    val keyHint: String? = null,
    val keyFingerprint: String? = null,
) {
    /** Null when the address can no longer be read; the row stays stored. */
    fun toSaved(): SavedConnection? {
        val endpoint = endpoint() ?: return null
        return SavedConnection(
            id = id,
            pairing = Pairing(
                endpoint = endpoint,
                deviceId = deviceId,
                deviceName = deviceName,
                gatewayName = gatewayName,
                gatewayVersion = gatewayVersion,
                mode = if (mode == MODE_CLOUD) ConnectionMode.CLOUD else ConnectionMode.GATEWAY,
            ),
            customName = name,
            keyHint = keyHint,
            keyFingerprint = keyFingerprint,
        )
    }

    /** The same key, or a gateway at the same host and port: only one can answer there. */
    fun isSameAccountAs(other: StoredConnection): Boolean = when {
        mode != other.mode -> false
        mode == MODE_CLOUD -> keyFingerprint != null && keyFingerprint == other.keyFingerprint
        else -> endpoint()?.let { it.host to it.port } == other.endpoint()?.let { it.host to it.port }
    }

    fun marked(key: String) = copy(keyHint = key.takeLast(HINT_CHARS), keyFingerprint = keyFingerprint(key))

    private fun endpoint(): GatewayEndpoint? = try {
        GatewayEndpoint.parse(baseUrl, pinSha256)
    } catch (e: IllegalArgumentException) {
        null
    }

    override fun toString(): String = "StoredConnection($id)"

    companion object {
        private const val HINT_CHARS = 4

        fun of(id: String, pairing: Pairing, sealed: String?) = StoredConnection(
            id = id,
            mode = MODE_CLOUD.takeIf { pairing.mode == ConnectionMode.CLOUD },
            baseUrl = pairing.endpoint.baseUrl,
            pinSha256 = pairing.endpoint.pinSha256,
            deviceId = pairing.deviceId,
            deviceName = pairing.deviceName,
            gatewayName = pairing.gatewayName,
            gatewayVersion = pairing.gatewayVersion,
            sealed = sealed,
        )
    }
}

/**
 * Turns the single pairing of 0.1.x (and of the first builds with an Open Design key) into the first
 * row of the list. The sealed secret is copied as it is, so nothing has to be opened and nobody has
 * to pair again.
 */
internal class SingleSlotMigration : DataMigration<Preferences> {

    override suspend fun shouldMigrate(currentData: Preferences): Boolean = Legacy.BASE_URL in currentData

    override suspend fun migrate(currentData: Preferences): Preferences {
        val next = currentData.toMutablePreferences()
        val row = StoredConnection(
            id = UUID.randomUUID().toString(),
            mode = currentData[Legacy.MODE],
            baseUrl = currentData[Legacy.BASE_URL] ?: return currentData,
            pinSha256 = currentData[Legacy.PIN],
            deviceId = currentData[Legacy.DEVICE_ID],
            deviceName = currentData[Legacy.DEVICE_NAME],
            gatewayName = currentData[Legacy.GATEWAY_NAME],
            gatewayVersion = currentData[Legacy.GATEWAY_VERSION],
            sealed = currentData[Legacy.TOKEN],
        )
        next.write(rowsOf(currentData) + row, activeOf(currentData) ?: row.id)
        Legacy.ALL.forEach { next.remove(it) }
        return next.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

private fun rowsOf(preferences: Preferences): List<StoredConnection> {
    val text = preferences[CONNECTIONS] ?: return emptyList()
    return try {
        OpdJson.decodeFromString(ROWS, text)
    } catch (e: IllegalArgumentException) {
        emptyList()
    }
}

/** The stored id when it still names a readable row, else the first one that can be used. */
private fun activeOf(preferences: Preferences): String? {
    val usable = rowsOf(preferences).filter { it.toSaved() != null }.map { it.id }
    return preferences[ACTIVE]?.takeIf { it in usable } ?: usable.firstOrNull()
}

private fun MutablePreferences.write(rows: List<StoredConnection>, active: String?) {
    if (rows.isEmpty()) remove(CONNECTIONS) else this[CONNECTIONS] = OpdJson.encodeToString(ROWS, rows)
    if (active == null) remove(ACTIVE) else this[ACTIVE] = active
}

private fun List<StoredConnection>.replace(id: String, change: (StoredConnection) -> StoredConnection) =
    map { if (it.id == id) change(it) else it }

private const val MODE_CLOUD = "cloud"
private val ROWS = ListSerializer(StoredConnection.serializer())
private val CONNECTIONS = stringPreferencesKey("connections")
private val ACTIVE = stringPreferencesKey("active_connection")

/** The layout with one slot, which held exactly one pairing. */
private object Legacy {
    val BASE_URL = stringPreferencesKey("base_url")
    val PIN = stringPreferencesKey("pin_sha256")
    val TOKEN = stringPreferencesKey("token_sealed")
    val DEVICE_ID = stringPreferencesKey("device_id")
    val DEVICE_NAME = stringPreferencesKey("device_name")
    val GATEWAY_NAME = stringPreferencesKey("gateway_name")
    val GATEWAY_VERSION = stringPreferencesKey("gateway_version")
    val MODE = stringPreferencesKey("mode")
    val ALL = listOf(BASE_URL, PIN, TOKEN, DEVICE_ID, DEVICE_NAME, GATEWAY_NAME, GATEWAY_VERSION, MODE)
}
