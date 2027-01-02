package com.opdcode.connect

import com.opdapk.core.connect.Connected
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.DriveFile
import com.opdapk.core.connect.GhRules
import com.opdapk.core.connect.GhVerdict
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ExtraTools
import com.opdcode.engine.agent.ToolOutcome
import com.opdcode.engine.agent.ToolRunner
import com.opdcode.engine.agent.Tools.flag
import com.opdcode.engine.agent.Tools.schema
import com.opdcode.engine.agent.Tools.text
import com.opdcode.engine.agent.Tools.texts
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolSpec
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * GitHub and Google Drive for the model, as far as the person has connected them. Looking around on
 * GitHub needs no question; every change there, every save to Drive and the first look into Drive does,
 * unless [allowed] says that the person allows everything. It is read at every call, so the setting counts at once.
 */
class ConnectTools(
    private val connections: Connections, private val cloud: Cloud, private val projectId: String, private val asker: Asker, private val cache: File, connected: Connected,
    private val allowed: () -> Boolean,
) : ExtraTools {
    private val github = connected.account(Service.GITHUB) != null
    private val drive = connected.account(Service.DRIVE) != null
    private var mayLook = false

    /** What a search showed, so that a later call can name a file by its id alone. */
    private val found = HashMap<String, DriveFile>()

    /** The branch of a thread, which pushes there and can ask for its changes to be taken over. */
    private val own = cloud.thread(projectId)?.branch

    private val asks = if (allowed()) "" else "The person is asked first. "

    override val specs: List<ToolSpec> = buildList {
        if (github && connections.gh != null) add(
            ToolSpec(
                "gh",
                "Run GitHub's command line tool (GitHub CLI) as the person: repositories, issues, pull requests, releases, workflow runs, search, and gh api for the rest. " +
                    "There is no git and no local repository, so name the repository with -R owner/name, and give texts with --body instead of files. " +
                    (if (allowed()) "" else "Commands that change something are shown to the person first. ") + "To send the project's files use github_push.",
                schema("arguments" to texts("The arguments after gh, each as its own item, such as [\"issue\", \"list\", \"-R\", \"owner/name\"]"), required = listOf("arguments")),
            ),
        )
        if (github) add(
            ToolSpec(
                "github_push",
                "Commit all files of this project to a GitHub repository. Only what changed is sent; other files in the repository stay. " + asks +
                    "Leave repository out to use the one this project went to before.",
                schema(
                    *listOfNotNull(
                        "repository" to text("owner/name of an existing repository, or only a name to make a new private one"),
                        "branch" to text("The branch; made when it does not exist. ${if (own == null) "The repository's first branch" else "This thread's branch, $own,"} when left out"),
                        "message" to text("The commit message"),
                        if (own == null) null else "pull_request" to flag("True to open a pull request for the branch as well"),
                    ).toTypedArray(),
                    required = listOf("message"),
                ),
            ),
        )
        if (drive) {
            add(ToolSpec("drive_find", "Search the person's Google Drive by name and text. Returns names and ids, the newest first.", schema("words" to text("Words to look for; empty lists what is at the top"), required = listOf("words"))))
            add(
                ToolSpec(
                    "drive_import",
                    "Copy a file from Google Drive into the project. Google Docs arrive as Markdown, Sheets as CSV, Slides as PDF.",
                    schema("id" to text("The id drive_find gave"), "path" to text("Where to put it, such as assets/logo.png"), required = listOf("id", "path")),
                ),
            )
            add(ToolSpec("drive_save", "Save a file of the project, or the whole project as a zip, to the person's Google Drive. $asks".trim(), schema("path" to text("Project path; leave out for the whole project"))))
        }
    }

    override suspend fun run(name: String, arguments: JsonObject): ToolOutcome? {
        if (specs.none { it.name == name }) return null
        return try {
            when (name) {
                "gh" -> gh(arguments)
                "github_push" -> push(arguments)
                "drive_find" -> find(arguments["words"].text.orEmpty())
                "drive_import" -> import(arguments)
                else -> save(arguments)
            }
        } catch (e: ServiceException) {
            ToolOutcome(e.message, true, ToolRunner.summaryOf(name, arguments, failed = true))
        }
    }

    private fun done(name: String, arguments: JsonObject, text: String, changed: Boolean = false) = ToolOutcome(text, false, ToolRunner.summaryOf(name, arguments), changed)

    /** Null when the person agreed, or what to tell the model instead. */
    private suspend fun refusal(name: String, question: String): ToolOutcome? {
        if (allowed()) return null
        val answer = asker.ask(question, listOf(YES, NO))
        if (answer == YES) return null
        val said = if (answer == NO) "The person did not allow this." else "The person did not allow this and said: $answer"
        return ToolOutcome("$said Do not try it another way.", true, "Not allowed: $name")
    }

    private suspend fun gh(arguments: JsonObject): ToolOutcome {
        val tool = connections.gh ?: throw FileRuleException("This phone cannot run gh.")
        val words = arguments["arguments"].arr?.mapNotNull { it.text }.orEmpty().let { if (it.firstOrNull() == "gh") it.drop(1) else it }
        when (val verdict = GhRules.verdict(words)) {
            is GhVerdict.Refused -> return ToolOutcome("Not run. ${verdict.reason}", true, ToolRunner.summaryOf("gh", arguments, failed = true))
            GhVerdict.Writes -> refusal("gh ${words.take(2).joinToString(" ")}", "Run this on GitHub as you?\n\n${shown("gh ${words.joinToString(" ", transform = ::quoted)}")}")?.let { return it }
            GhVerdict.Reads -> Unit
        }
        val token = connections.fresh(Service.GITHUB).secret("token")
        // An empty folder, so that no command finds a file or a repository it was not given.
        val folder = File(cache, "connect/${UUID.randomUUID()}")
        val result = try {
            withContext(Dispatchers.IO) { folder.mkdirs() }
            tool.run(words, token, folder)
        } finally {
            folder.deleteRecursively()
        }
        val output = listOf(result.output, result.problems).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        val text = if (output.length <= OUTPUT_LIMIT) output else output.take(OUTPUT_LIMIT) + "\n[… ${output.length - OUTPUT_LIMIT} characters left out. Ask for less with --limit, --json or --jq.]"
        return ToolOutcome(text.ifEmpty { if (result.worked) "Done, without any output." else "It failed without a reason (${result.code})." }, !result.worked, ToolRunner.summaryOf("gh", arguments, failed = !result.worked))
    }

    /** Says how much is missing, so that nobody agrees to an end they did not see without knowing. */
    private fun shown(command: String): String = if (command.length <= COMMAND_LIMIT) command else "${command.take(COMMAND_LIMIT)}\n[… and ${command.length - COMMAND_LIMIT} more characters]"

    private fun quoted(word: String): String = if (word.isNotEmpty() && word.all { it.isLetterOrDigit() || it in "-_./=:@#" }) word else "\"" + word.replace("\"", "\\\"") + "\""

    private suspend fun push(arguments: JsonObject): ToolOutcome {
        val known = withContext(Dispatchers.IO) { cloud.links(projectId).github }
        val named = arguments["repository"].text?.trim()?.removePrefix("https://github.com/")?.removeSuffix(".git").orEmpty()
        val repository = named.ifEmpty { known?.repository ?: throw FileRuleException("This project went to no repository yet. Name one.") }
        val create = '/' !in repository
        val branch = arguments["branch"].text?.trim().orEmpty().ifEmpty { known?.branch.orEmpty().takeIf { named.isEmpty() || named == known?.repository }.orEmpty() }
        val request = own != null && arguments["pull_request"].flag == true
        val where = (if (create) "a new private repository called $repository" else repository) + (if (branch.isEmpty()) "" else ", branch $branch") + if (request) ", and open a pull request" else ""
        refusal("github_push", "Push this project's files to $where?")?.let { return it }
        val outcome = cloud.push(projectId, PushPlan(repository, create, private = true, branch, arguments["message"].text.orEmpty(), pullRequest = request))
        return done("github_push", arguments, "${outcome.text} ${outcome.link.orEmpty()}".trim())
    }

    private suspend fun look(what: String): ToolOutcome? {
        if (mayLook) return null
        return refusal("Google Drive", "May the model look into your Google Drive? It wants to $what. What it reads goes to the model's provider.").also { mayLook = it == null && !allowed() }
    }

    private suspend fun find(words: String): ToolOutcome {
        val arguments = JsonObject(mapOf("words" to JsonPrimitive(words)))
        look(if (words.isBlank()) "see what is there" else "search for “${words.take(80)}”")?.let { return it }
        val page = connections.drive.list(words)
        page.files.forEach { found[it.id] = it }
        val lines = page.files.joinToString("\n") { file ->
            val about = listOfNotNull(if (file.isFolder) "folder" else file.mime, file.size?.let { "$it bytes" }, file.changed?.take(10)).joinToString(", ")
            "${file.name} ($about) id ${file.id}"
        }
        return done("drive_find", arguments, lines.ifEmpty { "Nothing matches." } + if (page.next != null) "\nThere is more. Use more exact words." else "")
    }

    private suspend fun import(arguments: JsonObject): ToolOutcome {
        val id = arguments["id"].text?.trim()?.takeIf { it.isNotEmpty() } ?: throw FileRuleException("The call needs \"id\".")
        val path = arguments["path"].text?.takeIf { it.isNotBlank() } ?: throw FileRuleException("The call needs \"path\".")
        look("open a file")?.let { return it }
        val file = found[id] ?: connections.drive.file(id)
        if (file.isFolder) throw FileRuleException("${file.name} is a folder. Pick a file.")
        return done("drive_import", arguments, cloud.bringInto(projectId, file, path).text, changed = true)
    }

    private suspend fun save(arguments: JsonObject): ToolOutcome {
        val path = arguments["path"].text?.trim().orEmpty()
        refusal("drive_save", if (path.isEmpty()) "Save this project as a zip to your Google Drive?" else "Save $path to your Google Drive?")?.let { return it }
        val outcome = if (path.isEmpty()) cloud.saveToDrive(projectId) else cloud.saveToDrive(projectId, path)
        return done("drive_save", arguments, "${outcome.text} ${outcome.link.orEmpty()}".trim())
    }

    private companion object {
        const val YES = "Allow"
        const val NO = "Don't allow"
        const val OUTPUT_LIMIT = 24_000
        const val COMMAND_LIMIT = 4_000
    }
}
