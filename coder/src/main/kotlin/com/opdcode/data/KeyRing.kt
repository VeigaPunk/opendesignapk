package com.opdcode.data

import com.opdcode.engine.provider.HostCheck
import com.opdcode.engine.provider.Preset
import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.provider.Target
import com.opdcode.engine.provider.completeBaseUrl
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One configured provider key. The key itself is only here in its sealed form. */
@Serializable
data class ApiKey(
    val id: String,
    val presetId: String,
    val label: String,
    val protocol: Protocol,
    val baseUrl: String,
    /** Null for a server that needs no key. */
    val sealed: String? = null,
    /** The last four characters, which is all the app ever shows. */
    val hint: String = "",
    val enabled: Boolean = true,
) {
    val preset: Preset get() = Presets.of(presetId)
    val host: String get() = baseUrl.toHttpUrlOrNull()?.host ?: baseUrl
}

/** What the person typed. A blank [secret] on an existing key keeps the stored one. */
class KeyDraft(
    val id: String? = null,
    val presetId: String,
    val label: String,
    val protocol: Protocol,
    val address: String,
    val secret: String,
)

enum class KeyField { ADDRESS, SECRET }

class KeyProblem(val field: KeyField, override val message: String) : Exception(message)

/** A key made ready for a request, or the reason it cannot be. */
sealed interface OpenedKey {
    data class Ready(val target: Target) : OpenedKey

    /** The sealing key is gone, so the stored value is worthless and has to be typed again. */
    data object Unreadable : OpenedKey
    data object Missing : OpenedKey
}

class KeyRing(folder: File, private val cipher: SecretCipher) {
    private val file = JsonFile(File(folder, "keys.json"), ListSerializer(ApiKey.serializer())) { emptyList() }
    private val state = MutableStateFlow(file.read())

    val keys: StateFlow<List<ApiKey>> = state.asStateFlow()

    /** Checks [draft] and opens it for a test call without storing anything. */
    fun target(draft: KeyDraft): Target {
        val address = checkedAddress(draft)
        return Target(Presets.of(draft.presetId), draft.protocol, address, checkedSecret(draft, address), draft.label)
    }

    @Synchronized
    fun save(draft: KeyDraft): ApiKey {
        val address = checkedAddress(draft)
        val secret = checkedSecret(draft, address)
        val old = state.value.firstOrNull { it.id == draft.id }
        val key = ApiKey(
            id = old?.id ?: UUID.randomUUID().toString(),
            presetId = draft.presetId,
            label = draft.label.trim().take(60).ifEmpty { freeLabel(ownName(draft.presetId, address), old?.id) },
            protocol = draft.protocol,
            baseUrl = address,
            sealed = if (secret.isEmpty()) null else cipher.encrypt(secret),
            hint = if (secret.length >= 12) secret.takeLast(4) else "",
            enabled = old?.enabled ?: true,
        )
        store(if (old == null) state.value + key else state.value.map { if (it.id == key.id) key else it })
        return key
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) = store(state.value.map { if (it.id == id) it.copy(enabled = enabled) else it })

    @Synchronized
    fun delete(id: String) = store(state.value.filter { it.id != id })

    fun open(id: String): OpenedKey {
        val key = state.value.firstOrNull { it.id == id } ?: return OpenedKey.Missing
        val secret = if (key.sealed == null) "" else cipher.decrypt(key.sealed) ?: return OpenedKey.Unreadable
        return OpenedKey.Ready(Target(key.preset, key.protocol, key.baseUrl, secret, key.label, key.id))
    }

    /** The saved key with this very secret for the same provider, so a second paste does not store it twice. */
    fun find(presetId: String, secret: String): ApiKey? = state.value.firstOrNull { key ->
        key.presetId == presetId && key.sealed != null && (key.hint.isEmpty() || secret.endsWith(key.hint)) && cipher.decrypt(key.sealed) == secret
    }

    private fun checkedAddress(draft: KeyDraft): String =
        when (val check = completeBaseUrl(draft.address, Presets.of(draft.presetId))) {
            is HostCheck.Allowed -> check.text
            is HostCheck.Refused -> throw KeyProblem(KeyField.ADDRESS, check.reason)
        }

    private fun checkedSecret(draft: KeyDraft, address: String): String {
        val typed = draft.secret.trim()
        if (typed.any { it.code !in 0x21..0x7E }) {
            throw KeyProblem(KeyField.SECRET, "A key has no spaces or special characters. Copy it again from the provider.")
        }
        if (typed.isNotEmpty()) return typed
        val old = state.value.firstOrNull { it.id == draft.id }
        if (old?.sealed != null) {
            if (!sameServer(old.baseUrl, address)) {
                throw KeyProblem(KeyField.SECRET, "Enter the key again. It was saved for ${old.host} and is never sent to another address by itself.")
            }
            return cipher.decrypt(old.sealed)
                ?: throw KeyProblem(KeyField.SECRET, "The saved key can no longer be read on this phone. Enter it again.")
        }
        if (Presets.of(draft.presetId).needsKey) throw KeyProblem(KeyField.SECRET, "Paste the key.")
        return ""
    }

    private fun sameServer(a: String, b: String): Boolean {
        val left = a.toHttpUrlOrNull() ?: return false
        val right = b.toHttpUrlOrNull() ?: return false
        return left.scheme == right.scheme && left.host == right.host && left.port == right.port
    }

    /** What a key is called when nobody named it: its provider, or the server for an address of the person's own. */
    private fun ownName(presetId: String, address: String): String {
        val server = address.toHttpUrlOrNull()?.takeIf { Presets.of(presetId).baseUrl.isEmpty() } ?: return Presets.of(presetId).name
        return if (server.port == HttpUrl.defaultPort(server.scheme)) server.host else "${server.host}:${server.port}"
    }

    private fun freeLabel(name: String, ownId: String?): String {
        val taken = state.value.filter { it.id != ownId }.map { it.label }.toSet()
        return generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it !in taken }
    }

    private fun store(keys: List<ApiKey>) {
        file.write(keys)
        state.value = keys
    }
}
