package com.opdapk.feature.design

/** "HTML · 18 KB", "PNG image · 471 KB", "Folder": what a file is, said once, and how big it is. */
internal fun fileDetails(kind: String?, mime: String?, size: Long?, isDirectory: Boolean = false): String =
    listOfNotNull(
        if (isDirectory) "Folder" else fileTypeLabel(kind, mime),
        formatBytes(size),
    ).joinToString(" · ")

internal val OdFile.details: String get() = fileDetails(kind, mime, size, isDirectory)

/**
 * One readable name for a file's type. The service sends both a broad kind ("code") and a content
 * type ("text/css"); the content type says more, and the kind is the fallback.
 */
internal fun fileTypeLabel(kind: String?, mime: String?): String? {
    val type = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    val family = type.substringBefore('/')
    val name = type.substringAfter('/', "").removePrefix("x-")
    NAMED_TYPES[name]?.let { return it }
    val fallback = kind?.trim()?.takeIf { it.isNotEmpty() }?.replace('_', ' ')?.replaceFirstChar(Char::uppercase)
    return when {
        name.isEmpty() || name == "octet-stream" -> fallback
        family in MEDIA_FAMILIES -> "${(MEDIA_NAMES[name] ?: name.substringBefore('+')).uppercase()} $family"
        else -> fallback ?: type
    }
}

private val MEDIA_FAMILIES = setOf("image", "video", "audio", "font")
private val MEDIA_NAMES = mapOf("quicktime" to "mov", "mpeg" to "mp3")
private val NAMED_TYPES = mapOf(
    "html" to "HTML",
    "css" to "CSS",
    "markdown" to "Markdown",
    "javascript" to "JavaScript",
    "typescript" to "TypeScript",
    "json" to "JSON",
    "xml" to "XML",
    "csv" to "CSV",
    "plain" to "Text",
    "pdf" to "PDF",
    "zip" to "ZIP archive",
)
