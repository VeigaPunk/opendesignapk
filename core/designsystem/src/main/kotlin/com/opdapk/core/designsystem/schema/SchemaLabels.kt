package com.opdapk.core.designsystem.schema

import kotlinx.serialization.json.JsonPrimitive

/**
 * Words for the names and values a schema publishes. Only what is shown changes: the form always
 * writes the published key and the published value.
 */
object SchemaLabels {

    /** Names whose published key says too little, or hides its unit. */
    private val fields = mapOf(
        "n" to "Number of images",
        "num_images" to "Number of images",
        "audio_params" to "Audio settings",
        "sample_rate" to "Sample rate (Hz)",
        "music_length_ms" to "Length (milliseconds)",
        "duration_ms" to "Duration (milliseconds)",
        "duration_seconds" to "Duration (seconds)",
        "output_compression" to "Compression",
        "top_p" to "Top P",
        "top_k" to "Top K",
    )

    /** Values that are abbreviations or product names, so a capital first letter is not enough. */
    private val values = mapOf(
        "ogg_opus" to "Ogg Opus",
        "webp" to "WebP",
        "opus" to "Opus",
    ) + listOf("jpeg", "jpg", "png", "gif", "avif", "mp3", "mp4", "wav", "pcm", "flac", "aac", "hd", "sd", "uhd")
        .associateWith { it.uppercase() }

    /** Words that name an amount, from least to most. A catalogue may publish them in any order. */
    private val scale = listOf("auto", "none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

    private val word = Regex("[a-z]+(?:[_ ][a-z]+)*")

    /**
     * The label of a field. A published title wins unless it is only the key in title case, which
     * schema generators write by themselves ("N", "Output Format").
     */
    fun field(key: String, publishedTitle: String?): String {
        val title = publishedTitle?.trim()?.takeIf { it.isNotEmpty() }
        if (title != null && plain(title) != plain(key)) return title
        return fields[key.lowercase()] ?: SchemaFields.humanizeKey(key)
    }

    /**
     * The label of one enum value: plain lower-case words read as a sentence ("first_frame" as
     * "First frame"). Anything else, such as "16:9", "1080p" or an identifier, stays as published.
     */
    fun value(value: JsonPrimitive): String {
        val raw = value.content
        if (!value.isString) return raw
        return values[raw] ?: if (word.matches(raw)) sentence(raw.split('_', ' ')) else raw
    }

    /** Puts a low-to-high choice in that order; any other list keeps the published one. */
    fun ordered(options: List<SchemaOption>): List<SchemaOption> =
        if (options.all { it.value.content in scale }) options.sortedBy { scale.indexOf(it.value.content) } else options

    internal fun sentence(words: List<String>): String =
        words.filter { it.isNotEmpty() }.joinToString(" ").replaceFirstChar { it.uppercase() }

    private fun plain(text: String): String = text.lowercase().filter(Char::isLetterOrDigit)
}
