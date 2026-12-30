package com.opdcode.data

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.provider.UsageSource
import com.opdcode.engine.usage.UsageReader
import com.opdcode.engine.usage.UsageReport
import com.opdcode.engine.usage.UsageWindow
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** What is known about one key's allowance. */
@Serializable
data class KeyUsage(
    val report: UsageReport? = null,
    /** From the headers of the latest answer, with the time it arrived. */
    val limits: List<UsageWindow> = emptyList(),
    val limitsAt: Long = 0,
)

data class KeyUsageState(val usage: KeyUsage = KeyUsage(), val loading: Boolean = false, val error: ApiError? = null) {
    /** The provider's own windows, or else the limits it printed on its last answer. */
    val windows: List<UsageWindow> get() = usage.report?.windows?.ifEmpty { null } ?: usage.limits

    /** The fullest window: the one that stops the work first. */
    val tightest: UsageWindow? get() = windows.filter { it.used != null }.maxByOrNull { it.used ?: 0.0 }
}

/** The providers' own usage reports for all keys. The last one is kept, so a meter is never empty while it loads. */
class UsageBoard(
    folder: File, private val keys: KeyRing, client: ProviderClient, private val now: () -> Long = System::currentTimeMillis,
) {
    private val reader = UsageReader(client, now)
    private val file = JsonFile(File(folder, "usage-reports.json"), MapSerializer(String.serializer(), KeyUsage.serializer())) { emptyMap() }
    private val state = MutableStateFlow(file.read().mapValues { KeyUsageState(it.value) })

    val usage: StateFlow<Map<String, KeyUsageState>> = state.asStateFlow()

    init {
        client.onLimits = { keyId, limits -> change(keyId) { it.copy(usage = it.usage.copy(limits = limits, limitsAt = now())) } }
    }

    fun canAsk(key: ApiKey): Boolean = key.preset.usage.let { it != null && it != UsageSource.OPEN_DESIGN }

    /** Asks the provider unless it was asked moments ago. Problems end up in the state, not in an exception. */
    suspend fun refresh(keyId: String, olderThan: Long = SHORTEST_PAUSE) {
        val key = keys.keys.value.firstOrNull { it.id == keyId }?.takeIf(::canAsk) ?: return
        synchronized(this) {
            val current = state.value[keyId]
            val pause = maxOf(olderThan, SHORTEST_PAUSE)
            if (current?.loading == true || now() - (current?.usage?.report?.fetchedAt ?: 0) < pause) return
            change(keyId) { it.copy(loading = true) }
        }
        try {
            val target = when (val opened = keys.open(keyId)) {
                is OpenedKey.Ready -> opened.target
                OpenedKey.Unreadable -> throw ApiException(ApiError(ErrorKind.KEY_REJECTED, "The saved key can no longer be read on this phone. Enter it again."))
                OpenedKey.Missing -> return forget(keyId)
            }
            val report = reader.read(target)
            if (keys.keys.value.none { it.id == key.id }) return forget(keyId)
            change(keyId) { it.copy(usage = it.usage.copy(report = report), loading = false, error = null) }
        } catch (e: CancellationException) {
            change(keyId) { it.copy(loading = false) }
            throw e
        } catch (e: ApiException) {
            change(keyId) { it.copy(loading = false, error = e.error) }
        }
    }

    @Synchronized
    fun forget(keyId: String) {
        state.value -= keyId
        save()
    }

    @Synchronized
    private fun change(keyId: String, change: (KeyUsageState) -> KeyUsageState) {
        val old = state.value[keyId] ?: KeyUsageState()
        val new = change(old)
        state.value += keyId to new
        if (new.usage != old.usage) save()
    }

    private fun save() {
        try {
            file.write(state.value.mapValues { it.value.usage })
        } catch (e: IOException) {
            // Keeping the meters up to date on screen matters more than a failed cache write.
        }
    }

    private companion object {
        /** Providers ask apps not to poll more often than this. */
        const val SHORTEST_PAUSE = 15_000L
    }
}
