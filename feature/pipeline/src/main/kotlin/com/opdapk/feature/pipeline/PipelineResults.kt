package com.opdapk.feature.pipeline

import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** One row of a readable result: a label, a value, and whether the row is a warning. */
data class ResultRow(val label: String, val value: String, val warning: Boolean = false)

/** A named group of rows, e.g. "Streams" or "Checks". */
data class ResultGroup(val title: String, val rows: List<ResultRow>)

/** A list-valued part of a result: a title plus lines. */
data class ResultLines(val title: String, val lines: List<String>)

/** Everything a step shows once its job settled. */
data class StepOutcome(
    val headline: String,               // one sentence saying what actually happened
    val groups: List<ResultGroup> = emptyList(),
    val notes: List<ResultLines> = emptyList(),
    val failed: Boolean = false,
    val failedChecks: List<CheckRow> = emptyList(),   // error.detail.checks / result.checks that are not ok
)

/** One check of a verify/render/metadata result or of error.detail.checks. */
data class CheckRow(val name: String, val ok: Boolean, val skipped: Boolean, val detail: String)

/**
 * Turns a gateway [Job] into the values a step screen shows. Pure: no Android, no Compose, no
 * coroutines. Every reader tolerates a missing, null or mistyped field and says "—" instead of
 * inventing a value; nothing here claims a publication.
 */
object PipelineResults {

    fun probe(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Probe", job)

        val result = job.result ?: JsonObject(emptyMap())
        val streams = result.objects("streams")
        if (streams.isEmpty()) return StepOutcome(headline = "Nothing was found to probe")

        val format = result.obj("format")
        val container = format?.string("container")?.takeIf { it.isNotBlank() }
        val duration = format?.number("duration")
        val countText = if (streams.size == 1) "1 stream probed" else "${streams.size} streams probed"
        val headline = buildList {
            add(countText)
            container?.let { add(it) }
            if (duration != null) add(durationLabel(duration))
        }.joinToString(" · ")

        val videoIndex = streams.indexOfFirst { stream ->
            stream.string("codec_type") == "video" && stream.bool("attached_pic") != true
        }
        val audioIndex = streams.indexOfFirst { it.string("codec_type") == "audio" }

        val groups = mutableListOf<ResultGroup>()
        groups += ResultGroup(
            title = "Format",
            rows = listOf(
                ResultRow("Container", container ?: EM_DASH),
                ResultRow("Duration", durationLabel(duration)),
                ResultRow("Size", bytesLabel(format?.integral("size"))),
                ResultRow("Bit rate", bitRateLabel(format?.integral("bit_rate"))),
                ResultRow("Format name", format?.string("format_name") ?: EM_DASH),
            ),
        )

        if (videoIndex >= 0) {
            val video = streams[videoIndex]
            groups += ResultGroup(
                title = "Video stream",
                rows = listOf(
                    ResultRow("Codec", codecLabel(video)),
                    ResultRow("Dimensions", streamDimensions(video)),
                    ResultRow("Pixel format", video.string("pix_fmt") ?: EM_DASH),
                    ResultRow(
                        "Frame rate",
                        frameRateLabel(
                            video.string("avg_frame_rate")?.takeIf { it.isNotBlank() }
                                ?: video.string("r_frame_rate"),
                        ),
                    ),
                    ResultRow("Aspect", video.string("sample_aspect_ratio") ?: EM_DASH),
                    ResultRow("Duration", durationLabel(video.number("duration"))),
                    ResultRow("Bit rate", bitRateLabel(video.integral("bit_rate"))),
                ),
            )
        }

        if (audioIndex >= 0) {
            val audio = streams[audioIndex]
            groups += ResultGroup(
                title = "Audio stream",
                rows = listOf(
                    ResultRow("Codec", codecLabel(audio)),
                    ResultRow("Sample rate", sampleRateLabel(audio.integral("sample_rate"))),
                    ResultRow("Channels", channelsLabel(audio.integral("channels"))),
                    ResultRow("Channel layout", audio.string("channel_layout") ?: EM_DASH),
                    ResultRow("Duration", durationLabel(audio.number("duration"))),
                    ResultRow("Bit rate", bitRateLabel(audio.integral("bit_rate"))),
                ),
            )
        }

        val otherLines = streams.mapIndexedNotNull { index, stream ->
            if (index == videoIndex || index == audioIndex) return@mapIndexedNotNull null
            val type = stream.string("codec_type")?.takeIf { it.isNotBlank() }
            val codec = stream.string("codec_name")?.takeIf { it.isNotBlank() }
            listOfNotNull(type, codec).joinToString(" ").takeIf { it.isNotBlank() }
        }
        val notes = if (otherLines.isEmpty()) emptyList() else listOf(ResultLines("Other streams", otherLines))

        return StepOutcome(headline = headline, groups = groups, notes = notes)
    }

