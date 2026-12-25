package com.opdcode.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle

enum class TokenKind { COMMENT, STRING, KEYWORD, TAG, NAME, NUMBER }

data class CodeToken(val start: Int, val end: Int, val kind: TokenKind)

/**
 * Colours web files, and most programming languages by their common shape, well enough to read them. It is a scanner, not a parser:
 * code that does not follow the rules is shown in plain colour, never rejected.
 */
object Highlighter {
    private val JS = Regex(
        """(?<c>//[^\n]*|/\*[\s\S]*?(?:\*/|$))|(?<s>"(?:\\.|[^"\\\n])*"?|'(?:\\.|[^'\\\n])*'?|`(?:\\.|[^`\\])*`?)""" +
            """|(?<k>\b(?:async|await|break|case|catch|class|const|continue|default|delete|do|else|export|extends|false|finally|for|""" +
            """from|function|if|import|in|instanceof|let|new|null|of|return|static|super|switch|this|throw|true|try|typeof|undefined|""" +
            """var|void|while|yield)\b)|(?<n>\b\d[\w.]*)""",
    )
    private val CSS = Regex(
        """(?<c>/\*[\s\S]*?(?:\*/|$))|(?<s>"(?:\\.|[^"\\\n])*"?|'(?:\\.|[^'\\\n])*'?)|(?<k>@[\w-]+|!important)""" +
            """|(?<a>(?<![\w-])--?[\w-]+(?=\s*:)|(?<![\w-])[a-z][\w-]*(?=\s*:[^:{}]*[;}]))|(?<n>#[0-9a-fA-F]{3,8}\b|(?<![\w-])-?\d*\.?\d+(?:%|[a-z]+)?)""",
    )
    private val TAG = Regex("""<!--[\s\S]*?(?:-->|$)|</?[A-Za-z][\w:-]*|<![A-Za-z][^>]*>""")
    private val ATTRIBUTE = Regex("""(?<s>"[^"]*"?|'[^']*'?)|(?<a>[\w:@.-]+)|(?<e>/?>)""")

    fun tokens(text: String, extension: String): List<CodeToken> = when (extension) {
        "html", "htm", "svg", "xml" -> html(text)
        "css" -> scan(CSS, text, 0, text.length)
        "js", "mjs", "cjs", "jsx", "ts", "json", "webmanifest" -> scan(JS, text, 0, text.length)
        "tsx", "mts", "cts", "jsonc", "json5", "jsonl", "geojson", "ipynb", "map" -> scan(JS, text, 0, text.length)
        "vue", "svelte", "astro" -> html(text)
        "scss", "sass", "less", "styl" -> scan(CSS, text, 0, text.length)
        in HASH_FILES -> scan(HASH, text, 0, text.length)
        "sql" -> scan(SQL, text, 0, text.length)
        in DASH_FILES -> scan(DASH, text, 0, text.length)
        in PLAIN_FILES -> emptyList()
        else -> scan(SLASH, text, 0, text.length)
    }

    private const val WORDS =
        "\\b(?:abstract|async|await|begin|bool|boolean|break|case|catch|char|class|const|constexpr|continue|data|def|default|defer|del|do|double|echo|elif|else|elsif|" +
            "end|enum|except|export|extends|extern|false|False|fi|final|finally|float|fn|for|foreach|func|fun|function|global|go|goto|if|impl|implements|import|in|include|" +
            "inline|int|interface|internal|is|lambda|let|local|long|loop|match|mod|module|mut|namespace|new|nil|None|object|open|operator|override|package|pass|private|" +
            "protected|protocol|pub|public|raise|range|return|self|short|signed|sizeof|static|string|struct|super|suspend|switch|template|then|this|throw|throws|trait|" +
            "true|True|try|type|typedef|typename|union|unless|unsafe|unsigned|until|use|using|val|var|virtual|void|when|while|with|yield)\\b"
    private const val SQL_WORDS =
        "\\b(?i:select|from|where|insert|into|values|update|set|delete|create|alter|drop|table|view|index|join|left|right|inner|outer|on|group|order|by|having|limit|offset|" +
            "primary|foreign|references|key|unique|default|not|null|and|or|as|in|is|like|between|union|all|distinct|case|when|then|else|end|begin|commit|with|exists)\\b"
    private val PLAIN_FILES = setOf("", "txt", "md", "rst", "adoc", "org", "csv", "tsv", "log", "srt", "vtt", "ics", "vcf", "lock")
    private val HASH_FILES = setOf(
        "py", "pyi", "rb", "sh", "bash", "zsh", "fish", "ps1", "pl", "r", "jl", "ex", "exs", "nim", "yml", "yaml", "toml", "ini", "cfg", "conf", "env", "properties",
        "tf", "hcl", "nix", "cmake", "mk", "dockerfile", "dockerignore", "gitignore", "editorconfig", "graphql", "gql", "gd", "tcl",
    )
    private val DASH_FILES = setOf("lua", "hs", "elm", "vhd")
    private val HASH = rules("""#[^\n]*""")
    private val DASH = rules("""--[^\n]*|/\*[\s\S]*?(?:\*/|$)""")
    private val SQL = rules("""--[^\n]*|/\*[\s\S]*?(?:\*/|$)""", SQL_WORDS)
    private val SLASH = rules("""//[^\n]*|/\*[\s\S]*?(?:\*/|$)""")

