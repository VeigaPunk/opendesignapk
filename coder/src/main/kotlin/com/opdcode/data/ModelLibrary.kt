package com.opdcode.data

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.provider.ModelInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
data class StoredModels(
    /** The address the list came from; a list from another server is not shown. */
    val baseUrl: String = "",
    val fetchedAt: Long = 0,
    val fetched: List<ModelInfo> = emptyList(),
    /** Names the person typed themselves. */
    val typed: List<ModelInfo> = emptyList(),
)

data class ModelList(
    val stored: StoredModels = StoredModels(),
    val loading: Boolean = false,
    val error: ApiError? = null,
    val fallback: List<ModelInfo> = emptyList(),
) {
    val models: List<ModelInfo>
        get() = (stored.typed + stored.fetched.ifEmpty { fallback }).distinctBy { it.id }
}

/** The model lists of all keys: the last one fetched is kept on the phone and shown at once. */
class ModelLibrary(private val folder: File, private val keys: KeyRing, private val client: ProviderClient) {
    private val state = MutableStateFlow(keys.keys.value.associate { it.id to load(it) })

    val lists: StateFlow<Map<String, ModelList>> = state.asStateFlow()

    /** Fetches the list of [keyId] now. Problems end up in the list's state, not in an exception. */
    suspend fun refresh(keyId: String) {
        val key = keys.keys.value.firstOrNull { it.id == keyId } ?: return
        change(key) { it.copy(loading = true, error = null) }
        try {
            val target = when (val opened = keys.open(keyId)) {
                is OpenedKey.Ready -> opened.target
                OpenedKey.Unreadable -> throw ApiException(ApiError(ErrorKind.KEY_REJECTED, "The saved key can no longer be read on this phone. Enter it again."))
                OpenedKey.Missing -> return
            }
            val fetched = client.models(target).sortedWith(NEWEST_FIRST)
            change(key) { list ->
                val stored = list.stored.copy(baseUrl = key.baseUrl, fetchedAt = System.currentTimeMillis(), fetched = fetched)
                file(keyId).write(stored)
                list.copy(stored = stored, loading = false)
            }
        } catch (e: CancellationException) {
            change(key) { it.copy(loading = false) }
            throw e
        } catch (e: ApiException) {
            change(key) { it.copy(loading = false, error = e.error) }
        }
    }

    fun isStale(keyId: String, now: Long = System.currentTimeMillis()): Boolean {
        val list = state.value[keyId] ?: return true
        val key = keys.keys.value.firstOrNull { it.id == keyId } ?: return false
        return !list.loading && (list.stored.baseUrl != key.baseUrl || now - list.stored.fetchedAt > MAX_AGE_MILLIS)
    }

    /** Remembers a name the provider's list does not have. */
    fun addTyped(keyId: String, modelId: String) {
        val key = keys.keys.value.firstOrNull { it.id == keyId } ?: return
        change(key) { list ->
            if (list.models.any { it.id == modelId }) return@change list
            val stored = list.stored.copy(typed = list.stored.typed + ModelInfo(modelId, unconfirmed = true))
            file(keyId).write(stored)
            list.copy(stored = stored)
        }
    }

    /** What is known about [ref]; a name nobody listed is still usable. */
    fun find(ref: ModelRef): ModelInfo =
        state.value[ref.keyId]?.models?.firstOrNull { it.id == ref.modelId } ?: ModelInfo(ref.modelId, unconfirmed = true)

    fun forget(keyId: String) {
        File(folder, "$keyId.json").delete()
        state.update { it - keyId }
    }

    private fun load(key: ApiKey): ModelList {
        val stored = file(key.id).read()
        val current = if (stored.baseUrl == key.baseUrl) stored else StoredModels(typed = stored.typed)
        return ModelList(current, fallback = key.preset.fallbackModels.map { ModelInfo(it, unconfirmed = true) })
    }

    private fun change(key: ApiKey, change: (ModelList) -> ModelList) = synchronized(this) {
        val current = state.value[key.id] ?: load(key)
        state.value += key.id to change(current)
    }

    private fun file(keyId: String) = JsonFile(File(folder, "$keyId.json"), StoredModels.serializer()) { StoredModels() }

    private companion object {
        const val MAX_AGE_MILLIS = 24L * 60 * 60 * 1000
        val NEWEST_FIRST = compareByDescending<ModelInfo> { it.created ?: 0 }.thenBy { it.name.lowercase() }
    }
}
