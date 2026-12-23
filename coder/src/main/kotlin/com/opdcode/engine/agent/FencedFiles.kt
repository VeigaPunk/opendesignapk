package com.opdcode.engine.agent

import com.opdcode.engine.protocol.ToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The way to write files for models that cannot call tools: whole files in fenced blocks whose first
 * line names the file.
 *
 *     ```file:css/site.css
 *     body { margin: 0 }
 *     ```
 */
object FencedFiles {
    const val INSTRUCTIONS = """## How to change files
You cannot call tools here. To create or replace a file, write its COMPLETE content in a fenced block whose opening line names the file:

```file:index.html
<!doctype html>
...
```

Use one block per file, with ``` alone on the closing line. To delete a file, write ```delete:old.html and close the block. Never write "..." or "unchanged" in place of content: the block replaces the whole file. If a file itself contains ``` use ```` (four) for the outer fence. Text outside the blocks is shown to the person; keep it to a short summary. After your answer the app may reply with problems it found in the preview; fix them by writing the affected files again."""

    data class Parsed(val prose: String, val calls: List<ToolCall>, val unfinished: String? = null)

    private val OPEN = Regex("""^\s{0,3}(`{3,})\s*(file|delete):\s*(.+?)\s*$""")

    fun parse(answer: String): Parsed {
        val prose = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        var fence = ""
        var kind = ""
        var path = ""
        val body = StringBuilder()
        answer.lineSequence().forEach { line ->
            if (fence.isEmpty()) {
                val open = OPEN.matchEntire(line)
                if (open == null) {
                    prose.appendLine(line)
                } else {
                    fence = open.groupValues[1]
                    kind = open.groupValues[2]
                    path = open.groupValues[3]
                    body.setLength(0)
                }
            } else if (line.trim() == fence) {
                calls += call(calls.size, kind, path, body.toString())
                fence = ""
            } else {
                body.append(line).append('\n')
            }
        }
        // An open block at the end was cut off; half a file must not replace a whole one.
        return Parsed(prose.toString().trim(), calls, path.takeIf { fence.isNotEmpty() })
    }

    /** The prose so far, and the file being written, for showing an answer while it streams. */
    fun visible(partial: String): String {
        val parsed = parse(partial)
        return parsed.prose
    }

    private fun call(index: Int, kind: String, path: String, body: String): ToolCall {
        val name = if (kind == "delete") "delete_file" else "write_file"
        val arguments = buildJsonObject {
            put("path", path)
            if (kind != "delete") put("content", body)
        }
        return ToolCall("file-$index", name, arguments.toString())
    }
}
