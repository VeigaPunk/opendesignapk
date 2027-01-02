package com.opdapk.core.connect

import java.io.File

/** What GitHub's own command line tool said. */
class GhResult(val code: Int, val output: String, val problems: String) {
    val worked: Boolean get() = code == 0
}

/** A sign-in the tool made. [hosts] is its own file about it, kept only when it can renew the sign-in. */
class GhLogin(val token: String, val hosts: String?, val expiresAt: Long?)

/** GitHub's command line tool, on a phone that can run it. */
interface GhTool {
    /** Signs in with GitHub CLI's own app: [show] gets the code to type and the page to type it on. */
    suspend fun signIn(show: suspend (code: String, page: String) -> Unit): GhLogin

    /** Renews a sign-in that runs out. */
    suspend fun renew(hosts: String): GhLogin

    /** Runs one command in [folder], without a shell. */
    suspend fun run(arguments: List<String>, token: String, folder: File): GhResult
}

/** What a command of the tool would do, decided before it runs. */
sealed interface GhVerdict {
    /** Only looks. */
    data object Reads : GhVerdict

    /** Changes something on GitHub, so the person has to agree. */
    data object Writes : GhVerdict

    class Refused(val reason: String) : GhVerdict
}

/** Sorts the commands a model wants to run. What is not listed here is refused; `gh api` reaches the rest. */
object GhRules {
    private val READS = mapOf(
        "repo" to setOf("view", "list"),
        "issue" to setOf("view", "list", "status"),
        "pr" to setOf("view", "list", "status", "diff", "checks"),
        "release" to setOf("view", "list"),
        "run" to setOf("view", "list"),
        "workflow" to setOf("view", "list"),
        "gist" to setOf("view", "list"),
        "label" to setOf("list"),
        "variable" to setOf("get", "list"),
        "cache" to setOf("list"),
        "ruleset" to setOf("view", "list", "check"),
        "org" to setOf("list"),
        "search" to setOf("code", "commits", "issues", "prs", "repos"),
    )
    private val WRITES = mapOf(
        "repo" to setOf("create", "edit", "rename", "archive", "unarchive", "delete"),
        "issue" to setOf("create", "edit", "comment", "close", "reopen", "lock", "unlock", "pin", "unpin", "transfer", "delete"),
        "pr" to setOf("create", "edit", "comment", "review", "ready", "merge", "close", "reopen", "lock", "unlock", "update-branch", "revert"),
        "release" to setOf("create", "edit", "delete", "delete-asset"),
        "run" to setOf("rerun", "cancel", "delete"),
        "workflow" to setOf("run", "enable", "disable"),
        "gist" to setOf("rename", "delete"),
        "label" to setOf("create", "edit", "clone", "delete"),
        "variable" to setOf("set", "delete"),
        "cache" to setOf("delete"),
    )

    /** Why the commands people know best are missing. */
    private val REASONS = mapOf(
        "auth" to "The sign-in belongs to the person and is changed in the app's settings.",
        "secret" to "Secrets are not for a model to handle.",
        "ssh-key" to "Keys to the account are not for a model to change.",
        "gpg-key" to "Keys to the account are not for a model to change.",
        "extension" to "Extensions are programs of others, which a phone does not run.",
        "copilot" to "Another agent is not started from here.",
    )
    private val NEEDS_GIT = setOf("repo clone", "repo sync", "repo fork", "pr checkout", "pr co", "issue develop", "gist clone", "gist create", "gist edit", "release download", "release upload", "run download")

    /** Settings that make the tool read or write files, or start another program. */
    private val FILES = setOf(
        "--body-file", "--notes-file", "--input", "--source", "--clone", "--dir", "--output", "--recover", "--from-file", "--env-file", "--attach", "--editor", "--template-file",
    )

    /** Settings of `gh api` that make it send something. */
    private val SENDS = listOf("-f", "-F", "--raw-field", "--field")
    private val SHORT_AND_VALUE = Regex("-[A-Za-z]\\S+")
    private val ADDRESS = Regex("[A-Za-z][A-Za-z0-9+.-]*://.*")