    fun plan(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Plan", job)

        val result = job.result ?: JsonObject(emptyMap())
        val input = result.obj("input")
        val decisions = result.obj("decisions")
        val expected = result.obj("expected")
        val action = result.string("action")?.takeIf { it.isNotBlank() }
        val actionText = when (action) {
            "passthrough" -> "No re-encode needed"
            "remux" -> "Container change only"
            "transcode" -> "Re-encode planned"
            else -> "Plan ready"
        }
        val target = decisions?.obj("target")
        val targetDimensions = dimensionsOrNull(target?.integral("width"), target?.integral("height"))
        val warnings = result.strings("warnings")
        val reasons = result.strings("reasons")
        val skipped = result.strings("skipped")

        val headline = buildString {
            append(actionText)
            targetDimensions?.let { append(" · ").append(it) }
            if (warnings.isNotEmpty()) append(" · check the warnings")
        }

        val clip = decisions?.obj("clip")
        val clipValue = if (clip == null) {
            "Whole asset"
        } else {
            val start = clip.number("start") ?: 0.0
            "${secondsLabel(start)} for ${secondsLabel(clip.number("duration"))}"
        }
        val poster = decisions?.number("poster_at")
        val posterValue = if (poster == null) "None" else secondsLabel(poster)

        val groups = listOf(
            ResultGroup(
                title = "Input",
                rows = listOf(
                    ResultRow("Name", input?.string("name") ?: EM_DASH),
                    ResultRow("Duration", durationLabel(input?.number("duration"))),
                    ResultRow("Dimensions", dimensionsOrNull(input?.integral("width"), input?.integral("height")) ?: EM_DASH),
                    ResultRow("Video codec", input?.string("video_codec") ?: EM_DASH),
                    ResultRow("Audio codec", input?.string("audio_codec") ?: EM_DASH),
                    ResultRow("Container", input?.string("container") ?: EM_DASH),
                ),
            ),
            ResultGroup(
                title = "Decision",
                rows = listOf(
                    ResultRow("Action", if (action == null) EM_DASH else "$action — $actionText"),
                    ResultRow("Frame", decisions?.string("frame") ?: EM_DASH),
                    ResultRow("Fit", decisions?.string("fit") ?: EM_DASH),
                    ResultRow("Clip", clipValue),
                    ResultRow("Poster frame", posterValue),
                ),
            ),
            ResultGroup(
                title = "Expected output",
                rows = listOf(
                    ResultRow("Width", expected?.integral("width")?.toString() ?: EM_DASH),
                    ResultRow("Height", expected?.integral("height")?.toString() ?: EM_DASH),
                    ResultRow("Video codec", expected?.string("video_codec") ?: EM_DASH),
                    ResultRow("Audio codec", expected?.string("audio_codec") ?: EM_DASH),
                    ResultRow("Duration", durationLabel(expected?.number("duration"))),
                ),
            ),
        )

        val notes = mutableListOf<ResultLines>()
        if (reasons.isNotEmpty()) notes += ResultLines("Why", reasons)
        if (warnings.isNotEmpty()) notes += ResultLines("Warnings", warnings)
        if (skipped.isNotEmpty()) notes += ResultLines("Not checked", skipped)

        return StepOutcome(headline = headline, groups = groups, notes = notes)
    }

