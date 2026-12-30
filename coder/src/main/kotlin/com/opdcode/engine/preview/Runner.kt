package com.opdcode.engine.preview

import com.opdcode.engine.files.ProjectPath
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the Preview tab can show of a project. */
enum class Showing { PAGE, PROGRAM, PICTURE, DOCUMENT }

/**
 * The app's own page that runs a Python or JavaScript file of the project. It lives under `/.opd/` of the
 * project's origin, so a program is as shut in as any page: it reaches the project and the script hosts,
 * and nothing on the phone.
 */
object Runner {
    private const val ROOT = ".opd/"
    private const val PAGE = "${ROOT}run.html"
    private val PAGES = setOf("html", "htm")
    private val SCRIPTS = setOf("js", "mjs", "cjs")
    private val FIRST_NAMES = listOf("main", "app", "index", "__main__", "run", "cli", "program", "script")

    fun showing(path: String): Showing? = when (ProjectPath.extension(path)) {
        in PAGES -> Showing.PAGE
        "py", in SCRIPTS -> Showing.PROGRAM
        "svg" -> Showing.PICTURE
        "md" -> Showing.DOCUMENT
        else -> null
    }

    fun canRun(path: String): Boolean = showing(path) == Showing.PROGRAM

    /**
     * Everything worth opening, the best first. Scripts of a website belong to its pages and do not run by
     * themselves, so they are only offered when there is no page.
     */
    fun offers(paths: List<String>): List<String> {
        val pages = paths.filter { showing(it) == Showing.PAGE }
        val first = PreviewServer.entryPage(paths)
        val programs = paths.filter { canRun(it) && (pages.isEmpty() || ProjectPath.extension(it) !in SCRIPTS) }.sortedWith(
            compareBy<String> { isTest(it) }.thenBy { it.count { letter -> letter == '/' } }
                .thenBy { path -> FIRST_NAMES.indexOf(nameOf(path)).let { if (it < 0) FIRST_NAMES.size else it } }.thenBy { it },
        )
        val documents = paths.filter { showing(it) == Showing.DOCUMENT }.sortedBy { if (nameOf(it) == "readme") 0 else 1 }
        val pictures = paths.filter { showing(it) == Showing.PICTURE }.takeIf { pages.isEmpty() }.orEmpty()
        return listOfNotNull(first) + pages.filter { it != first } + programs + pictures + documents
    }

    private fun nameOf(path: String) = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
    private fun isTest(path: String) = nameOf(path).let { it.startsWith("_") || it.startsWith("test_") || it.endsWith("_test") || it.endsWith(".test") || it == "setup" }

    internal fun address(path: String): String = "$PAGE?file=" + URLEncoder.encode(path, "UTF-8").replace("+", "%20")

    /** The project file an address below [ROOT] stands for, or null when it is one of the app's own. */
    internal fun fileOf(urlPath: String, query: String?): String? = when {
        urlPath == PAGE -> query?.split('&')?.firstOrNull { it.startsWith("file=") }?.let { URLDecoder.decode(it.removePrefix("file="), "UTF-8") }
        else -> listOf("${ROOT}src/", "${ROOT}raw/").firstOrNull(urlPath::startsWith)?.let(urlPath::removePrefix)
    }

    internal fun owns(urlPath: String): Boolean = urlPath.startsWith(ROOT)

    /** The content behind an address below [ROOT] with its type, or null when there is none. */
    internal fun open(urlPath: String, files: SiteSource, networkAllowed: Boolean): Pair<String, InputStream>? {
        val name = urlPath.removePrefix(ROOT)
        val path = fileOf(urlPath, null)
        return when {
            name == "files.json" -> "application/json" to list(files, networkAllowed).byteInputStream()
            name.startsWith("raw/") -> path?.let(files::open)?.let { "application/octet-stream" to it }
            name.startsWith("src/") -> path?.let(files::open)?.let { file ->
                if (ProjectPath.extension(path) in SCRIPTS) "text/javascript" to withPackages(file.use { it.readBytes().decodeToString() }).byteInputStream()
                else PreviewServer.mimeOf(path) to file
            }
            ".." in name -> null
            else -> Runner::class.java.getResourceAsStream("/opdrun/$name")?.let { PreviewServer.mimeOf(name) to it }
        }
    }

