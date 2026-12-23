package com.opdapk.core.data.pairing

import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opdapk.core.data.pairing
import com.opdapk.core.data.token.AesGcm
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.cloud.keyFingerprint
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY_A = "first-key-0123456789-aaaa"
private const val KEY_B = "second-key-0123456789-bbbb"
private const val TOKEN = "device-token-0001"
private const val PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

/** The production store over a real preferences file, with a software key instead of the keystore's. */
class DataStorePairingStoreTest {

    private val folder = Files.createTempDirectory("pairings").toFile()
    private val file = File(folder, "gateway.preferences_pb")
    private val cipher = AesGcm(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /** Opens the file, runs [block] and closes it again, as one run of the app does. */
    private fun <T> run(
        migrations: List<DataMigration<Preferences>> = listOf(SingleSlotMigration()),
        block: suspend (DataStore<Preferences>) -> T,
    ): T = runBlocking {
        val job = Job()
        try {
            block(PreferenceDataStoreFactory.create(migrations = migrations, scope = CoroutineScope(Dispatchers.IO + job)) { file })
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun <T> withStore(block: suspend (DataStorePairingStore) -> T): T = run { block(DataStorePairingStore(it, cipher)) }

    private suspend fun DataStorePairingStore.now() = connections.first()

    private val cloudPairing = Pairing(
        endpoint = GatewayEndpoint.parse("https://cloud.test"),
        deviceId = null,
        deviceName = null,
        gatewayName = "Open Design Cloud",
        gatewayVersion = null,
        mode = ConnectionMode.CLOUD,
    )

    /** Writes the layout of 0.1.x (and, with [mode], of the first cloud builds) key by key. */
    private fun writeOldLayout(values: Map<String, String>) = run(migrations = emptyList()) { store ->
        store.edit { preferences -> values.forEach { (name, value) -> preferences[stringPreferencesKey(name)] = value } }
    }

    @Test
    fun aGatewayPairedByAnOlderVersionIsTheOnlyConnectionAndInUse() {
        writeOldLayout(
            mapOf(
                "base_url" to "https://192.0.2.10:8790",
                "pin_sha256" to PIN,
                "token_sealed" to cipher.encrypt(TOKEN),
                "device_id" to "device-1",
                "device_name" to "Test phone",
                "gateway_name" to "opdgw",
                "gateway_version" to "1.0.0",
            ),
        )

        val first = withStore { store ->
            val saved = store.now()
            assertEquals(1, saved.items.size)
            assertEquals(
                Pairing(GatewayEndpoint.parse("https://192.0.2.10:8790", PIN), "device-1", "Test phone", "opdgw", "1.0.0"),
                saved.active?.pairing,
            )
            assertEquals("opdgw", saved.active?.name)
            assertEquals(TOKEN, store.token())
            saved
        }
        // The id stays, so the migration ran once, and nothing of the old layout is left.
        withStore { assertEquals(first, it.now()) }
        val left = run { store -> store.data.first().asMap().keys.map { it.name } }
        assertEquals(setOf("connections", "active_connection"), left.toSet())
    }

    @Test
    fun aKeyFromTheFirstCloudBuildGetsItsHintWhenItIsFirstOpened() {
        writeOldLayout(
            mapOf(
                "base_url" to "https://cloud.test",
                "token_sealed" to cipher.encrypt(KEY_A),
                "gateway_name" to "Open Design Cloud",
                "mode" to "cloud",
            ),
        )

        withStore { store ->
            assertEquals(cloudPairing, store.now().active?.pairing)
            assertEquals("Open Design key", store.now().active?.name)
            assertEquals(KEY_A, store.token())
            assertEquals("Open Design key …aaaa", store.now().active?.name)
            assertEquals(keyFingerprint(KEY_A), store.now().active?.keyFingerprint)
            // The same key pasted again is that connection, not a second one.
            assertTrue(store.save(cloudPairing, KEY_A).alreadySaved)
            assertEquals(1, store.now().items.size)
        }
    }

    @Test
    fun aFreshInstallHasNoConnection() = withStore { store ->
        assertEquals(SavedConnections(), store.now())
        assertNull(store.token())
    }

    @Test
    fun severalConnectionsKeepTheirOwnSecretsAcrossARestart() {
        val ids = withStore { store ->
            listOf(store.save(pairing(), TOKEN), store.save(cloudPairing, KEY_A), store.save(cloudPairing, KEY_B))
                .map { it.connection.id }
        }
        assertEquals(3, ids.toSet().size)
        withStore { store ->
            assertEquals(ids, store.now().items.map { it.id })
            assertEquals(listOf("opdgw", "Open Design key …aaaa", "Open Design key …bbbb"), store.now().items.map { it.name })
            assertEquals(ids[2], store.now().activeId)
            assertEquals(KEY_B, store.token())
            store.activate(ids[0])
            assertEquals(TOKEN, store.token())
            assertEquals(KEY_A, store.secretOf(ids[1]))
            store.activate("nobody")
            assertEquals(ids[0], store.now().activeId)
        }
    }

    @Test
    fun theSameKeyOrGatewayUpdatesItsRowAndKeepsItsName() = withStore { store ->
        val key = store.save(cloudPairing, KEY_A)
        store.rename(key.connection.id, " Work ")
        val gateway = store.save(pairing("https://gateway.test:8790"), "old-token")
        val again = store.save(cloudPairing, KEY_A)
        assertFalse(key.alreadySaved)
        assertTrue(again.alreadySaved)
        assertEquals(key.connection.id, again.connection.id)
        assertEquals("Work", again.connection.name)
        assertEquals(key.connection.id, store.now().activeId)

        val paired = store.save(pairing("https://gateway.test:8790").copy(deviceId = "device-2"), "new-token")
        assertEquals(gateway.connection.id, paired.connection.id)
        assertEquals("device-2", store.now().active?.pairing?.deviceId)
        assertEquals("new-token", store.token())
        assertEquals(2, store.now().items.size)

        store.rename(key.connection.id, "  ")
        assertEquals("Open Design key …aaaa", store.now().items.first().name)
    }

    @Test
    fun aNewKeyCanTakeThePlaceOfARefusedOne() = withStore { store ->
        val old = store.save(cloudPairing, KEY_A).connection
        store.rename(old.id, "Work")
        val other = store.save(pairing(), TOKEN).connection
        val new = store.save(cloudPairing, KEY_B, replacing = old.id).connection

        assertNotEquals(old.id, new.id)
        assertEquals("Work", new.name)
        assertEquals(listOf(new.id, other.id), store.now().items.map { it.id })
        assertNull(store.secretOf(old.id))
        // Pasting the same key where a new one was asked for loses nothing.
        store.save(cloudPairing, KEY_B, replacing = new.id)
        assertEquals(listOf(new.id, other.id), store.now().items.map { it.id })
    }

    @Test
    fun oneSecretThatCannotBeOpenedTakesNothingElseWithIt() {
        val (good, bad) = withStore { store ->
            store.save(cloudPairing, KEY_A).connection.id to store.save(cloudPairing, KEY_B).connection.id
        }
        val connections = stringPreferencesKey("connections")
        run { store ->
            // Another keystore key sealed this one, as after a reset.
            val foreign = AesGcm(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()).encrypt(KEY_B)
            store.edit { preferences ->
                val sealed = Regex("\"sealed\":\"([^\"]+)\"").findAll(preferences[connections]!!).last().groupValues[1]
                preferences[connections] = preferences[connections]!!.replace(sealed, foreign)
            }
        }
        withStore { store ->
            assertEquals(bad, store.now().activeId)
            assertNull(store.token())
            store.clear()
            assertEquals(good, store.now().activeId)
            assertEquals(KEY_A, store.token())
        }
    }

    @Test
    fun removingTheLastConnectionLeavesNothingBehind() {
        withStore { store ->
            val first = store.save(cloudPairing, KEY_A).connection.id
            val second = store.save(cloudPairing, KEY_B).connection.id
            store.remove(first)
            assertEquals(second, store.now().activeId)
            assertNull(store.secretOf(first))
            store.remove(second)
            assertEquals(SavedConnections(), store.now())
        }
        assertTrue(run { store -> store.data.first().asMap().isEmpty() })
    }

    @Test
    fun noSecretIsReadableInTheFileOrInAnyText() {
        val texts = withStore { store ->
            store.save(cloudPairing, KEY_A)
            store.save(cloudPairing, KEY_B)
            store.save(pairing(), TOKEN)
            listOf(store.now().toString(), store.toString(), store.save(cloudPairing, KEY_A).toString())
        } + run { store -> store.data.first().toString() } + file.readBytes().decodeToString()
        texts.forEach { text ->
            listOf(KEY_A, KEY_B, TOKEN).forEach { secret -> assertFalse(text.contains(secret)) }
        }
        val row = StoredConnection.of("id-1", cloudPairing, "sealed-value").marked(KEY_A)
        assertEquals("StoredConnection(id-1)", row.toString())
    }
}
