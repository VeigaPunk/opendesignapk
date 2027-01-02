package com.opdcode.engine.agent

import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.long
import com.opdcode.engine.net.text
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.engine.preview.Runner
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.ToolSpec
import com.opdcode.engine.protocol.argumentsObject
import com.opdcode.engine.search.SearchTool
import com.opdcode.engine.skills.SkillTool
import java.io.IOException
import kotlinx.serialization.json.JsonObject

/** The page checker the app provides; it needs a real WebView. */
fun interface PreviewChecker {
    suspend fun check(path: String, width: PreviewWidth): PreviewReport
}

enum class PreviewWidth(val dp: Int, val label: String) { PHONE(390, "phone"), TABLET(768, "tablet"), DESKTOP(1280, "desktop") }

data class PreviewReport(
    val title: String = "",
    val errors: List<String> = emptyList(),
    val failedRequests: List<String> = emptyList(),
    /** How far the content sticks out past the right edge, in CSS pixels. */
    val overflowPx: Int = 0,
    val visibleTextLength: Int = 0,
    val elementCount: Int = 0,
    val loaded: Boolean = true,
) {
    val problems: Int
        get() = errors.size + failedRequests.size + (if (overflowPx > 0) 1 else 0) + if (loaded) 0 else 1

    fun describe(path: String, width: PreviewWidth): String = buildString {
        if (!loaded) {
            appendLine("$path did not finish loading at ${width.label} width. A script may be stuck, or this phone may be busy.")
            section("Script errors", errors)
            section("Failed or blocked requests", failedRequests)
            return@buildString
        }
        appendLine("$path at ${width.label} width (${width.dp}px): title \"$title\", $elementCount elements, $visibleTextLength characters of visible text.")
        section("Script errors", errors)
        section("Failed or blocked requests", failedRequests)
        if (overflowPx > 0) appendLine("The content is ${overflowPx}px wider than the screen, so the page scrolls sideways.")
        if (visibleTextLength == 0 && elementCount < 5) appendLine("The page looks empty.")
        if (problems == 0) append("No problems found.")
    }.trim()

    private fun StringBuilder.section(name: String, lines: List<String>) {
        if (lines.isEmpty()) return
        appendLine("$name (${lines.size}):")
        lines.take(12).forEach { appendLine("- $it") }
    }
}

/** Runs a program of the project; like the page checker it needs a real WebView. */
fun interface CodeRunner {
    /** [arguments] is what follows the program's name on a command line. */
    suspend fun run(path: String, input: String, arguments: String): RunReport
}

class RunReport(
    val succeeded: Boolean,
    val output: String,
    val message: String,
    val files: List<MadeFile> = emptyList(),
    val removed: List<String> = emptyList(),
) {
    class MadeFile(val path: String, val content: ByteArray)
}

/** Asks the person and suspends until they answer. */
fun interface Asker {
    suspend fun ask(question: String, choices: List<String>): String
}

data class ToolOutcome(
    val text: String, val failed: Boolean, val summary: String, val changedFiles: Boolean = false,
    /** The thread it started. */
    val thread: String? = null,
    /** What subagents used for it, and what that cost when all of it has a price. */
    val usage: TokenUsage? = null, val costUsd: Double? = null,
)