    fun render(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Render", job)

        val result = job.result ?: JsonObject(emptyMap())
        val manifest = result.obj("manifest")
        val command = manifest?.obj("command")
        val output = manifest?.obj("output")
        val outputProbe = output?.obj("probe")
        val outputFormat = outputProbe?.obj("format")
        val outputVideo = outputProbe?.objects("streams")?.firstOrNull { stream ->
            stream.string("codec_type") == "video" && stream.bool("attached_pic") != true
        }
        val checks = manifest?.objects("checks").orEmpty()
        val checkRows = checks.map(::checkRow)
        val failedChecks = checkRows.filter { !it.ok }
        val passed = checkRows.count { it.ok }
        val outputName = output?.string("name")?.takeIf { it.isNotBlank() }
            ?: result.obj("asset")?.string("name")?.takeIf { it.isNotBlank() }
            ?: "the output"

        val headline = buildString {
            append("Rendered ").append(outputName)
            if (checkRows.isNotEmpty()) {
                if (failedChecks.isEmpty()) {
                    append(" · ").append(checksPassedLabel(passed))
                } else {
                    append(" · ").append(passed).append(" of ").append(checkRows.size).append(" checks passed")
                }
            }
            if (result.obj("posterAsset") != null) append(" · poster saved")
        }

        val groups = mutableListOf<ResultGroup>()
        groups += ResultGroup(
            title = "Output",
            rows = listOf(
                ResultRow("Name", output?.string("name") ?: EM_DASH),
                ResultRow("Size", bytesLabel(outputFormat?.integral("size"))),
                ResultRow("Dimensions", streamDimensions(outputVideo)),
                ResultRow("Duration", durationLabel(outputFormat?.number("duration"))),
                ResultRow("Checksum", shortChecksum(output?.string("sha256"))),
            ),
        )
        groups += ResultGroup(
            title = "Encoding",
            rows = listOf(
                ResultRow("Program", command?.string("program") ?: EM_DASH),
                ResultRow("Action", manifest?.string("action")?.let { nameInWords(it) } ?: EM_DASH),
                ResultRow("ffmpeg version", firstLine(manifest?.string("ffmpeg_version"))),
            ),
        )
        if (checkRows.isNotEmpty()) {
            groups += ResultGroup(
                title = "Checks",
                rows = checkRows.map { ResultRow(nameInWords(it.name), it.detail, warning = !it.ok) },
            )
        }

        val lineageRows = mutableListOf<ResultRow>()
        val lineageInput = manifest?.obj("input")
        lineageInput?.string("name")?.takeIf { it.isNotBlank() }?.let { lineageRows += ResultRow("Source", it) }
        lineageInput?.string("assetId")?.takeIf { it.isNotBlank() }?.let {
            lineageRows += ResultRow("Source asset id", it)
        }
        when (manifest?.bool("synthetic")) {
            true -> lineageRows += ResultRow("Synthetic", "Yes — the disclosure gate applies")
            false -> lineageRows += ResultRow("Synthetic", "No")
            null -> Unit
        }
        if (lineageRows.isNotEmpty()) groups += ResultGroup("Lineage", lineageRows)

        val args = command?.strings("args").orEmpty()
        val commandLine = args.joinToString(" ").replace('\n', ' ').replace('\r', ' ')
        val notes = if (commandLine.isNotBlank()) {
            listOf(ResultLines("Command", listOf(clipText(commandLine, 400))))
        } else {
            emptyList()
        }

        return StepOutcome(
            headline = headline,
            groups = groups,
            notes = notes,
            failedChecks = failedChecks,
        )
    }

