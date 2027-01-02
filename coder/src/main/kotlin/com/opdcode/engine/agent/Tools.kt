package com.opdcode.engine.agent

import com.opdcode.engine.protocol.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Tools that are only there while a service is connected or a setting is on. They come after [Tools.all]; when the list
 * changes between two requests of a chat, reasoning that was signed for the old one is left out.
 */
interface ExtraTools {
    val specs: List<ToolSpec>

    /** Null when [name] is none of them. */
    suspend fun run(name: String, arguments: JsonObject): ToolOutcome?
}

/** Several sets of extra tools as one. */
class AllExtraTools(private val sets: List<ExtraTools>) : ExtraTools {
    override val specs: List<ToolSpec> = sets.flatMap { it.specs }
    override suspend fun run(name: String, arguments: JsonObject): ToolOutcome? = sets.firstNotNullOfOrNull { it.run(name, arguments) }
}

/** Everything the model can do in every project. The list never changes inside a chat, because signed reasoning covers it. */
object Tools {
    val all: List<ToolSpec> = listOf(
        ToolSpec(
            "list_files",
            "List every file in the project with its size, and the read-only reference files that start with @.",
            schema(),
        ),
        ToolSpec(
            "read_file",
            "Read a text file from the project, or a reference file that starts with @. Long files come in parts: " +
                "use start_line to read on.",
            schema("path" to text("Project path, such as css/site.css"), "start_line" to integer("First line to return, from 1"), required = listOf("path")),
        ),
        ToolSpec(
            "write_file",
            "Create a file or replace all of it. Send the complete content. Keep a file below about 600 lines and " +
                "split larger work into several files.",
            schema("path" to text("Project path"), "content" to text("The complete new content"), required = listOf("path", "content")),
        ),
        ToolSpec(
            "edit_file",
            "Replace one exact piece of a file. old_text must appear exactly once, including spaces and line breaks. " +
                "Read the file first, and include enough lines around the change to make it unique.",
            schema(
                "path" to text("Project path"), "old_text" to text("The exact text to replace"),
                "new_text" to text("What to put there; empty removes it"), required = listOf("path", "old_text", "new_text"),
            ),
        ),
        ToolSpec("delete_file", "Delete a file from the project.", schema("path" to text("Project path"), required = listOf("path"))),
        ToolSpec(
            "rename_file",
            "Move or rename a file. Update the links to it yourself.",
            schema("from" to text("Current path"), "to" to text("New path"), required = listOf("from", "to")),
        ),
        ToolSpec(
            "search_files",
            "Find a piece of text in every text file of the project, ignoring case. Returns the matching lines.",
            schema("query" to text("The text to find"), required = listOf("query")),
        ),
        ToolSpec(
            "check_preview",
            "Load a page the way the person sees it and report script errors, files that failed to load, content wider " +
                "than the screen, the title and how much is visible. Use it after building and after every fix.",
            schema(
                "path" to text("The page to load; leave out for the start page"),
                "width" to buildJsonObject {
                    put("type", "string")
                    putJsonArray("enum") { listOf("phone", "tablet", "desktop").forEach { add(it) } }
                    put("description", "Screen size; phone when left out")
                },
            ),
        ),
        ToolSpec(
            "run_code",
            "Run a Python (.py) or JavaScript (.js, .mjs) file of the project on the phone and get what it printed, its errors " +
                "and whether it succeeded. Files it writes are saved to the project. Run every program you write, and its tests, " +
                "before you say it works. Python 3 comes with the standard library, and numpy, pandas, matplotlib, sympy, pillow and " +
                "many other packages load by themselves; there are no processes, threads, sockets or windows. JavaScript has console, " +
                "timers, fs, readline and npm packages that work in a browser. A run stops after 60 seconds.",
            schema(
                "path" to text("The file to run, such as main.py"),
                "input" to text("What the person would type, one line per question the program asks; leave out when it asks nothing"),
                "arguments" to text("Command line arguments, such as data.csv --top 5; leave out when it takes none"),
                required = listOf("path"),
            ),
        ),
        ToolSpec(
            "ask_user",
            "Ask the person one short question and wait for the answer. Only when the answer would change what you build " +
                "and you cannot make a sensible choice yourself.",
            schema(
                "question" to text("One short question"),
                "choices" to texts("Two to five short answers to pick from"),
                required = listOf("question", "choices"),
            ),
        ),
    )

    fun text(description: String) = property("string", description)
    fun texts(description: String) = buildJsonObject {
        put("type", "array")
        putJsonObject("items") { put("type", "string") }
        put("description", description)
    }

    fun flag(description: String) = property("boolean", description)
    private fun integer(description: String) = property("integer", description)

    private fun property(type: String, description: String) = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    fun schema(vararg properties: Pair<String, JsonObject>, required: List<String> = emptyList()): JsonObject =
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { properties.forEach { (name, value) -> put(name, value) } }
            if (required.isNotEmpty()) names("required", required)
        }

    private fun JsonObjectBuilder.names(key: String, values: List<String>) = putJsonArray(key) { values.forEach { add(it) } }
}
