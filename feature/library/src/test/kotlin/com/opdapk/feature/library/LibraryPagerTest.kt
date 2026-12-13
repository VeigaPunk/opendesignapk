package com.opdapk.feature.library

import com.opdapk.core.model.Page
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cursor paging as the two Library tabs rely on it: first page, append, single-flight, failures. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPagerTest {

    private data class Row(val id: String, val label: String = "")

    private fun pager(fetch: suspend (String?) -> Page<Row>): Pager<Row> = Pager(key = Row::id, fetch = fetch)

    @Test
    fun reloadLoadsTheFirstPageAndExposesMore() = runTest {
        val cursors = mutableListOf<String?>()
        val pager = pager { cursor ->
            cursors += cursor
            Page(items = listOf(Row("a"), Row("b")), nextCursor = "next")
        }

        pager.reload()

        assertEquals(listOf<String?>(null), cursors)
        val state = pager.state.value
        assertEquals(listOf("a", "b"), state.items.map { it.id })
        assertTrue(state.loaded)
        assertTrue(state.hasMore)
        assertFalse(state.busy)
        assertNull(state.error)
    }

    @Test
    fun loadMoreAppendsAndReplacesItemsTheGatewaySentAgain() = runTest {
        val pages = mapOf<String?, Page<Row>>(
            null to Page(items = listOf(Row("a", "first"), Row("b", "old")), nextCursor = "cursor-2"),
            "cursor-2" to Page(items = listOf(Row("b", "new"), Row("c", "third")), nextCursor = null),
        )
        val cursors = mutableListOf<String?>()
        val pager = pager { cursor ->
            cursors += cursor
            pages.getValue(cursor)
        }

        pager.reload()
        pager.loadMore()

        assertEquals(listOf(null, "cursor-2"), cursors)
        val state = pager.state.value
        assertEquals(listOf("a", "b", "c"), state.items.map { it.id })
        assertEquals("new", state.items.first { it.id == "b" }.label)
        assertFalse(state.hasMore)
        assertFalse(state.busy)
    }

    @Test
    fun loadMoreAtTheEndIssuesNoRequest() = runTest {
        var fetches = 0
        val pager = pager {
            fetches++
            Page(items = listOf(Row("a")), nextCursor = null)
        }

        pager.reload()
        pager.loadMore()
        pager.loadMore()

        assertEquals(1, fetches)
        assertEquals(listOf("a"), pager.state.value.items.map { it.id })
    }

    @Test
    fun loadMoreIsSingleFlight() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cursors = mutableListOf<String?>()
        var fetches = 0
        val pager = pager { cursor ->
            fetches++
            cursors += cursor
            if (cursor == "next") gate.await()
            Page(items = listOf(Row("a")), nextCursor = "next")
        }

        pager.reload()
        val first = launch { pager.loadMore() }
        runCurrent()
        assertTrue(pager.state.value.loadingMore)

        val second = launch { pager.loadMore() }
        runCurrent()
        assertEquals(2, fetches)
        assertEquals(listOf(null, "next"), cursors)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, fetches)
        assertEquals(listOf("a"), pager.state.value.items.map { it.id })
        assertFalse(pager.state.value.busy)
        assertTrue(first.isCompleted)
        assertTrue(second.isCompleted)
    }

    @Test
    fun failedReloadLeavesNothingOnScreenAndReportsTheError() = runTest {
        var fail = false
        val pager = pager {
            if (fail) throw GatewayException(code = "internal", message = "The gateway could not read the list.", httpStatus = 500)
            Page(items = listOf(Row("a")), nextCursor = "next")
        }

        pager.reload()
        fail = true
        pager.reload()

        val state = pager.state.value
        assertTrue(state.items.isEmpty())
        assertEquals("The gateway could not read the list.", state.error)
        assertTrue(state.failedEmpty)
        assertFalse(state.loaded)
        assertFalse(state.busy)
    }

    @Test
    fun failedRefreshKeepsTheLoadedItemsAndStillReportsTheError() = runTest {
        var fail = false
        val pager = pager {
            if (fail) throw GatewayException(code = "internal", message = "The gateway could not read the list.", httpStatus = 500)
            Page(items = listOf(Row("a"), Row("b")), nextCursor = "next")
        }

        pager.reload()
        fail = true
        pager.refresh()

        val state = pager.state.value
        assertEquals(listOf("a", "b"), state.items.map { it.id })
        assertEquals("The gateway could not read the list.", state.error)
        assertTrue(state.loaded)
        assertTrue(state.hasMore)
        assertFalse(state.refreshing)
        assertFalse(state.busy)
    }

    @Test
    fun upsertPutsNewItemsFirstAndReplacesExistingOnesInPlace() = runTest {
        val pager = pager { Page(items = listOf(Row("a", "a-old"), Row("b", "b-old")), nextCursor = null) }
        pager.reload()

        pager.upsert(Row("new", "new-label"))
        assertEquals(listOf("new", "a", "b"), pager.state.value.items.map { it.id })

        pager.upsert(Row("a", "a-new"))
        assertEquals(listOf("new", "a", "b"), pager.state.value.items.map { it.id })
        assertEquals("a-new", pager.state.value.items.first { it.id == "a" }.label)
        assertEquals("b-old", pager.state.value.items.first { it.id == "b" }.label)
    }

    @Test
    fun removeDropsTheItem() = runTest {
        val pager = pager { Page(items = listOf(Row("a"), Row("b")), nextCursor = null) }
        pager.reload()

        pager.remove("a")

        assertEquals(listOf("b"), pager.state.value.items.map { it.id })
    }

    @Test
    fun aReloadDropsTheNextPageOfTheListItReplaced() = runTest {
        val gate = CompletableDeferred<Unit>()
        var generation = "old"
        val pager = pager { cursor ->
            if (cursor == "old-2") {
                gate.await()
                return@pager Page(items = listOf(Row("old-b")), nextCursor = "old-3")
            }
            Page(items = listOf(Row("$generation-a")), nextCursor = "$generation-2")
        }
        pager.reload()
        val more = launch { pager.loadMore() }
        runCurrent()

        generation = "new"
        pager.reload()
        gate.complete(Unit)
        more.join()

        val state = pager.state.value
        assertEquals(listOf("new-a"), state.items.map { it.id })
        assertEquals("new-2", state.nextCursor)
        assertFalse(state.busy)
    }

    @Test
    fun cancelledLoadLeavesNoBusyState() = runTest {
        val gate = CompletableDeferred<Unit>()
        val pager = pager {
            gate.await()
            Page(items = listOf(Row("a")), nextCursor = null)
        }

        val load = launch { pager.reload() }
        runCurrent()
        assertTrue(pager.state.value.loading)

        load.cancelAndJoin()

        val state = pager.state.value
        assertFalse(state.loading)
        assertFalse(state.busy)
        assertTrue(state.items.isEmpty())
    }
}
