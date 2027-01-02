package com.opdcode.engine.skills

import com.opdcode.engine.agent.ExtraTools
import com.opdcode.engine.agent.ToolOutcome
import com.opdcode.engine.agent.ToolRunner
import com.opdcode.engine.agent.Tools.schema
import com.opdcode.engine.agent.Tools.text
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolSpec
import kotlinx.serialization.json.JsonObject

/** Shows the model what each skill is for, so that it can pick one that fits what the person means, and hands over its text. */
class SkillTool(private val skills: List<Skill>) : ExtraTools {
    override val specs: List<ToolSpec> = if (skills.none { it.automatic || it.files.isNotEmpty() }) emptyList() else listOf(
        ToolSpec(
            NAME,
            "Get the instructions of a skill the person keeps on this phone. Before you start on a request, compare what the person wants, in whatever words or " +
                "language, with what each skill is for. When one fits, call this first and follow it; the person does not have to name it. When none fits, go on " +
                "without. With \"file\" it returns a further file of a skill." + list(),
            schema("name" to text("The skill's name"), "file" to text("One of the skill's files, when its instructions refer to it"), required = listOf("name")),
        ),
    )

    private fun list(): String {
        val open = skills.filter { it.automatic }
        if (open.isEmpty()) return ""
        // Every request carries this list, so many skills get fewer words each.
        val room = (LIST_ROOM / open.size).coerceIn(80, 1_000)
        return "\nSkills:\n" + open.joinToString("\n") { skill ->
            val about = skill.description.replace(Regex("\\s+"), " ").trim()
            "- ${skill.name}: " + if (about.length <= room) about else about.take(room) + "…"
        }
    }

    override suspend fun run(name: String, arguments: JsonObject): ToolOutcome? {
        if (name != NAME || specs.isEmpty()) return null
        val asked = arguments["name"].text.orEmpty().trim().removePrefix("/")
        val skill = skills.firstOrNull { it.name.equals(asked, ignoreCase = true) }
            ?: throw FileRuleException("There is no skill \"$asked\". The skills are: ${skills.filter { it.automatic }.joinToString { it.name }}.")
        val path = arguments["file"].text?.trim()?.removePrefix("./")?.takeIf { it.isNotEmpty() && !it.equals(MAIN, ignoreCase = true) }
        val text = if (path == null) shown(skill, "") else {
            val content = skill.files[path] ?: throw FileRuleException("The skill ${skill.name} has no file $path. " + if (skill.files.isEmpty()) "It has only its instructions." else "It has: ${skill.files.keys.joinToString()}.")
            if (content.length <= FILE_ROOM) content else content.take(FILE_ROOM) + "\n[The rest, ${content.length - FILE_ROOM} characters, does not fit.]"
        }
        return ToolOutcome(text, false, ToolRunner.summaryOf(NAME, arguments))
    }

    companion object {
        const val NAME = "use_skill"
        const val MAIN = "SKILL.md"
        private const val LIST_ROOM = 16_000
        private const val FILE_ROOM = 60_000

        /** The skill as the model reads it. [request] takes the place of \$ARGUMENTS, which some skills use. */
        internal fun shown(skill: Skill, request: String): String = buildString {
            appendLine("<skill name=\"${skill.name}\">")
            appendLine(skill.instructions.replace("\$ARGUMENTS", request))
            appendLine("</skill>")
            append("If it was written for a desktop tool, adapt it to the tools you have here: there is no shell, and a .py or .js file runs with run_code once it is in the project. Leave out steps that cannot be done here, and say so.")
            if (skill.files.isNotEmpty()) append("\nIts further files, which $NAME returns: ${skill.files.keys.joinToString()}")
        }
    }
}
