package com.opdapk.feature.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException

/**
 * One asynchronous read, kept in a store that survives leaving the screen.
 *
 * [rememberOdLoad] keeps its answer only while its composable is composed, so a screen that is
 * popped and reopened — after a picker, after back, after a rotation that drops the entry — reads
 * the gateway again and shows skeletons a second time. [rememberOdCachedLoad] keeps the last answer
 * per [cacheKey] in memory for as long as the process lives, and refreshes quietly behind it.
 *
 * The cache holds only what a screen would show anyway (project rows, catalogue rows); nothing raw
 * from a run's event stream is ever put here.
 */
internal object OdScreenCache {
    private val values = mutableMapOf<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String): T? = values[key] as? T

    fun put(key: String, value: Any?) {
        values[key] = value
    }

    fun clear(key: String) {
        values.remove(key)
    }

    fun clearAll() {
        values.clear()
    }
}

/** Drops every cached answer, so the next screen read really asks the gateway. */
internal fun clearOdScreenCache() = OdScreenCache.clearAll()

/**
 * Like [rememberOdLoad], with the last answer per [cacheKey] shown immediately and refreshed
 * behind it. [reload] forces a fresh read even when an answer is cached.
 */
@Composable
internal fun <T> rememberOdCachedLoad(
    cacheKey: String,
    vararg keys: Any?,
    load: suspend (GatewayApi) -> T,
): OdLoad<T> {
    val api = rememberGatewayApi()
    var value by remember(cacheKey) { mutableStateOf(OdScreenCache.get<T>(cacheKey)) }
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    var loading by remember(cacheKey) { mutableStateOf(api != null && value == null) }
    var token by remember(cacheKey) { mutableIntStateOf(0) }
    LaunchedEffect(api, cacheKey, token, *keys) {
        if (api == null) {
            loading = false
            error = null
            value = null
            return@LaunchedEffect
        }
        loading = value == null
        error = null
        try {
            val fresh = load(api)
            value = fresh
            OdScreenCache.put(cacheKey, fresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A refresh that fails behind a cached answer keeps the answer and stays quiet.
            if (value == null) error = describe(e)
        } finally {
            loading = false
        }
    }
    return OdLoad(
        value = value,
        error = error,
        loading = loading,
        reload = { token++ },
    )
}
