package com.opdcode.engine.search

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import com.opdcode.engine.net.sseEvents
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

/** Who can search the web for the model, in the order in which the app tries them by itself. */
@Serializable
enum class SearchService(val label: String, val about: String, val keysUrl: String? = null, val address: String = "") {
    /** Parallel's search on the pass: Stencil Cloud passes request and answer through unchanged, as omp itself uses it. */
    OMP_PASS("omp pass", "Parallel's search, included in your pass"),
    PARALLEL("Parallel", "With your own Parallel key", "https://platform.parallel.ai", "https://api.parallel.ai/v1/search"),
    EXA("Exa", "With your own Exa key", "https://dashboard.exa.ai/api-keys", "https://api.exa.ai/search"),
    BRAVE("Brave", "With your own Brave Search key", "https://api-dashboard.search.brave.com/app/keys", "https://api.search.brave.com/res/v1/web/search"),
    TAVILY("Tavily", "With your own Tavily key", "https://app.tavily.com", "https://api.tavily.com/search"),

    /** Parallel's public MCP server, which answers without a key. */
    FREE("Parallel without a key", "Free, with a low limit", address = "https://mcp.parallel.ai/mcp"),
    ;

    /** Has a key that is only for searching. The pass uses the one in Keys. */
    val ownKey: Boolean get() = keysUrl != null
}

/** One way to search that is ready to use. */
class SearchRoute(val service: SearchService, val address: String = service.address, val secret: String = "") {
    override fun toString(): String = "SearchRoute($service)"
}

/** Speaks each service's own format. */
class SearchClient(private val client: ProviderClient) {

    /** At most [count] pages with about [characters] of text in all. */
    suspend fun search(route: SearchRoute, query: SearchQuery, count: Int, characters: Int): List<SearchHit> {
        val body = client.text(request(route, query, count, characters), route.secret)
        val answer = (if (route.service == SearchService.FREE) fromMcp(body) else parseJson(body)) ?: throw ApiException(ApiError(ErrorKind.UNEXPECTED))
        return read(route.service, answer).filter { it.url.startsWith("https://") || it.url.startsWith("http://") }
            .distinctBy { it.url }.filter(query::accepts).take(count)
    }

    private fun request(route: SearchRoute, query: SearchQuery, count: Int, characters: Int): Request {
        val request = Request.Builder().header("Accept", "application/json")
        return when (route.service) {
            SearchService.OMP_PASS -> request.url(route.address).header("Authorization", "Bearer ${route.secret}").send(parallel(query, characters))
            SearchService.PARALLEL -> request.url(route.address).header("x-api-key", route.secret).send(parallel(query, characters))
            SearchService.EXA -> request.url(route.address).header("x-api-key", route.secret).send {
                put("query", query.words)
                put("numResults", count)
                put("type", "auto")
                putJsonObject("contents") { putJsonObject("highlights") { put("maxCharacters", characters / count) } }
                list("includeDomains", query.sites.hosts())
                list("excludeDomains", query.without.hosts())
                query.after?.let { put("startPublishedDate", it) }
                query.before?.let { put("endPublishedDate", it) }
            }
            SearchService.TAVILY -> request.url(route.address).header("Authorization", "Bearer ${route.secret}").send {
                put("query", query.words)
                put("search_depth", "basic")
                put("max_results", count)
                list("include_domains", query.sites.hosts())
                list("exclude_domains", query.without.hosts())
                query.after?.let { put("start_date", it) }
                query.before?.let { put("end_date", it) }
            }
            SearchService.BRAVE -> request.header("X-Subscription-Token", route.secret).url(
                route.address.toHttpUrl().newBuilder().apply {
                    addQueryParameter("q", query.copy(after = null, before = null).withOperators)
                    addQueryParameter("count", count.toString())
                    addQueryParameter("extra_snippets", "true")
                    addQueryParameter("text_decorations", "false")
                    if (query.after != null || query.before != null) addQueryParameter("freshness", "${query.after ?: "1970-01-01"}to${query.before ?: "2100-01-01"}")
                }.build(),
            ).build()
            SearchService.FREE -> request.url(route.address).header("Accept", "application/json, text/event-stream").send {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "tools/call")
                putJsonObject("params") {
                    put("name", "web_search")
                    putJsonObject("arguments") {
                        put("objective", query.words)
                        list("search_queries", listOf(query.withOperators))
                    }
                }
            }
        }
    }

    private fun parallel(query: SearchQuery, characters: Int): JsonObjectBuilder.() -> Unit = {
        put("objective", query.words)
        list("search_queries", listOf(query.words))
        put("mode", "fast")
        put("max_chars_total", characters)
        if (query.sites.isNotEmpty() || query.without.isNotEmpty() || query.after != null) putJsonObject("advanced_settings") {
            putJsonObject("source_policy") {
                list("include_domains", query.sites.hosts())
                // Left out beside include_domains, where it may be ignored; the results are checked anyway.
                if (query.sites.isEmpty()) list("exclude_domains", query.without.hosts())
                query.after?.let { put("after_date", it) }
            }
        }
    }

    private fun Request.Builder.send(body: JsonObjectBuilder.() -> Unit): Request = post(buildJsonObject(body).toString().toRequestBody(JSON)).build()

    private fun JsonObjectBuilder.list(name: String, values: List<String>) {
        if (values.isNotEmpty()) put(name, JsonArray(values.map(::JsonPrimitive)))
    }

    private fun List<String>.hosts() = map { it.substringBefore('/') }.distinct()

    private fun read(service: SearchService, answer: JsonElement): List<SearchHit> {
        val results = if (service == SearchService.BRAVE) answer.at("web", "results") else answer.at("results")
        // Brave leaves "web" out when nothing matches; for the others the list is always there.
        val list = results.arr ?: if (service == SearchService.BRAVE && answer is JsonObject) return emptyList() else throw ApiException(ApiError(ErrorKind.UNEXPECTED))
        return list.mapNotNull { item ->
            val url = item.at("url").text ?: return@mapNotNull null
            val (texts, date) = when (service) {
                SearchService.EXA -> item.at("highlights").texts() to item.at("publishedDate").text
                SearchService.BRAVE -> (listOfNotNull(item.at("description").text) + item.at("extra_snippets").texts()) to (item.at("page_age").text ?: item.at("age").text)
                SearchService.TAVILY -> listOfNotNull(item.at("content").text) to item.at("published_date").text
                else -> item.at("excerpts").texts() to item.at("publish_date").text
            }
            SearchHit(item.at("title").text?.trim()?.ifEmpty { null } ?: url, url, texts.joinToString("\n").trim(), date)
        }
    }

    private fun JsonElement?.texts(): List<String> = arr.orEmpty().mapNotNull { it.text }

    /** The tool's answer is JSON inside a text, inside JSON-RPC, inside one server-sent event. */
    private fun fromMcp(body: String): JsonElement? {
        val reply = parseJson(body) ?: Buffer().writeUtf8(body).sseEvents().mapNotNull { parseJson(it.data) }.firstOrNull { it.at("result") != null || it.at("error") != null }
        reply.at("error")?.let { throw ApiException(ApiError(ErrorKind.OVERLOADED, it.at("message").text.orEmpty().take(300))) }
        val result = reply.at("result")
        val texts = result.at("content").arr.orEmpty().mapNotNull { it.at("text").text }
        if (result.at("isError").flag == true) throw ApiException(ApiError(ErrorKind.OVERLOADED, texts.firstOrNull().orEmpty().take(300)))
        return result.at("structuredContent")?.takeIf { it.at("results") != null } ?: texts.firstNotNullOfOrNull { parseJson(it) }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
