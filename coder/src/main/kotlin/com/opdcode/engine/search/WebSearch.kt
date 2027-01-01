package com.opdcode.engine.search

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withTimeoutOrNull

/** A service that could not answer, and why. */
class SearchProblem(val service: SearchService, val error: ApiError) {
    val reason: String
        get() {
            val why = when (error.kind) {
                ErrorKind.KEY_REJECTED -> "the key was rejected"
                ErrorKind.FORBIDDEN -> "this key may not search"
                ErrorKind.BILLING -> "the plan or its credit is used up"
                ErrorKind.RATE_LIMITED -> "too many searches for now"
                ErrorKind.OFFLINE -> "there is no connection to it"
                ErrorKind.TIMEOUT -> "it took too long"
                ErrorKind.NOT_FOUND -> "there is no search at its address"
                ErrorKind.OVERLOADED, ErrorKind.BROKEN_STREAM -> "it had a problem"
                else -> if (error.status in PLAN_LIMITS) "the plan or its credit is used up" else "it did not accept the search"
            }
            return why + if (error.detail.isBlank()) "" else " (${error.detail.take(200)})"
        }

    override fun toString(): String = "${service.label}: $reason"

    internal companion object {
        /** Tavily's own numbers for a used-up plan. */
        val PLAN_LIMITS = setOf(432, 433)
    }
}

/** What one search brought. [problems] are the services that were asked first and could not answer. */
class SearchAnswer(val service: SearchService, val hits: List<SearchHit>, val problems: List<SearchProblem> = emptyList())

class SearchFailed(val problems: List<SearchProblem>) : Exception(problems.joinToString("; ").ifEmpty { "No search service is set up." })

/** Searches the web with the first of [routes] that answers. */
class WebSearch(client: ProviderClient, private val now: () -> Long = System::currentTimeMillis, private val routes: () -> List<SearchRoute>) {
    private class Rest(val until: Long, val error: ApiError)

    private val client = SearchClient(client)
    private val resting = ConcurrentHashMap<String, Rest>()

    val ready: Boolean get() = routes().isNotEmpty()

    suspend fun search(query: SearchQuery, count: Int = 8, characters: Int = 24_000): SearchAnswer {
        val all = routes()
        val problems = mutableListOf<SearchProblem>()
        // With nobody else to ask, a service that refused a moment ago is asked again.
        val someoneElse = all.any { restOf(it) == null }
        for (route in all) {
            val rest = restOf(route)
            if (rest != null && someoneElse) {
                problems += SearchProblem(route.service, rest.error)
                continue
            }
            val error = try {
                val hits = withTimeoutOrNull(LONGEST_MILLIS) { client.search(route, query, count, characters) }
                if (hits != null) {
                    resting.remove(route.id)
                    return SearchAnswer(route.service, hits, problems)
                }
                ApiError(ErrorKind.TIMEOUT)
            } catch (e: ApiException) {
                e.error
            }
            problems += SearchProblem(route.service, error)
            restMillis(error)?.let { resting[route.id] = Rest(now() + it, error) }
        }
        throw SearchFailed(problems)
    }

    /** Asks every service again, for example after the person changed something at the provider. */
    fun forgetProblems() = resting.clear()

    private fun restOf(route: SearchRoute): Rest? = resting[route.id]?.takeIf { now() < it.until }

    private val SearchRoute.id: String get() = "$service $address $secret"

    /** A refusal that the next search would only meet again keeps a service out of the way for a while. */
    private fun restMillis(error: ApiError): Long? = when {
        error.kind == ErrorKind.RATE_LIMITED -> error.retryAfterMillis ?: 60_000
        error.kind in REFUSALS || error.status in SearchProblem.PLAN_LIMITS -> error.retryAfterMillis ?: (10 * 60_000)
        else -> null
    }?.coerceIn(1_000, 60 * 60_000)

    private companion object {
        const val LONGEST_MILLIS = 45_000L
        val REFUSALS = setOf(ErrorKind.KEY_REJECTED, ErrorKind.FORBIDDEN, ErrorKind.BILLING, ErrorKind.NOT_FOUND)
    }
}
