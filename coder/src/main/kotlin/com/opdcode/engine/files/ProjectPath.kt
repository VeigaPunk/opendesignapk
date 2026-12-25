package com.opdcode.engine.files

/** A refused path or file operation, in words a model and a person can both act on. */
class FileRuleException(message: String) : Exception(message)

/** The rules for names inside a project. A normalised path uses `/`, is relative and never climbs. */
object ProjectPath {
    private const val LONGEST = 240
    private const val LONGEST_SEGMENT = 120
    private const val DEEPEST = 12
    private val FORBIDDEN = Regex("[\\u0000-\\u001f\\u007f<>:\"|?*\\\\]")

    fun normalise(typed: String): String {
        if (typed.any { it == '\u0000' }) throw FileRuleException("A file name cannot contain a NUL character.")
        val text = typed.trim().replace('\\', '/')
        if (text.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(text)) {
            throw FileRuleException("Use a path inside the project, such as index.html or css/site.css, without a leading slash.")
        }
        val segments = text.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) throw FileRuleException("Enter a file name, such as index.html.")
        if (segments.any { it == ".." }) throw FileRuleException("A path cannot use .. to leave the project.")
        segments.forEach { segment ->
            if (FORBIDDEN.containsMatchIn(segment)) throw FileRuleException("The name $segment has a character files cannot use.")
            if (segment.length > LONGEST_SEGMENT || segment.endsWith(".") || segment != segment.trim()) {
                throw FileRuleException("The name $segment is too long, or ends in a dot or a space.")
            }
        }
        val path = segments.joinToString("/")
        if (path.length > LONGEST || segments.size > DEEPEST) throw FileRuleException("The path $path is too long.")
        return path
    }

    fun extension(path: String): String = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** Files a person reads as text. Everything else is only shown by name and size. */
    fun isText(path: String): Boolean = extension(path) in TEXT || '.' !in path.substringAfterLast('/')

    fun isImage(path: String): Boolean = extension(path) in setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "bmp", "ico")

    private val TEXT = setOf(
        "html", "htm", "css", "js", "mjs", "cjs", "jsx", "ts", "tsx", "json", "md", "txt", "svg", "xml", "csv", "yml",
        "yaml", "toml", "webmanifest", "map", "vue", "svelte", "scss", "less", "sh", "py", "ini", "env", "gitignore",
        "bash", "zsh", "fish", "bat", "cmd", "ps1", "pyi", "ipynb", "rb", "php", "pl", "lua", "r", "jl", "tcl",
        "java", "kt", "kts", "groovy", "gradle", "scala", "clj", "swift", "m", "mm", "dart",
        "c", "h", "cc", "cpp", "cxx", "hh", "hpp", "ino", "cs", "fs", "vb", "go", "rs", "zig", "nim", "d", "asm", "s", "v", "sv", "vhd",
        "hs", "elm", "ex", "exs", "erl", "ml", "mli", "lisp", "el", "scm", "rkt", "sol", "glsl", "vert", "frag", "wgsl", "hlsl",
        "sql", "graphql", "gql", "proto", "prisma", "tf", "hcl", "nix", "cmake", "mk", "dockerfile", "dockerignore", "editorconfig",
        "conf", "cfg", "properties", "lock", "log", "rst", "tex", "adoc", "org", "tsv", "jsonl", "json5", "jsonc", "geojson", "mts", "cts",
        "astro", "sass", "styl", "pug", "hbs", "ejs", "njk", "liquid", "bib", "srt", "vtt", "ics", "vcf", "gd", "tscn", "scad", "puml", "mmd",
    )
}
