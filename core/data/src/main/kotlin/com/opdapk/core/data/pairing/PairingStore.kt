package com.opdapk.core.data.pairing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.opdapk.core.data.token.TokenCipher
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.network.GatewayEndpoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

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

/**
 * Persistence seam for the pairing. The device always talks to this interface; the DataStore
 * implementation writes only a sealed token, and the in-memory fakes used by tests hold the same
 * contract without touching preferences or the keystore.
 */
interface PairingStore {
    /** The stored pairing, or null when this device is not paired. Emits after every save/clear. */
    val pairing: Flow<Pairing?>

    /**
     * The plaintext bearer token, decrypted once and cached in memory. Returns null when there is
     * no token or the stored value can no longer be opened; in that case the pairing is cleared.
     */
    suspend fun token(): String?

    /** Persists [pairing] with [token] (or removes the token when null) in one atomic write. */
    suspend fun save(pairing: Pairing, token: String?)

    /** Forgets the pairing and the cached token. */
    suspend fun clear()
}

/** The one DataStore handle for the gateway file; a second instance per process would throw. */
private val Context.gatewayDataStore: DataStore<Preferences> by preferencesDataStore(name = "gateway")

/**
 * [PairingStore] over the `gateway` preferences file. The base URL, certificate pin, device and
 * gateway labels are stored as text; the token is stored only as the Base64 envelope produced by
 * [TokenCipher], so the plaintext never reaches disk.
 */
class DataStorePairingStore(
    context: Context,
    private val cipher: TokenCipher,
) : PairingStore {

    private val store = context.applicationContext.gatewayDataStore

    @Volatile
    private var cachedToken: String? = null

    override val pairing: Flow<Pairing?> = store.data
        .map { preferences -> readPairing(preferences) }
        .distinctUntilChanged()

    override suspend fun token(): String? {
        cachedToken?.let { return it }
        val sealed = store.data.first()[Keys.TOKEN] ?: return null
        val plain = cipher.decrypt(sealed)
        if (plain == null) {
            // The key or the token is unusable: forget the pairing instead of retrying forever.
            clear()
            return null
        }
        cachedToken = plain
        return plain
    }

    override suspend fun save(pairing: Pairing, token: String?) {
        // Encrypt before the edit so a keystore failure leaves the previous pairing untouched.
        val sealed = token?.let(cipher::encrypt)
        store.edit { preferences ->
            preferences[Keys.BASE_URL] = pairing.endpoint.baseUrl
            preferences.putOrRemove(Keys.PIN, pairing.endpoint.pinSha256)
            preferences.putOrRemove(Keys.TOKEN, sealed)
            preferences.putOrRemove(Keys.DEVICE_ID, pairing.deviceId)
            preferences.putOrRemove(Keys.DEVICE_NAME, pairing.deviceName)
            preferences.putOrRemove(Keys.GATEWAY_NAME, pairing.gatewayName)
            preferences.putOrRemove(Keys.GATEWAY_VERSION, pairing.gatewayVersion)
            // Absent for a gateway, which is what every pairing stored before this field was.
            preferences.putOrRemove(Keys.MODE, MODE_CLOUD.takeIf { pairing.mode == ConnectionMode.CLOUD })
        }
        cachedToken = token
    }

    override suspend fun clear() {
        cachedToken = null
        store.edit { preferences -> preferences.clear() }
    }

    private fun readPairing(preferences: Preferences): Pairing? {
        val baseUrl = preferences[Keys.BASE_URL] ?: return null
        val endpoint = try {
            GatewayEndpoint.parse(baseUrl, preferences[Keys.PIN])
        } catch (e: IllegalArgumentException) {
            return null
        }
        return Pairing(
            endpoint = endpoint,
            deviceId = preferences[Keys.DEVICE_ID],
            deviceName = preferences[Keys.DEVICE_NAME],
            gatewayName = preferences[Keys.GATEWAY_NAME],
            gatewayVersion = preferences[Keys.GATEWAY_VERSION],
            mode = if (preferences[Keys.MODE] == MODE_CLOUD) ConnectionMode.CLOUD else ConnectionMode.GATEWAY,
        )
    }

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value == null) remove(key) else this[key] = value
    }

    private object Keys {
        val BASE_URL = stringPreferencesKey("base_url")
        val PIN = stringPreferencesKey("pin_sha256")
        val TOKEN = stringPreferencesKey("token_sealed")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val GATEWAY_NAME = stringPreferencesKey("gateway_name")
        val GATEWAY_VERSION = stringPreferencesKey("gateway_version")
        val MODE = stringPreferencesKey("mode")
    }

    private companion object {
        const val MODE_CLOUD = "cloud"
    }
}
