package com.opdcode.engine.search

import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.providerHttpClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Real searches, run only when asked for, as they need the network:
 * `OPD_LIVE_SEARCH=1 ./gradlew :coder:testDebugUnitTest --tests '*LiveSearchCheck'`. With OMP_PASS_KEY set the pass is searched too and billed.
 */
class LiveSearchCheck {
    private fun run(route: SearchRoute, count: Int = 3) {
        val queries = listOf("latest stable Kotlin release", "OkHttp changelog site:square.github.io", "Jetpack Compose BOM version").take(count)
        val outcome = runBlocking {
            SearchTool(WebSearch(ProviderClient(providerHttpClient())) { listOf(route) }, true).run(SearchTool.NAME, JsonObject(mapOf("queries" to JsonArray(queries.map(::JsonPrimitive)))))!!
        }
        println(outcome.summary + "\n" + outcome.text.take(3_000))
        assertFalse(outcome.text, outcome.failed || "The search failed" in outcome.text)
    }

    @Test fun `the free searches answer`() {
        assumeTrue(System.getenv("OPD_LIVE_SEARCH") != null)
        run(SearchRoute(SearchService.FREE))
        // Three at once are more than Exa allows without a key.
        run(SearchRoute(SearchService.EXA_FREE), 1)
    }

    @Test fun `the pass answers`() {
        val key = System.getenv("OMP_PASS_KEY")
        assumeTrue(System.getenv("OPD_LIVE_SEARCH") != null && !key.isNullOrBlank())
        run(SearchRoute(SearchService.OMP_PASS, "https://cloud.stencil.so/v1/search", key!!))
    }
}