    private fun list(files: SiteSource, networkAllowed: Boolean): String = buildJsonObject {
        put("network", networkAllowed)
        putJsonArray("files") {
            files.sizes().forEach { (path, size) ->
                addJsonObject {
                    put("path", path)
                    put("size", size)
                }
            }
        }
    }.toString()

    private val FROM = Regex("""(?:^|[;{}])\s*(?:import|export)\s[^'";]*?\bfrom\s*(['"])([^'"\n]*)\1""", RegexOption.MULTILINE)
    private val SIDE = Regex("""(?:^|[;{}])\s*import\s*(['"])([^'"\n]*)\1""", RegexOption.MULTILINE)
    private val DYNAMIC = Regex("""\bimport\s*\(\s*(['"])([^'"\n]*)\1""")
    private val HERE = setOf("fs", "fs/promises", "process", "readline", "readline/promises")

    /**
     * Browsers only import addresses. Node's own modules get the app's stand-ins and packages come from a
     * script host, so ordinary `import x from 'package'` lines work. Only import statements are touched;
     * the same words inside strings, comments or template literals stay as written.
     */
    internal fun withPackages(source: String): String = rewrite(rewrite(rewrite(source, FROM), SIDE), DYNAMIC)

    private fun rewrite(source: String, pattern: Regex): String {
        val masked = mask(source)
        var result = source
        for (match in pattern.findAll(masked).toList().asReversed()) {
            val name = source.substring(match.groups[2]!!.range)
            val plain = name.removePrefix("node:")
            val address = when {
                plain in HERE -> "/${ROOT}node/${plain.replace('/', '-')}.js"
                name.startsWith(".") || name.startsWith("/") || "://" in name -> name
                else -> "https://esm.sh/$plain"
            }
            val quote = source[match.groups[1]!!.range.first]
            result = result.replaceRange(match.groups[1]!!.range.first, match.range.last + 1, "$quote$address$quote")
        }
        return result
    }

    /** Comments and the inside of strings and template literals blanked, with every quote and offset kept. */
    private fun mask(source: String): String {
        val chars = source.toCharArray()
        fun blank(from: Int, until: Int) {
            for (at in from until until.coerceAtMost(chars.size)) if (chars[at] != '\n') chars[at] = ' '
        }
        var at = 0
        while (at < source.length) {
            val c = source[at]
            if (c == '/' && at + 1 < source.length && source[at + 1] == '/') {
                val end = source.indexOf('\n', at + 2).let { if (it < 0) source.length else it }
                blank(at, end)
                at = end
            } else if (c == '/' && at + 1 < source.length && source[at + 1] == '*') {
                val close = source.indexOf("*/", at + 2)
                val end = if (close < 0) source.length else close + 2
                blank(at, end)
                at = end
            } else if (c == '\'' || c == '"') {
                var next = at + 1
                while (next < source.length && source[next] != c && source[next] != '\n') {
                    if (source[next] == '\\') {
                        blank(next, next + 2)
                        next += 2
                    } else {
                        chars[next] = ' '
                        next++
                    }
                }
                at = if (next < source.length && source[next] == c) next + 1 else next
            } else if (c == '`') {
                var next = at + 1
                while (next < source.length && source[next] != '`') next += if (source[next] == '\\') 2 else 1
                blank(at, next + 1)
                at = next + 1
            } else {
                at++
            }
        }
        return chars.concatToString()
    }

    /** What the app's own page may load. */
    internal fun policy(networkAllowed: Boolean): String {
        val hosts = "https://cdn.jsdelivr.net https://esm.sh"
        val network = if (networkAllowed) " https: wss:" else ""
        return "default-src 'none'; script-src 'self' 'unsafe-eval' blob: $hosts; worker-src 'self'; style-src 'self' 'unsafe-inline'; " +
            "img-src data: blob:; connect-src 'self' $hosts$network; base-uri 'none'; form-action 'none'"
    }
}