    fun verify(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Verify", job)

        val result = job.result ?: JsonObject(emptyMap())
        val checks = result.objects("checks")
        val rows = checks.map(::checkRow)
        val failedChecks = rows.filter { !it.ok }
        val skipped = rows.count { it.skipped }
        val verdict = when (result.bool("ok")) {
            true -> if (rows.size == 1) "All 1 check passed" else "All ${rows.size} checks passed"
            false -> "${failedChecks.size} of ${rows.size} checks failed"
            null -> if (rows.isEmpty()) {
                "The verify step returned no checks"
            } else {
                "${rows.size} checks reported; the gateway did not state a verdict"
            }
        }
        val headline = if (skipped > 0) "$verdict · $skipped not checked" else verdict

        val groups = if (rows.isEmpty()) {
            emptyList()
        } else {
            listOf(
                ResultGroup(
                    title = "Checks",
                    rows = rows.map { row ->
                        val value = if (row.skipped) {
                            if (row.detail.isBlank()) "(not checked)" else "${row.detail} (not checked)"
                        } else {
                            row.detail
                        }
                        ResultRow(nameInWords(row.name), value, warning = !row.ok)
                    },
                ),
            )
        }

        return StepOutcome(headline = headline, groups = groups, failedChecks = failedChecks)
    }

    fun loudness(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Loudness", job)

        val result = job.result ?: JsonObject(emptyMap())
        val integrated = result.number("integrated_lufs")
        val headline = if (integrated == null) {
            "Measured loudness"
        } else {
            "Measured loudness · ${loudnessLabel(integrated, "LUFS")}"
        }

        val groups = listOf(
            ResultGroup(
                title = "Loudness",
                rows = listOf(
                    ResultRow("Integrated", loudnessLabel(integrated, "LUFS")),
                    ResultRow("Loudness range", loudnessLabel(result.number("loudness_range_lu"), "LU")),
                    ResultRow("True peak", loudnessLabel(result.number("true_peak_dbfs"), "dBFS")),
                    ResultRow("LRA low", loudnessLabel(result.number("lra_low_lufs"), "LUFS")),
                    ResultRow("LRA high", loudnessLabel(result.number("lra_high_lufs"), "LUFS")),
                ),
            ),
            ResultGroup(
                title = "Thresholds",
                rows = listOf(
                    ResultRow(
                        "Integrated threshold",
                        loudnessLabel(result.number("integrated_threshold_lufs"), "LUFS"),
                    ),
                    ResultRow("LRA threshold", loudnessLabel(result.number("lra_threshold_lufs"), "LUFS")),
                ),
            ),
        )

        val noteText = result.string("note")?.takeIf { it.isNotBlank() }
        val notes = if (noteText == null) emptyList() else listOf(ResultLines("Note", listOf(noteText)))

        return StepOutcome(headline = headline, groups = groups, notes = notes)
    }

