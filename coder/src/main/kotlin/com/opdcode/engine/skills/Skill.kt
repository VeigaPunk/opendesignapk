package com.opdcode.engine.skills

import kotlinx.serialization.Serializable

/** Instructions for one kind of work, kept on the phone. The person calls it with /[name], or the model picks it by its [description]. */
@Serializable
data class Skill(
    val name: String,
    val description: String,
    val instructions: String,
    /** Further texts the instructions refer to, by path. */
    val files: Map<String, String> = emptyMap(),
    /** The public repository it came from, such as anthropics/skills, or null for one of the person's own. */
    val source: String? = null,
    /** The model may pick it without being told. */
    val automatic: Boolean = true,
) {
    /** What is wrong with it, in words for the person, or null. */
    fun problem(): String? = when {
        name.isEmpty() || name != cleanName(name) -> "A name has only letters, digits and hyphens, such as landing-page."
        automatic && description.isBlank() -> "Say when to use it, so that the model knows when to pick it."
        instructions.isBlank() -> "Write what the model should do."
        instructions.length + files.values.sumOf { it.length } > MOST_TEXT -> "This is too long. A skill holds up to ${MOST_TEXT / 1_000}K characters."
        else -> null
    }

    companion object {
        const val MOST_TEXT = 500_000
        private const val LONGEST_NAME = 48

        /** "Landing Page!" → "landing-page". */
        fun cleanName(typed: String): String =
            typed.trim().lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").replace(Regex("-{2,}"), "-").trim('-').take(LONGEST_NAME).trimEnd('-')
    }
}

/** The common file format of skills: a few "name: value" lines between two lines of ---, then the instructions. */
object SkillFile {
    /** Null when [text] does not start with such lines. */
    fun parse(text: String): Skill? {
        val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").trimStart().split('\n')
        if (lines.first().trimEnd() != "---") return null
        val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" } + 1
        if (end == 0) return null
        val fields = fields(lines.subList(1, end))
        return Skill(
            name = Skill.cleanName(fields["name"].orEmpty()), description = fields["description"].orEmpty(),
            instructions = lines.drop(end + 1).joinToString("\n").trim(),
            automatic = fields["disable-model-invocation"]?.lowercase() != "true",
        )
    }

    fun write(skill: Skill): String = buildString {
        appendLine("---")
        appendLine("name: ${skill.name}")
        // Quoted, because a description often has a colon in it.
        appendLine("description: \"" + skill.description.replace(Regex("\\s+"), " ").trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        if (!skill.automatic) appendLine("disable-model-invocation: true")
        appendLine("---")
        appendLine()
        appendLine(skill.instructions)
    }

    /** As much YAML as these files use: one line, quoted, or going on over indented lines. */
    private fun fields(lines: List<String>): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        var at = 0
        while (at < lines.size) {
            val match = FIELD.find(lines[at++]) ?: continue
            val first = match.groupValues[2].trim()
            val more = mutableListOf<String>()
            while (at < lines.size && (lines[at].isBlank() || lines[at].startsWith(" ") || lines[at].startsWith("\t"))) more += lines[at++].trim()
            val block = first.matches(BLOCK)
            val value = (if (block) more else listOf(first) + more).joinToString(if (first.startsWith("|")) "\n" else " ").trim()
            found[match.groupValues[1].lowercase()] = if (block) value else unquoted(value)
        }
        return found
    }

    private fun unquoted(value: String): String = when {
        value.length >= 2 && value.startsWith('"') && value.endsWith('"') -> value.substring(1, value.length - 1).replace(ESCAPED) { if (it.groupValues[1] == "n") "\n" else it.groupValues[1] }
        value.length >= 2 && value.startsWith('\'') && value.endsWith('\'') -> value.substring(1, value.length - 1).replace("''", "'")
        else -> value
    }

    private val FIELD = Regex("""^([A-Za-z][\w-]*):(?:\s+(.*))?$""")
    private val BLOCK = Regex("""[|>][+-]?\d?""")
    private val ESCAPED = Regex("""\\(.)""")
}