    /** Languages differ in how a comment starts; strings, numbers and the usual words are close enough to share. */
    private fun rules(comment: String, words: String = WORDS) = Regex(
        "(?<c>$comment)" +
            "|(?<s>\"\"\"[\\s\\S]*?(?:\"\"\"|$)|'''[\\s\\S]*?(?:'''|$)|\"(?:\\\\.|[^\"\\\\\\n])*\"?|'(?:\\\\.|[^'\\\\\\n])*')" +
            "|(?<k>$words)" +
            "|(?<n>\\b\\d[\\w.]*)",
    )

    private fun scan(rules: Regex, text: String, from: Int, to: Int): List<CodeToken> {
        val out = mutableListOf<CodeToken>()
        val part = text.substring(from, to)
        for (match in rules.findAll(part)) {
            val kind = when {
                match.has("c") -> TokenKind.COMMENT
                match.has("s") -> TokenKind.STRING
                match.has("k") -> TokenKind.KEYWORD
                match.has("n") -> TokenKind.NUMBER
                else -> TokenKind.NAME
            }
            out += CodeToken(from + match.range.first, from + match.range.last + 1, kind)
        }
        return out
    }

    private fun MatchResult.has(group: String): Boolean = groups[group] != null

    private fun html(text: String): List<CodeToken> {
        val out = mutableListOf<CodeToken>()
        var at = 0
        while (true) {
            val open = TAG.find(text, at) ?: return out
            if (open.value.startsWith("<!")) {
                out += CodeToken(open.range.first, open.range.last + 1, TokenKind.COMMENT)
                at = open.range.last + 1
                continue
            }
            out += CodeToken(open.range.first, open.range.last + 1, TokenKind.TAG)
            at = attributes(text, open.range.last + 1, out)
            val rules = when (open.value.lowercase()) {
                "<style" -> CSS
                "<script" -> JS
                else -> continue
            }
            val end = text.indexOf("</" + open.value.drop(1), at, ignoreCase = true).let { if (it < 0) text.length else it }
            out += scan(rules, text, at, end)
            at = end
        }
    }

    /** Colours up to the `>` that ends the tag and returns the position after it. */
    private fun attributes(text: String, from: Int, out: MutableList<CodeToken>): Int {
        var at = from
        while (true) {
            val match = ATTRIBUTE.find(text, at) ?: return text.length
            at = match.range.last + 1
            val kind = when {
                match.has("e") -> TokenKind.TAG
                match.has("s") -> TokenKind.STRING
                else -> TokenKind.NAME
            }
            out += CodeToken(match.range.first, at, kind)
            if (match.has("e")) return at
        }
    }
}

data class CodeColors(val comment: Color, val string: Color, val keyword: Color, val tag: Color, val name: Color, val number: Color) {
    fun of(kind: TokenKind): Color = when (kind) {
        TokenKind.COMMENT -> comment
        TokenKind.STRING -> string
        TokenKind.KEYWORD -> keyword
        TokenKind.TAG -> tag
        TokenKind.NAME -> name
        TokenKind.NUMBER -> number
    }
}

@Composable
fun codeColors(): CodeColors {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.red + scheme.surface.green + scheme.surface.blue < 1.5f
    return if (dark) {
        CodeColors(Color(0xFF8FA39D), Color(0xFFB5D68A), Color(0xFFE0A3C8), Color(0xFF7FC8D8), Color(0xFFE6C07B), Color(0xFFF0A880))
    } else {
        CodeColors(Color(0xFF5B6B66), Color(0xFF3F6212), Color(0xFF9D2463), Color(0xFF0B5F73), Color(0xFF7A4E00), Color(0xFF9A3B12))
    }
}

/** Splits highlighted text into lines, so a long file can be drawn a line at a time. */
fun highlightedLines(text: String, extension: String, colors: CodeColors): List<AnnotatedString> {
    val tokens = Highlighter.tokens(text, extension)
    val lines = mutableListOf<AnnotatedString>()
    var token = 0
    var start = 0
    while (start <= text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        val line = AnnotatedString.Builder(text.substring(start, end).trimEnd('\r'))
        while (token < tokens.size && tokens[token].end <= start) token++
        var next = token
        while (next < tokens.size && tokens[next].start < end) {
            val from = (tokens[next].start - start).coerceAtLeast(0)
            val to = (minOf(tokens[next].end, end) - start).coerceAtMost(line.length)
            if (from < to) line.addStyle(SpanStyle(color = colors.of(tokens[next].kind)), from, to)
            next++
        }
        lines += line.toAnnotatedString()
        start = end + 1
    }
    return lines
}