    fun metadata(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Metadata", job)

        val result = job.result ?: JsonObject(emptyMap())
        val metadata = result.obj("metadata")
        val trimmed = result.objects("trimmed")
        val assetName = result.obj("asset")?.string("name")?.takeIf { it.isNotBlank() }

        val headline = buildString {
            append("Metadata written")
            assetName?.let { append(" · ").append(it) }
            if (trimmed.isNotEmpty()) append(" · ").append(trimmedCountLabel(trimmed.size))
        }

        val tags = metadata?.strings("tags").orEmpty()
        val chapters = metadata?.objects("chapters").orEmpty().mapNotNull(::chapterLine)
        val description = metadata?.string("description")?.let { singleLine(it, 200) }

        val groups = mutableListOf<ResultGroup>()
        groups += ResultGroup(
            title = "Document",
            rows = listOf(
                ResultRow("Title", metadata?.string("title") ?: EM_DASH),
                ResultRow("Description", description ?: EM_DASH),
                ResultRow("Tags", if (tags.isEmpty()) EM_DASH else tags.joinToString(", ")),
                ResultRow("Chapters", if (chapters.isEmpty()) EM_DASH else chapters.joinToString(" · ")),
                ResultRow("Platform", metadata?.string("platform") ?: EM_DASH),
                ResultRow("Input duration", durationLabel(metadata?.obj("input")?.number("duration"))),
            ),
        )

        val limits = metadata?.obj("limits")
        groups += ResultGroup(
            title = "Limits",
            rows = listOf(
                ResultRow("Title", limitLabel(limits?.integral("title_max_chars"))),
                ResultRow("Description", limitLabel(limits?.integral("description_max_chars"))),
                ResultRow("Tags", limitLabel(limits?.integral("tags_max_chars"))),
                ResultRow("Tags rule", metadata?.string("tags_length_rule") ?: EM_DASH),
            ),
        )

        val checkRows = metadata?.objects("checks").orEmpty().map(::checkRow)
        if (checkRows.isNotEmpty()) {
            groups += ResultGroup(
                title = "Checks",
                rows = checkRows.map { ResultRow(nameInWords(it.name), it.detail, warning = !it.ok) },
            )
        }
        val failedChecks = checkRows.filter { !it.ok }

        val synthetic = metadata?.obj("synthetic_media")
        if (synthetic != null) {
            groups += ResultGroup(
                title = "Synthetic media",
                rows = listOf(
                    ResultRow("Declared", yesNo(synthetic.bool("declared"))),
                    ResultRow("Field", synthetic.string("field") ?: EM_DASH),
                    ResultRow("Value", elementText(synthetic["value"])),
                    ResultRow("Surface", synthetic.string("surface") ?: EM_DASH),
                    ResultRow(
                        "Operator step",
                        synthetic.string("operator_required")?.takeIf { it.isNotBlank() }
                            ?: "None — the upload sets the field",
                    ),
                    ResultRow("Assets", assetsLabel(synthetic.array("assets")?.size)),
                ),
            )
        }

        val notes = if (trimmed.isEmpty()) {
            emptyList()
        } else {
            listOf(
                ResultLines(
                    "Trimmed",
                    trimmed.map { entry ->
                        val field = entry.string("field")?.takeIf { it.isNotBlank() }
                            ?.let(::nameInWords)
                            ?: "Field"
                        val limit = entry.integral("limit")?.toString() ?: EM_DASH
                        val original = (entry.integral("originalChars") ?: entry.integral("original_chars"))
                            ?.toString() ?: EM_DASH
                        "$field trimmed to $limit characters (was $original)"
                    },
                ),
            )
        }

        return StepOutcome(
            headline = headline,
            groups = groups,
            notes = notes,
            failedChecks = failedChecks,
        )
    }

