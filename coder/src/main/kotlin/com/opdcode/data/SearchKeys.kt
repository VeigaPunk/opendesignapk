package com.opdcode.data

import com.opdcode.engine.protocol.url
import com.opdcode.engine.search.SearchRoute
import com.opdcode.engine.search.SearchService
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer

/** A key that is only for searching, in its sealed form, with the last characters to tell it by. */
@Serializable
data class SearchKey(val sealed: String, val hint: String)

/** The keys of the search services, and from them and the pass in [ring] the ways to search right now. */
class SearchKeys(folder: File, private val cipher: SecretCipher, private val ring: KeyRing) {
    private val file = JsonFile(File(folder, "search-keys.json"), MapSerializer(SearchService.serializer(), SearchKey.serializer())) { emptyMap() }
    private val state = MutableStateFlow(file.read())

    val keys: StateFlow<Map<SearchService, SearchKey>> = state.asStateFlow()

    /** An empty [secret] removes the key. Returns what is wrong with it, or null when it is saved. */
    @Synchronized
    fun save(service: SearchService, secret: String): String? {
        val typed = secret.trim()
        if (typed.any { it.code !in 0x21..0x7E }) return "A key has no spaces or special characters. Copy it again from ${service.label}."
        val next = if (typed.isEmpty()) state.value - service else state.value + (service to SearchKey(cipher.encrypt(typed), if (typed.length >= 12) typed.takeLast(4) else ""))
        file.write(next)
        state.value = next
        return null
    }

    /** True when [service] has what it needs, as far as can be told without opening a key. */
    fun has(service: SearchService): Boolean = when (service) {
        SearchService.OMP_PASS -> passes().isNotEmpty()
        SearchService.FREE, SearchService.EXA_FREE -> true
        else -> service in state.value
    }

    /** Every way to search, best first; only those of [chosen] when the person picked one. */
    fun routes(chosen: SearchService?): List<SearchRoute> = SearchService.entries.filter { chosen == null || it == chosen }.flatMap { service ->
        when (service) {
            SearchService.OMP_PASS -> passes().mapNotNull { key ->
                (ring.open(key.id) as? OpenedKey.Ready)?.target?.let { SearchRoute(service, it.url("search").toString(), it.secret) }
            }
            SearchService.FREE, SearchService.EXA_FREE -> listOf(SearchRoute(service))
            else -> listOfNotNull(state.value[service]?.let { cipher.decrypt(it.sealed) }?.let { SearchRoute(service, secret = it) })
        }
    }

    private fun passes(): List<ApiKey> = ring.keys.value.filter { it.enabled && it.presetId == PASS && it.sealed != null }

    private companion object {
        const val PASS = "omp-pass"
    }
}