    fun verdict(arguments: List<String>): GhVerdict {
        val command = arguments.firstOrNull().orEmpty()
        val second = arguments.getOrNull(1).orEmpty()
        val rest = arguments.drop(1)
        fun has(setting: String) = arguments.any { it == setting || it.startsWith("$setting=") }
        return when {
            command.isEmpty() -> GhVerdict.Refused("Name a command, such as repo view.")
            arguments.size > 80 || arguments.any { '\u0000' in it } -> GhVerdict.Refused("That is not a command the tool understands.")
            command == "--version" && rest.isEmpty() -> GhVerdict.Reads
            command.startsWith("-") -> GhVerdict.Refused("Start with the command, and put settings such as -R after it.")
            command in REASONS -> GhVerdict.Refused(REASONS.getValue(command))
            "$command $second" in NEEDS_GIT -> GhVerdict.Refused("This needs git or files of this phone, which the tool does not get here. Use the app's own tools to bring files in or push them.")
            has("--hostname") -> GhVerdict.Refused("Only github.com is connected.")
            has("--web") -> GhVerdict.Refused("There is no browser here. Leave --web out.")
            FILES.any(::has) -> GhVerdict.Refused("The tool gets no files here. Give texts directly, for example with --body.")
            command == "api" -> api(rest)
            command !in READS -> GhVerdict.Refused("gh $command is not available here. gh api reaches everything GitHub offers.")
            "--help" in arguments || rest.isEmpty() -> GhVerdict.Reads
            // -F is a file everywhere but in gh api, and several short settings in one word could hide it.
            arguments.any { it == "-F" || (SHORT_AND_VALUE.matches(it) && 'F' in it) } -> GhVerdict.Refused("The tool gets no files here. Write settings out in full, and texts with --body.")
            arguments.any { path(it) || path(it.substringAfter('=', "")) } -> GhVerdict.Refused("The tool gets no files here.")
            asksForToken(rest) -> TOKEN
            second in READS.getValue(command) -> GhVerdict.Reads
            second in WRITES[command].orEmpty() -> GhVerdict.Writes
            else -> GhVerdict.Refused("gh $command $second is not available here. gh api reaches everything GitHub offers.")
        }
    }

    private fun api(arguments: List<String>): GhVerdict {
        if (arguments.any { ADDRESS.matches(it) && !it.startsWith("https://api.github.com/") }) return GhVerdict.Refused("Only GitHub's own interface can be asked.")
        // key=@file reads a file, also when it stands right behind the setting.
        if (arguments.any { it.startsWith("@") || "=@" in it }) return GhVerdict.Refused("The tool gets no files here. Give the value directly.")
        if (asksForToken(arguments)) return TOKEN
        if (arguments.any { SHORT_AND_VALUE.matches(it) && it[1] !in "XfFHq" }) return GhVerdict.Refused("Write each setting on its own.")
        val methods = arguments.mapIndexedNotNull { at, argument ->
            when {
                argument == "-X" || argument == "--method" -> arguments.getOrNull(at + 1).orEmpty()
                argument.startsWith("--method=") -> argument.substringAfter('=')
                argument.startsWith("-X") -> argument.removePrefix("-X").removePrefix("=")
                else -> null
            }
        }
        val sends = arguments.any { argument -> SENDS.any { argument == it || argument.startsWith("$it=") || (it.length == 2 && argument.startsWith(it)) } }
        val gets = methods.all { it.uppercase() in setOf("GET", "HEAD") }
        return if (gets && !sends) GhVerdict.Reads else GhVerdict.Writes
    }

    private fun path(text: String): Boolean = (text.startsWith("/") || text.startsWith("~") || "../" in text) && text.none(Char::isWhitespace)

    /** The filter language can read the environment, and the sign-in travels there. */
    private fun asksForToken(arguments: List<String>): Boolean = arguments.indices.any { at ->
        val argument = arguments[at]
        val filter = when {
            argument == "-q" || argument == "--jq" -> arguments.getOrNull(at + 1).orEmpty()
            argument.startsWith("-q") -> argument.drop(2)
            argument.startsWith("--jq=") -> argument.substringAfter('=')
            else -> ""
        }
        ENVIRONMENT.containsMatchIn(filter)
    }

    private val ENVIRONMENT = Regex("\\benv\\b|\\\$\\s*ENV")
    private val TOKEN = GhVerdict.Refused("The filter cannot read the environment.")
}