    fun upload(job: Job): StepOutcome {
        if (job.status != JobStatus.SUCCEEDED) return notFinished("Upload", job)

        val result = job.result ?: JsonObject(emptyMap())
        if (result.bool("success") != true) return notFinished("Upload", job)

        val code = result.string("code")
        val headline = buildString {
            append(
                when (code) {
                    "dry_run" -> "Dry run: nothing was sent"
                    "ready" -> "The upload tool is reachable; nothing was sent"
                    "inspected" -> "One usable file input was found; nothing was attached"
                    "attached" -> "File attached to the page's file input; the platform owns the upload"
                    "transfer_verified" ->
                        "Transfer verified by the platform; processing is asynchronous and publication is not asserted"
                    "share_started" -> "Share sheet started; the receiving app owns the upload"
                    else -> "The upload step answered; nothing is published by this step"
                },
            )
            if (code == "dry_run" && result.bool("token_env_present") == false) {
                result.string("token_env")?.takeIf { it.isNotBlank() }?.let {
                    append(" · no token is configured for ").append(it)
                }
            }
        }

        val file = result.obj("file")
        val sentRows = mutableListOf<ResultRow>()
        file?.string("name")?.takeIf { it.isNotBlank() }?.let { sentRows += ResultRow("File", it) }
        file?.integral("bytes")?.let { sentRows += ResultRow("Size", bytesLabel(it)) }
        result.string("platform")?.takeIf { it.isNotBlank() }?.let { sentRows += ResultRow("Platform", it) }
        result.string("session")?.takeIf { it.isNotBlank() }?.let { sentRows += ResultRow("Session", it) }
        result.string("entry_url")?.takeIf { it.isNotBlank() }?.let { sentRows += ResultRow("Entry URL", it) }
        result.string("selector")?.takeIf { it.isNotBlank() }?.let { sentRows += ResultRow("Selector", it) }

        val groups = mutableListOf(ResultGroup("What was sent", sentRows))

        val notes = mutableListOf<ResultLines>()
        val requestLines = result.objects("requests").mapNotNull(::requestLine)
        if (requestLines.isNotEmpty()) notes += ResultLines("Requests", requestLines)
        val steps = result.strings("steps")
        if (steps.isNotEmpty()) notes += ResultLines("Steps", steps)
        val commands = result.strings("commands")
        if (commands.isNotEmpty()) notes += ResultLines("Commands", commands)
        result.string("handoff_required")?.takeIf { it.isNotBlank() }?.let {
            notes += ResultLines("Handoff", listOf(it))
        }
        result.string("publication")?.takeIf { it.isNotBlank() }?.let { publication ->
            val line = if (publication == "not_asserted") {
                "Publication: not asserted by the gateway"
            } else {
                "Publication: $publication"
            }
            notes += ResultLines("Publication", listOf(line))
        }

        val synthetic = result.obj("synthetic_media")
        if (synthetic != null) {
            groups += ResultGroup(
                title = "Synthetic media",
                rows = listOf(
                    ResultRow("Declared", yesNo(synthetic.bool("declared"))),
                    ResultRow("Acknowledged", yesNo(synthetic.bool("acknowledged"))),
                    ResultRow("Field", synthetic.string("field") ?: EM_DASH),
                    ResultRow("Surface", synthetic.string("surface") ?: EM_DASH),
                    ResultRow("Operator step", synthetic.string("operator_step") ?: EM_DASH),
                    ResultRow("Evidence", synthetic.string("evidence") ?: EM_DASH),
                ),
            )
            val payload = synthetic.obj("planned_api_payload")
            if (payload != null) {
                val payloadRows = flattenPayload("", payload)
                if (payloadRows.isNotEmpty()) groups += ResultGroup("Planned API payload", payloadRows)
            }
        }

        return StepOutcome(headline = headline, groups = groups, notes = notes)
    }

    /** The failing error.detail.checks of a failed render/verify job, as rows (empty when there is none). */
    fun errorChecks(job: Job): List<CheckRow> =
        job.error?.detail?.objects("checks")?.map(::checkRow)?.filter { !it.ok }.orEmpty()

    /** The library envelope of a failed upload job (error.detail.upload), or null. */
    fun uploadFailure(job: Job): JsonObject? = job.error?.detail?.obj("upload")

    /** Turns a snake_case gateway name into sentence-case words. */
    fun nameInWords(raw: String): String {
        val parts = raw.split('_', '-', '.', ' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        return parts.mapIndexed { index, part ->
            if (index == 0) part.replaceFirstChar { it.uppercase() } else part.lowercase()
        }.joinToString(" ")
    }
}

// --- Shared formatting. Every missing number is "—"; a value is never invented. ---

private const val EM_DASH = "—"
private const val MINUS = "−"

private fun notFinished(step: String, job: Job): StepOutcome {
    val reason = job.error?.message?.takeIf { it.isNotBlank() } ?: "the gateway did not explain why"
    return StepOutcome(
        headline = "$step did not finish: $reason",
        failed = true,
        failedChecks = PipelineResults.errorChecks(job),
    )
}