/** Runs one tool call against a project. A failure is an answer the model can act on, never an exception. */
class ToolRunner(
    private val files: ProjectFiles,
    private val references: Map<String, () -> String?>,
    private val preview: PreviewChecker,
    private val asker: Asker,
    private val runner: CodeRunner,
    private val extra: ExtraTools? = null,
    /** The tools of every project that this model got. */
    private val basic: List<ToolSpec> = Tools.all,
) {
    suspend fun run(call: ToolCall): ToolOutcome {
        val arguments = call.argumentsObject()
            ?: return failed("The arguments were not valid JSON, so nothing was done. Send the call again with a complete JSON object.", "Unreadable request")
        val withheld = Tools.all.any { it.name == call.name } && basic.none { it.name == call.name }
        return try {
            when (if (withheld) "" else call.name) {
                "list_files" -> listFiles()
                "read_file" -> readFile(arguments)
                "write_file" -> writeFile(arguments)
                "edit_file" -> editFile(arguments)
                "delete_file" -> deleteFile(arguments)
                "rename_file" -> renameFile(arguments)
                "search_files" -> searchFiles(arguments)
                "check_preview" -> checkPreview(arguments)
                "run_code" -> runCode(arguments)
                "ask_user" -> askUser(arguments)
                else -> extra?.run(call.name, arguments)
                    ?: failed("There is no tool ${call.name}. Use one of: ${(basic + extra?.specs.orEmpty()).joinToString { it.name }}.", "Unknown tool ${call.name}")
            }
        } catch (e: FileRuleException) {
            failed(e.message.orEmpty(), summaryOf(call.name, arguments, failed = true))
        } catch (e: IOException) {
            failed("The phone could not complete this: ${e.message}", summaryOf(call.name, arguments, failed = true))
        }
    }

    private fun listFiles(): ToolOutcome {
        val own = files.list()
        val text = buildString {
            if (own.isEmpty()) appendLine("The project is empty.") else own.forEach { appendLine("${it.path} (${it.size} bytes)") }
            if (references.isNotEmpty()) appendLine("\nReference files (read-only):\n" + references.keys.joinToString("\n"))
        }
        return ToolOutcome(text.trim(), false, "Looked at the file list")
    }

    private fun readFile(arguments: JsonObject): ToolOutcome {
        val path = arguments.required("path")
        val content = if (path.startsWith("@")) {
            references[path]?.invoke() ?: throw FileRuleException("There is no reference file $path. list_files shows them all.")
        } else {
            files.readText(path)
        }
        val lines = content.split('\n')
        val start = (arguments["start_line"].long ?: 1).coerceIn(1, lines.size.toLong()).toInt() - 1
        val part = StringBuilder()
        var end = start
        while (end < lines.size && part.length + lines[end].length < READ_LIMIT) part.append(lines[end++]).append('\n')
        // A single enormous line still has to make progress.
        if (end == start) part.append(lines[end++].take(READ_LIMIT)).append("… (line cut)\n")
        val more = if (end < lines.size) "\n[Lines ${start + 1}-$end of ${lines.size}. Read on with start_line ${end + 1}.]" else ""
        return ToolOutcome(part.toString().removeSuffix("\n") + more, false, "Read ${path.removePrefix("@")}")
    }

    private fun writeFile(arguments: JsonObject): ToolOutcome {
        val path = projectPath(arguments, "path")
        val content = arguments["content"].text ?: throw FileRuleException("write_file needs content.")
        val existed = files.exists(path)
        files.write(path, content)
        val lines = content.count { it == '\n' } + 1
        return ToolOutcome("${if (existed) "Replaced" else "Created"} $path ($lines lines).", false, summaryOf("write_file", arguments), true)
    }

    private fun editFile(arguments: JsonObject): ToolOutcome {
        val path = projectPath(arguments, "path")
        val content = files.readText(path)
        val old = arguments.required("old_text")
        val new = arguments["new_text"].text.orEmpty()
        // Models write \n; an imported file may use \r\n.
        val windows = "\r\n" in content && "\r\n" !in old
        val needle = if (windows) old.replace("\n", "\r\n") else old
        val first = content.indexOf(needle)
        if (first < 0) {
            throw FileRuleException("old_text was not found in $path, so nothing changed. Read the file and copy the text exactly, including spaces.")
        }
        val matches = generateSequence(first) { content.indexOf(needle, it + 1).takeIf { next -> next >= 0 } }.take(50).count()
        if (matches > 1) {
            throw FileRuleException("old_text appears $matches times in $path, so nothing changed. Include more of the lines around the one you mean.")
        }
        if (needle == new) throw FileRuleException("old_text and new_text are the same, so nothing changed.")
        files.write(path, content.replaceRange(first, first + needle.length, if (windows) new.replace("\n", "\r\n") else new))
        val line = content.substring(0, first).count { it == '\n' } + 1
        return ToolOutcome("Edited $path at line $line.", false, summaryOf("edit_file", arguments), true)
    }

    private fun deleteFile(arguments: JsonObject): ToolOutcome {
        val path = projectPath(arguments, "path")
        files.delete(path)
        return ToolOutcome("Deleted $path.", false, summaryOf("delete_file", arguments), true)
    }

    private fun renameFile(arguments: JsonObject): ToolOutcome {
        val from = projectPath(arguments, "from")
        val to = projectPath(arguments, "to")
        files.rename(from, to)
        return ToolOutcome("Renamed $from to $to.", false, summaryOf("rename_file", arguments), true)
    }

    private fun searchFiles(arguments: JsonObject): ToolOutcome {
        val query = arguments.required("query")
        val hits = mutableListOf<String>()
        files.list().filter { ProjectPath.isText(it.path) }.forEach { entry ->
            files.readText(entry.path).lineSequence().forEachIndexed { index, line ->
                if (hits.size <= SEARCH_LIMIT && line.contains(query, ignoreCase = true)) {
                    hits += "${entry.path}:${index + 1}: ${line.trim().take(200)}"
                }
            }
        }
        val more = if (hits.size > SEARCH_LIMIT) "\nOnly the first $SEARCH_LIMIT matches are shown." else ""
        val text = if (hits.isEmpty()) "No matches for \"$query\"." else hits.take(SEARCH_LIMIT).joinToString("\n") + more
        return ToolOutcome(text, false, summaryOf("search_files", arguments))
    }

    private suspend fun checkPreview(arguments: JsonObject): ToolOutcome {
        val path = arguments["path"].text?.takeIf { it.isNotBlank() && it != "/" }
            ?: PreviewServer.entryPage(files.list().map { it.path })
            ?: throw FileRuleException("There is no HTML page to check yet. Write index.html first.")
        val safe = ProjectPath.normalise(path)
        if (!files.exists(safe)) throw FileRuleException("There is no page $safe to check.")
        val width = PreviewWidth.entries.firstOrNull { it.label == arguments["width"].text } ?: PreviewWidth.PHONE
        val report = preview.check(safe, width)
        val found = if (!report.loaded) "it did not finish loading" else if (report.problems == 0) "no problems" else "${report.problems} problem${if (report.problems == 1) "" else "s"}"
        return ToolOutcome(report.describe(safe, width), false, "Checked $safe: $found")
    }

    private suspend fun runCode(arguments: JsonObject): ToolOutcome {
        val path = projectPath(arguments, "path")
        if (!files.exists(path)) throw FileRuleException("There is no file $path to run.")
        if (!Runner.canRun(path)) throw FileRuleException("$path cannot run on this phone; only .py, .js, .mjs and .cjs files can. Check the code by reading it, and tell the person how to run it on a computer.")
        val report = runner.run(path, arguments["input"].text.orEmpty(), arguments["arguments"].text.orEmpty())
        val removed = report.removed.mapNotNull { entry ->
            val safe = runCatching { ProjectPath.normalise(entry) }.getOrNull() ?: return@mapNotNull null
            if (!files.exists(safe)) return@mapNotNull null
            try {
                files.delete(safe)
                safe
            } catch (e: FileRuleException) {
                null
            } catch (e: IOException) {
                null
            }
        }
        val kept = report.files.mapNotNull { made ->
            runCatching { ProjectPath.normalise(made.path).also { files.write(it, made.content) } }.getOrNull()
        }
        val text = buildString {
            appendLine("$path: ${report.message}")
            if (report.output.isNotBlank()) {
                val output = report.output.trimEnd()
                appendLine("Output:")
                appendLine(if (output.length <= OUTPUT_LIMIT) output else output.take(OUTPUT_LIMIT / 2) + "\n[… ${output.length - OUTPUT_LIMIT} characters left out …]\n" + output.takeLast(OUTPUT_LIMIT / 2))
            }
            if (removed.isNotEmpty()) appendLine("Files it deleted, now removed from the project: ${removed.joinToString()}")
            if (kept.isNotEmpty()) appendLine("Files it wrote, now in the project: ${kept.joinToString()}")
        }
        return ToolOutcome(
            text.trim(), !report.succeeded, "Ran $path: ${if (report.succeeded) "it worked" else "it did not work"}",
            kept.isNotEmpty() || removed.isNotEmpty(),
        )
    }

    private suspend fun askUser(arguments: JsonObject): ToolOutcome {
        val question = arguments.required("question")
        val choices = arguments["choices"].arr.orEmpty().mapNotNull { it.text?.trim() }.filter { it.isNotEmpty() }.distinct().take(6)
        val answer = asker.ask(question, choices)
        return ToolOutcome("The person answered: $answer", false, "You answered: $answer")
    }

    private fun projectPath(arguments: JsonObject, key: String): String {
        val path = arguments.required(key)
        if (path.startsWith("@")) throw FileRuleException("Files that start with @ are read-only references. Write to a normal project path.")
        return ProjectPath.normalise(path)
    }

    private fun JsonObject.required(key: String): String =
        this[key].text?.takeIf { it.isNotEmpty() } ?: throw FileRuleException("The call needs \"$key\".")

    private fun failed(text: String, summary: String) = ToolOutcome(text, true, summary)

    companion object {
        private const val READ_LIMIT = 60_000
        private const val SEARCH_LIMIT = 60
        private const val OUTPUT_LIMIT = 16_000

        /** One line for the chat; the same words are used while a call is running and after it. */
        fun summaryOf(name: String, arguments: JsonObject?, failed: Boolean = false, running: Boolean = false): String {
            fun arg(key: String) = arguments?.get(key).text?.takeIf { it.isNotBlank() } ?: "a file"
            val (done, doing, could) = when (name) {
                "write_file" -> Triple("Wrote", "Writing", "write") to arg("path")
                "edit_file" -> Triple("Edited", "Editing", "edit") to arg("path")
                "read_file" -> Triple("Read", "Reading", "read") to arg("path").removePrefix("@")
                "delete_file" -> Triple("Deleted", "Deleting", "delete") to arg("path")
                "rename_file" -> Triple("Renamed", "Renaming", "rename") to arg("from") + (arguments?.get("to").text?.let { " to $it" }.orEmpty())
                "search_files" -> Triple("Searched for", "Searching for", "search for") to "“${arguments?.get("query").text.orEmpty()}”"
                "list_files" -> Triple("Looked at", "Looking at", "look at") to "the file list"
                "check_preview" -> Triple("Checked", "Checking", "check") to "the preview"
                "run_code" -> Triple("Ran", "Running", "run") to arg("path")
                "ask_user" -> Triple("Asked", "Asking", "ask") to "you a question"
                SearchTool.NAME -> Triple("Searched", "Searching", "search") to "the web for " + SearchTool.queriesOf(arguments).joinToString { "“${it.take(60)}”" }
                SkillTool.NAME -> Triple("Used", "Using", "use") to "the skill " + arguments?.get("name").text.orEmpty().removePrefix("/")
                "gh" -> Triple("Ran", "Running", "run") to "gh " + arguments?.get("arguments").arr.orEmpty().mapNotNull { it.text }.joinToString(" ").take(60)
                "github_push" -> Triple("Pushed to", "Pushing to", "push to") to (arguments?.get("repository").text ?: "GitHub")
                "drive_find" -> Triple("Searched for", "Searching for", "search for") to "“${arguments?.get("words").text.orEmpty()}” in Drive"
                "drive_import" -> Triple("Brought in", "Bringing in", "bring in") to arg("path") + " from Drive"
                "drive_save" -> Triple("Saved", "Saving", "save") to (arguments?.get("path").text?.takeIf { it.isNotBlank() } ?: "the project") + " to Drive"
                SubagentTool.NAME -> Triple("Worked with", "Working with", "work with") to SubagentTool.countOf(arguments)
                "start_thread" -> Triple("Started", "Starting", "start") to "the thread “${arguments?.get("title").text.orEmpty().take(60)}”"
                "list_threads" -> Triple("Looked at", "Looking at", "look at") to "the threads"
                "read_thread" -> Triple("Read", "Reading", "read") to "a thread"
                "message_thread" -> Triple("Wrote to", "Writing to", "write to") to "a thread"
                "merge_thread" -> Triple("Merged", "Merging", "merge") to "a thread"
                "update_thread" -> Triple("Updated", "Updating", "update") to "a thread from the main files"
                "resolve_thread" -> Triple("Resolved", "Resolving", "resolve") to "a thread"
                "update_app" -> Triple("Built", "Building", "build") to "the new version of this app"
                "change_this_app" -> Triple("Passed on", "Passing on", "pass on") to "the change to this app"
                else -> Triple("Used", "Using", "use") to name
            }.let { (verbs, what) -> Triple("${verbs.first} $what", "${verbs.second} $what", "Could not ${verbs.third} $what") }
            return if (failed) could else if (running) doing else done
        }
    }
}
