package com.opdcode.engine.net

/**
 * Removes keys from text that will be shown or stored. Providers do echo parts of a rejected key in
 * their error messages, and a project's chat file is exported in no other protected form.
 */
object Redactor {
    private const val MASK = "[key hidden]"
    private const val LONGEST_MESSAGE = 400

    private val KEY_SHAPES = listOf(
        Regex("""\b(?:sk|pk|rk|gsk|xai|nvapi|hf|vck|key|tgp)[-_][A-Za-z0-9_\-*.]{8,}"""),
        Regex("""\b(?:gh[opsur]|github_pat)_[A-Za-z0-9_]{10,}"""),
        Regex("""\b(?:ya29\.|GOCSPX-)[A-Za-z0-9_\-]{10,}"""),
        Regex("""\bAIza[A-Za-z0-9_\-*]{10,}"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9_\-.=+/]{8,}"""),
    )

    fun clean(text: String, secret: String = ""): String {
        var out = text
        if (secret.length >= 6) out = out.replace(secret, MASK)
        KEY_SHAPES.forEach { out = it.replace(out, MASK) }
        return out.trim().let { if (it.length > LONGEST_MESSAGE) it.take(LONGEST_MESSAGE) + "…" else it }
    }
}