private fun JsonObject.number(key: String): Double? = double(key) ?: long(key)?.toDouble()

private fun JsonObject.integral(key: String): Long? = long(key) ?: double(key)?.toLong()

private fun decimal(value: Double): String = String.format(Locale.US, "%.1f", value)

private fun plainDecimal(value: Double): String {
    if (abs(value - value.roundToLong()) < 1e-9) return value.roundToLong().toString()
    return String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')
}

private fun durationLabel(seconds: Double?): String {
    if (seconds == null || seconds.isNaN() || seconds.isInfinite()) return EM_DASH
    val total = seconds.coerceAtLeast(0.0)
    val whole = floor(total).toLong()
    val minutes = whole / 60
    val secs = whole % 60
    return "$minutes:${secs.toString().padStart(2, '0')} · ${decimal(total)} s"
}

private fun secondsLabel(seconds: Double?): String {
    if (seconds == null || seconds.isNaN() || seconds.isInfinite()) return EM_DASH
    return "${decimal(seconds)} s"
}

private fun bytesLabel(bytes: Long?): String {
    if (bytes == null || bytes < 0) return EM_DASH
    return when {
        bytes >= 1_000_000_000 -> "${decimal(bytes / 1_000_000_000.0)} GB"
        bytes >= 1_000_000 -> "${decimal(bytes / 1_000_000.0)} MB"
        bytes >= 1_000 -> "${decimal(bytes / 1_000.0)} KB"
        else -> "$bytes B"
    }
}

private fun bitRateLabel(bitsPerSecond: Long?): String {
    if (bitsPerSecond == null || bitsPerSecond <= 0) return EM_DASH
    return "${(bitsPerSecond / 1000.0).roundToLong()} kbit/s"
}

private fun sampleRateLabel(hertz: Long?): String {
    if (hertz == null || hertz <= 0) return EM_DASH
    val kHz = hertz / 1000.0
    val text = if (abs(kHz - kHz.roundToLong()) < 1e-9) {
        kHz.roundToLong().toString()
    } else {
        plainDecimal(kHz)
    }
    return "$text kHz"
}

private fun channelsLabel(channels: Long?): String {
    if (channels == null || channels <= 0) return EM_DASH
    return if (channels == 1L) "1 channel" else "$channels channels"
}

private fun frameRateLabel(raw: String?): String {
    if (raw.isNullOrBlank()) return EM_DASH
    val parts = raw.split('/')
    if (parts.size == 2) {
        val numerator = parts[0].toDoubleOrNull()
        val denominator = parts[1].toDoubleOrNull()
        if (numerator != null && denominator != null && denominator != 0.0) {
            val fps = numerator / denominator
            if (!fps.isNaN() && !fps.isInfinite()) return "${plainDecimal(fps)} fps"
        }
    }
    return raw
}

private fun codecLabel(stream: JsonObject): String {
    val name = stream.string("codec_name")?.takeIf { it.isNotBlank() } ?: return EM_DASH
    val profile = stream.string("profile")?.takeIf { it.isNotBlank() }
    return if (profile == null) name else "$name ($profile)"
}

private fun dimensionsOrNull(width: Long?, height: Long?): String? =
    if (width != null && height != null) "$width × $height" else null

private fun streamDimensions(stream: JsonObject?): String {
    if (stream == null) return EM_DASH
    val width = stream.integral("width")
    val height = stream.integral("height")
    val base = dimensionsOrNull(width, height) ?: return EM_DASH
    val rotation = stream.integral("rotation")?.toInt()
    return if ((rotation == 90 || rotation == 270) && width != null && height != null) {
        "$base → $height × $width displayed"
    } else {
        base
    }
}

private fun loudnessLabel(value: Double?, unit: String): String {
    if (value == null || value.isNaN() || value.isInfinite()) return EM_DASH
    val sign = if (value < 0) MINUS else ""
    return "$sign${decimal(abs(value))} $unit"
}

