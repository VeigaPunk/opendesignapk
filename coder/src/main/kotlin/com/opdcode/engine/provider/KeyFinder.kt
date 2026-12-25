package com.opdcode.engine.provider

/** A key found in pasted text. [presetId] is null when nothing says whose it is. */
data class FoundKey(val presetId: String?, val secret: String) {
    // A key must never end up in a log by way of a string template.
    override fun toString(): String = "FoundKey($presetId)"
}

/**
 * Recognises provider keys in whatever the person copied: one key, an `.env` file, a shell line or JSON.
 * Many providers start their keys with a name of their own; the others are told apart by the variable
 * they are assigned to.
 */
object KeyFinder {
    private val ASSIGNMENT = Regex("""["']?([A-Za-z][A-Za-z0-9_]{2,60})["']?\s*[:=]\s*["']?([\x21\x23-\x26\x28-\x2B\x2D-\x3A\x3C-\x7E]{12,400})""")
    private val TOKEN = Regex("""[A-Za-z0-9][A-Za-z0-9._\-]{11,399}""")
    private val WHOLE = Regex("""[\x21-\x7E]{12,400}""")

    private val byPrefix: List<Pair<String, String>> =
        Presets.all.flatMap { preset -> preset.keyPrefixes.map { it to preset.id } }.sortedByDescending { it.first.length }
    private val byVariable: Map<String, String> =
        Presets.all.flatMap { preset -> preset.envNames.map { it to preset.id } }.toMap()

    fun find(text: String): List<FoundKey> {
        val pasted = text.take(20_000)
        val named = ASSIGNMENT.findAll(pasted).mapNotNull { match ->
            val (name, value) = match.destructured
            val preset = presetOf(value) ?: byVariable[name.uppercase()] ?: return@mapNotNull null
            FoundKey(preset, value)
        }
        val known = TOKEN.findAll(pasted).mapNotNull { match -> presetOf(match.value)?.let { FoundKey(it, match.value) } }
        val found = (named + known).distinctBy { it.secret }.toList()
        val whole = pasted.trim()
        return found.ifEmpty { if (WHOLE.matches(whole) && "://" !in whole) listOf(FoundKey(null, whole)) else emptyList() }
    }

    /** The provider whose keys look like [secret], or null when several providers use the same form. */
    fun presetOf(secret: String): String? =
        byPrefix.firstOrNull { (prefix, _) -> secret.startsWith(prefix) && secret.length > prefix.length + 8 }?.second
            ?: "openai".takeIf { secret.startsWith("sk-") && "T3BlbkFJ" in secret }
}
