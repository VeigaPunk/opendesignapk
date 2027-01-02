package com.opdcode.engine.skills

/** Skills called by name at the start of a message: "/landing-page for my bakery". Several can follow each other. */
object SlashCommands {
    class Called(val skills: List<Skill>, val rest: String)

    private val COMMAND = Regex("""^/(\S+)(?:\s+|$)""")

    /** A word after a slash that is no skill is part of the message, as in "/about needs a photo". */
    fun read(text: String, skills: List<Skill>): Called {
        val called = mutableListOf<Skill>()
        var rest = text.trim()
        while (true) {
            val match = COMMAND.find(rest) ?: break
            val skill = skills.firstOrNull { it.name.equals(match.groupValues[1], ignoreCase = true) } ?: break
            if (skill !in called) called += skill
            rest = rest.substring(match.value.length)
        }
        return Called(called, rest.trim())
    }

    /** What is typed of a command that is not finished yet, without its slash; null when no command is being typed. */
    fun typing(text: String, skills: List<Skill>): String? {
        val last = text.trimStart().substringAfterLast(' ').substringAfterLast('\n')
        if (!last.startsWith("/")) return null
        return last.drop(1).takeIf { read(text.dropLast(last.length), skills).rest.isEmpty() }
    }

    /** Skills for what is typed so far: names that start with it, then names that hold it, then descriptions. */
    fun matches(typed: String, skills: List<Skill>): List<Skill> {
        val word = typed.lowercase()
        return skills.mapNotNull { skill ->
            val rank = when {
                skill.name.startsWith(word) -> 0
                word in skill.name -> 1
                word.length > 2 && word in skill.description.lowercase() -> 2
                else -> return@mapNotNull null
            }
            rank to skill
        }.sortedBy { it.first }.map { it.second }
    }

    /** [text] with the unfinished command replaced by [skill], ready to go on writing. */
    fun complete(text: String, skill: Skill): String = text.dropLast(text.length - text.lastIndexOf('/')) + "/${skill.name} "

    /** What goes to the model beside the person's own words, or "" when no skill was called. */
    fun forModel(called: Called): String = called.skills.joinToString("\n\n") { skill ->
        "[The person called the skill ${skill.name} for this request. Follow it; what the person says themselves comes first.]\n" + SkillTool.shown(skill, called.rest)
    }
}