private fun shortChecksum(sha256: String?): String {
    if (sha256.isNullOrBlank()) return EM_DASH
    return if (sha256.length > 12) "${sha256.take(12)}…" else sha256
}

private fun firstLine(text: String?): String {
    val line = text?.lineSequence()?.firstOrNull()?.trim()
    return line?.takeIf { it.isNotBlank() } ?: EM_DASH
}

private fun clipText(text: String, maxChars: Int): String =
    if (text.length <= maxChars) text else text.take((maxChars - 1).coerceAtLeast(0)) + "…"

private fun singleLine(text: String, maxChars: Int): String {
    val oneLine = text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", " · ")
    return clipText(oneLine, maxChars)
}

private fun chapterLine(chapter: JsonObject): String? {
    val time = chapter.string("time")?.takeIf { it.isNotBlank() }
        ?: chapter.number("seconds")?.let(::chapterTime)
    val title = chapter.string("title")?.takeIf { it.isNotBlank() }
    return when {
        time != null && title != null -> "$time $title"
        time != null -> time
        title != null -> title
        else -> null
    }
}

private fun chapterTime(seconds: Double): String {
    val whole = floor(seconds.coerceAtLeast(0.0)).toLong()
    return "${(whole / 60).toString().padStart(2, '0')}:${(whole % 60).toString().padStart(2, '0')}"
}

private fun limitLabel(limit: Long?): String = if (limit == null) "not enforced" else "$limit characters"

private fun trimmedCountLabel(count: Int): String =
    if (count == 1) "1 field trimmed to the platform limit" else "$count fields trimmed to the platform limit"

private fun assetsLabel(count: Int?): String = when {
    count == null -> EM_DASH
    count == 1 -> "1 asset"
    else -> "$count assets"
}

private fun checksPassedLabel(count: Int): String =
    if (count == 1) "1 check passed" else "$count checks passed"

private fun yesNo(value: Boolean?): String = when (value) {
    true -> "Yes"
    false -> "No"
    null -> EM_DASH
}

private fun checkRow(check: JsonObject): CheckRow = CheckRow(
    name = check.string("name").orEmpty(),
    ok = check.bool("ok") == true,
    skipped = check.bool("skipped") == true,
    detail = check.string("detail").orEmpty(),
)

private fun elementText(element: JsonElement?): String = when (element) {
    null, is JsonNull -> EM_DASH
    is JsonPrimitive -> element.content
    is JsonObject -> element.toString()
    is JsonArray -> element.joinToString(", ") { elementText(it) }
}

private fun requestLine(request: JsonObject): String? {
    val method = request.string("method")?.takeIf { it.isNotBlank() }
    val url = request.string("url")?.takeIf { it.isNotBlank() }
    val purpose = request.string("purpose")?.takeIf { it.isNotBlank() }
    val head = listOfNotNull(method, url).joinToString(" ")
    if (head.isBlank() && purpose == null) return null
    val line = buildString {
        append(head)
        if (purpose != null) {
            if (isNotEmpty()) append(" — ")
            append(purpose)
        }
        // Header values are never rendered; authorization is acknowledged without its value.
        val headers = request.obj("headers")
        if (headers != null && headers.keys.any { it.equals("Authorization", ignoreCase = true) }) {
            append(" · Authorization: <redacted>")
        }
    }
    return line
}

private fun flattenPayload(prefix: String, payload: JsonObject): List<ResultRow> = buildList {
    for ((key, value) in payload.entries) {
        val path = if (prefix.isEmpty()) key else "$prefix.$key"
        if (value is JsonObject) {
            addAll(flattenPayload(path, value))
        } else {
            add(ResultRow(path, "$path = ${payloadText(value)}"))
        }
    }
}

private fun payloadText(element: JsonElement): String = when (element) {
    is JsonNull -> "null"
    is JsonPrimitive -> element.content
    else -> element.toString()
}
