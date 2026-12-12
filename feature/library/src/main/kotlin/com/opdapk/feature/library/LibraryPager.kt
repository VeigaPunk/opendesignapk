package com.opdapk.feature.library

import com.opdapk.core.model.Page
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

/**
 * One cursor-paged gateway list as the UI sees it.
 *
 * [loaded] means at least one page arrived; [error] is the failure of the last attempt and stays
 * non-null only until the next attempt, so a failed refresh never hides the items already on screen.
 */
internal data class PageState<T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val errorIsTransport: Boolean = false,
) {
    val hasMore: Boolean get() = nextCursor != null
    val busy: Boolean get() = loading || refreshing || loadingMore

    /** The first page is on its way and there is nothing to show yet. */
    val initialLoading: Boolean get() = loading && items.isEmpty()

    /** A failure left nothing to show. */
    val failedEmpty: Boolean get() = !loading && items.isEmpty() && error != null
}

/**
 * Cursor paging for one gateway list, single-flight.
 *
 * [reload] drops the old items first (the filters changed, so they no longer belong on screen);
 * [refresh] keeps them while the first page is fetched again; [loadMore] appends the next page.
 * A concurrent call is dropped instead of queued, so a pull-to-refresh storm cannot pile up
 * requests, and a cancelled load leaves no half-applied state behind.
 */
internal class Pager<T>(
    private val key: (T) -> String,
    private val fetch: suspend (cursor: String?) -> Page<T>,
) {

    private val _state = MutableStateFlow(PageState<T>())
    val state: StateFlow<PageState<T>> = _state.asStateFlow()

    private val lock = Mutex()

    /** First page for a new filter set: the previous items go away at once. */
    suspend fun reload() = load(reset = true)

    /** First page again, keeping what is on screen until the answer arrives. */
    suspend fun refresh() = load(reset = false)

    /** Appends the next page; a no-op at the end of the list or while another load runs. */
    suspend fun loadMore() {
        if (!lock.tryLock()) return
        try {
            val cursor = _state.value.nextCursor ?: return
            if (_state.value.busy) return
            _state.update { it.copy(loadingMore = true, error = null) }
            val page = try {
                fetch(cursor)
            } catch (e: CancellationException) {
                _state.update { it.copy(loadingMore = false) }
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(loadingMore = false, error = failureMessage(e), errorIsTransport = e.isTransportFailure())
                }
                return
            }
            _state.update {
                it.copy(
                    items = it.items.merged(page.items),
                    nextCursor = page.nextCursor,
                    loaded = true,
                    loadingMore = false,
                    error = null,
                    errorIsTransport = false,
                )
            }
        } finally {
            lock.unlock()
        }
    }

    /** Puts one item in the list (newest first when it is new), for the app's own writes. */
    fun upsert(item: T) {
        _state.update { snapshot ->
            val id = key(item)
            val index = snapshot.items.indexOfFirst { key(it) == id }
            val items = if (index >= 0) {
                snapshot.items.toMutableList().also { it[index] = item }
            } else {
                ArrayList<T>(snapshot.items.size + 1).also {
                    it.add(item)
                    it.addAll(snapshot.items)
                }
            }
            snapshot.copy(items = items)
        }
    }

    fun remove(id: String) {
        _state.update { it.copy(items = it.items.filterNot { item -> key(item) == id }) }
    }

    private suspend fun load(reset: Boolean) {
        if (!lock.tryLock()) return
        try {
            if (reset) {
                _state.value = PageState(loading = true)
            } else {
                _state.update { it.copy(refreshing = true, error = null) }
            }
            val page = try {
                fetch(null)
            } catch (e: CancellationException) {
                _state.update { it.copy(loading = false, refreshing = false) }
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = failureMessage(e),
                        errorIsTransport = e.isTransportFailure(),
                    )
                }
                return
            }
            _state.value = PageState(
                items = page.items.distinctBy(key),
                nextCursor = page.nextCursor,
                loaded = true,
            )
        } finally {
            lock.unlock()
        }
    }

    /** Keeps the loaded order, replaces items the gateway re-sent and appends the new page. */
    private fun List<T>.merged(incoming: List<T>): List<T> {
        if (incoming.isEmpty()) return this
        val fresh = incoming.associateBy(key)
        val seen = HashSet<String>(size + incoming.size)
        val out = ArrayList<T>(size + incoming.size)
        for (item in this) {
            val newest = fresh[key(item)] ?: item
            if (seen.add(key(newest))) out.add(newest)
        }
        for (item in incoming) {
            if (seen.add(key(item))) out.add(item)
        }
        return out
    }
}

private fun failureMessage(e: Throwable): String =
    e.message?.takeIf { it.isNotBlank() } ?: "The gateway request failed."

private fun Throwable.isTransportFailure(): Boolean = this is GatewayException && isTransport
