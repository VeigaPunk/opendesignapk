package com.opdcode.data

import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.search.SearchService
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchKeysTest {
    @get:Rule val temp = TemporaryFolder()
    private val cipher = testCipher()
    private val ring by lazy { KeyRing(temp.root, cipher) }
    private val keys by lazy { SearchKeys(temp.root, cipher, ring) }

    private fun pass(label: String, secret: String) = ring.save(KeyDraft(null, "omp-pass", label, Protocol.CHAT, "https://cloud.stencil.so/v1", secret))

    @Test fun `without any key only the free searches are left`() {
        assertEquals(listOf(SearchService.FREE, SearchService.EXA_FREE), keys.routes(null).map { it.service })
        assertTrue(keys.routes(SearchService.OMP_PASS).isEmpty())
        assertTrue(keys.routes(SearchService.EXA).isEmpty())
    }

    @Test fun `the pass in Keys searches at its own server, before anyone else`() {
        keys.save(SearchService.EXA, "exa-0123456789ab")
        val key = pass("omp pass", "sk-omp-0123456789ab")
        val routes = keys.routes(null)
        assertEquals(listOf(SearchService.OMP_PASS, SearchService.EXA, SearchService.FREE, SearchService.EXA_FREE), routes.map { it.service })
        assertEquals("https://cloud.stencil.so/v1/search", routes.first().address)
        assertEquals("sk-omp-0123456789ab", routes.first().secret)
        assertEquals("https://api.exa.ai/search", routes[1].address)
        assertFalse("sk-omp" in routes.toString())
        assertEquals(listOf(SearchService.OMP_PASS), keys.routes(SearchService.OMP_PASS).map { it.service })

        ring.setEnabled(key.id, false)
        assertFalse(keys.has(SearchService.OMP_PASS))
    }

    @Test fun `a second pass stands in for the first`() {
        pass("One", "sk-omp-aaaaaaaaaaaa")
        pass("Two", "sk-omp-bbbbbbbbbbbb")
        assertEquals(2, keys.routes(SearchService.OMP_PASS).size)
    }

    @Test fun `a search key is stored sealed, survives a restart and can be removed`() {
        assertNotNull(keys.save(SearchService.BRAVE, "two words"))
        assertNull(keys.save(SearchService.BRAVE, "  BSA-0123456789wxyz\n"))
        val file = File(temp.root, "search-keys.json")
        assertFalse("0123456789" in file.readText())
        assertEquals("wxyz", keys.keys.value[SearchService.BRAVE]?.hint)
        val again = SearchKeys(temp.root, cipher, ring)
        assertEquals("BSA-0123456789wxyz", again.routes(SearchService.BRAVE).single().secret)
        assertTrue("a key sealed elsewhere is no way to search", SearchKeys(temp.root, testCipher(), ring).routes(SearchService.BRAVE).isEmpty())
        again.save(SearchService.BRAVE, "")
        assertFalse(again.has(SearchService.BRAVE))
    }
}
