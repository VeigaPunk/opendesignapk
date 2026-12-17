package com.opdapk.feature.design

import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import com.opdapk.core.network.GatewayException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.time.Instant
import java.time.ZoneId

/**
 * Paths under `/v1/od` used by the automations hub and the design-system importer. `OdPaths` owns
 * the older routes; the newer automation and import routes live here so this feature's screens have
 * one typed place for them without widening the shared module.
 */
internal object AutomationPaths {
    const val AUTOMATION_TEMPLATES = "/automation-templates"
    const val AUTOMATION_PROPOSALS = "/automation-proposals"
    const val DESIGN_SYSTEM_IMPORT = "/design-systems/import"

    fun automationTemplate(id: String): String = "/automation-templates/$id"
    fun routine(id: String): String = "/routines/$id"
    fun routineRuns(id: String): String = "/routines/$id/runs"
    fun proposal(id: String): String = "/automation-proposals/$id"
    fun proposalApply(id: String): String = "/automation-proposals/$id/apply"
    fun proposalReject(id: String): String = "/automation-proposals/$id/reject"
}

// --- Routines ------------------------------------------------------------------------------------

internal sealed interface RoutineSchedule {
    data class Hourly(val minute: Int) : RoutineSchedule
    data class Daily(val time: String, val timezone: String) : RoutineSchedule
    data class Weekdays(val time: String, val timezone: String) : RoutineSchedule
    data class Weekly(val time: String, val timezone: String, val weekday: Int) : RoutineSchedule
    data object Unknown : RoutineSchedule
}

internal data class RoutineTarget(
    val mode: String = "",
    val projectId: String? = null,
)

internal data class RoutineRun(
    val id: String = "",
    val routineId: String = "",
    val trigger: String = "",
    val status: String = "",
    val projectId: String? = null,
    val conversationId: String? = null,
    val agentRunId: String? = null,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val summary: String? = null,
    val error: String? = null,
    val errorCode: String? = null,
)

internal data class AutomationRoutine(
    val id: String = "",
    val name: String = "",
    val prompt: String = "",
    val schedule: RoutineSchedule = RoutineSchedule.Unknown,
    val target: RoutineTarget = RoutineTarget(),
    val enabled: Boolean = true,
    val nextRunAt: Long? = null,
    val lastRun: RoutineRun? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
)

internal fun parseRoutineSchedule(raw: JsonObject?): RoutineSchedule {
    if (raw == null) return RoutineSchedule.Unknown
    return when (raw.string("kind")?.trim()?.lowercase()) {
        "hourly" -> RoutineSchedule.Hourly(
            minute = (raw.int("minute") ?: 0).coerceIn(0, 59),
        )

        "daily" -> RoutineSchedule.Daily(
            time = routineTimeText(raw.string("time")),
            timezone = raw.string("timezone")?.trim().orEmpty(),
        )

        "weekdays" -> RoutineSchedule.Weekdays(
            time = routineTimeText(raw.string("time")),
            timezone = raw.string("timezone")?.trim().orEmpty(),
        )

        "weekly" -> RoutineSchedule.Weekly(
            time = routineTimeText(raw.string("time")),
            timezone = raw.string("timezone")?.trim().orEmpty(),
            weekday = (raw.int("weekday") ?: 0).coerceIn(0, 6),
        )

        else -> RoutineSchedule.Unknown
    }
}

private fun routineTimeText(raw: String?): String =
    raw?.trim()?.takeIf { it.isNotEmpty() } ?: "09:00"

internal fun parseRoutineTarget(raw: JsonObject?): RoutineTarget {
    if (raw == null) return RoutineTarget()
    return RoutineTarget(
        mode = raw.string("mode")?.trim().orEmpty(),
        projectId = raw.string("projectId")?.takeIf { it.isNotBlank() },
    )
}

internal fun parseRoutineRun(raw: JsonObject): RoutineRun = RoutineRun(
    id = raw.string("id") ?: raw.string("runId").orEmpty(),
    routineId = raw.string("routineId").orEmpty(),
    trigger = raw.string("trigger").orEmpty(),
    status = raw.string("status").orEmpty(),
    projectId = raw.string("projectId")?.takeIf { it.isNotBlank() },
    conversationId = raw.string("conversationId")?.takeIf { it.isNotBlank() },
    agentRunId = raw.string("agentRunId")?.takeIf { it.isNotBlank() },
    startedAt = parseTimestamp(raw["startedAt"]),
    completedAt = parseTimestamp(raw["completedAt"]),
    summary = raw.string("summary")?.takeIf { it.isNotBlank() },
    error = raw.string("error")?.takeIf { it.isNotBlank() },
    errorCode = raw.string("errorCode")?.takeIf { it.isNotBlank() },
)

internal fun parseRoutine(raw: JsonObject): AutomationRoutine = AutomationRoutine(
    id = raw.string("id").orEmpty(),
    name = raw.string("name")?.takeIf { it.isNotBlank() }
        ?: raw.string("title")?.takeIf { it.isNotBlank() }
        ?: raw.string("id").orEmpty(),
    prompt = raw.string("prompt").orEmpty(),
    schedule = parseRoutineSchedule(raw.obj("schedule")),
    target = parseRoutineTarget(raw.obj("target")),
    enabled = raw.bool("enabled") ?: true,
    nextRunAt = parseTimestamp(raw["nextRunAt"]),
    lastRun = raw.obj("lastRun")?.let(::parseRoutineRun),
    createdAt = parseTimestamp(raw["createdAt"]),
    updatedAt = parseTimestamp(raw["updatedAt"]),
)

internal fun parseRoutinesResponse(element: JsonElement?): List<AutomationRoutine> {
    val array = when (element) {
        is JsonArray -> element
        is JsonObject -> element.array("routines")
        else -> null
    } ?: return emptyList()
    return array.mapNotNull { it as? JsonObject }
        .map(::parseRoutine)
        .filter { it.id.isNotBlank() }
}

internal fun parseRoutineResponse(element: JsonElement?): AutomationRoutine? {
    val outer = element as? JsonObject ?: return null
    val inner = outer.obj("routine")
        ?: outer.takeIf { it.string("id")?.isNotBlank() == true || it.string("name") != null }
        ?: return null
    return parseRoutine(inner).takeIf { it.id.isNotBlank() || inner.string("name") != null }
}

internal fun parseRoutineRuns(element: JsonElement?): List<RoutineRun> {
    val array = when (element) {
        is JsonArray -> element
        is JsonObject -> element.array("runs")
        else -> null
    } ?: return emptyList()
    return array.mapNotNull { it as? JsonObject }.map(::parseRoutineRun)
}

internal fun weekdayName(weekday: Int): String = when (weekday) {
    0 -> "Sunday"
    1 -> "Monday"
    2 -> "Tuesday"
    3 -> "Wednesday"
    4 -> "Thursday"
    5 -> "Friday"
    6 -> "Saturday"
    else -> "Day $weekday"
}

internal fun formatRoutineSchedule(schedule: RoutineSchedule): String = when (schedule) {
    is RoutineSchedule.Hourly -> {
        val minute = schedule.minute.coerceIn(0, 59).toString().padStart(2, '0')
        "Hourly at :$minute"
    }

    is RoutineSchedule.Daily -> {
        val zone = schedule.timezone.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
        "Daily at ${schedule.time}$zone"
    }

    is RoutineSchedule.Weekdays -> {
        val zone = schedule.timezone.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
        "Weekdays at ${schedule.time}$zone"
    }

    is RoutineSchedule.Weekly -> {
        val zone = schedule.timezone.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
        "Weekly ${weekdayName(schedule.weekday)} at ${schedule.time}$zone"
    }

    RoutineSchedule.Unknown -> "Schedule unavailable"
}

internal fun formatRoutineTarget(target: RoutineTarget): String = when (target.mode) {
    "create_each_run" -> "New project each run"
    "reuse" -> target.projectId?.takeIf { it.isNotBlank() }?.let { "Reuse project $it" } ?: "Reuse a project"
    else -> target.mode.ifBlank { "No target" }
}

internal fun formatRoutineLastRun(
    run: RoutineRun?,
    timeText: (Long?) -> String? = ::formatTime,
): String {
    if (run == null) return "Never run"
    val parts = mutableListOf<String>()
    parts += run.status.takeIf { it.isNotBlank() } ?: "Unknown status"
    val time = timeText(run.startedAt) ?: timeText(run.completedAt)
    if (time != null) parts += time
    val failure = run.error?.takeIf { it.isNotBlank() }
        ?: run.errorCode?.takeIf { it.isNotBlank() }
    if (failure != null) parts += failure
    return parts.joinToString(" · ")
}

internal fun formatRoutineNextRun(
    nextRunAt: Long?,
    timeText: (Long?) -> String? = ::formatTime,
): String = timeText(nextRunAt) ?: "Not scheduled"

// --- Routine form, validation and request bodies --------------------------------------------------

internal enum class RoutineScheduleKind(val label: String) {
    Hourly("Hourly"),
    Daily("Daily"),
    Weekdays("Weekdays"),
    Weekly("Weekly"),
}

internal data class RoutineForm(
    val name: String = "",
    val prompt: String = "",
    val kind: RoutineScheduleKind = RoutineScheduleKind.Daily,
    val minute: String = "0",
    val time: String = "09:00",
    val timezone: String = ZoneId.systemDefault().id,
    val weekday: Int = 1,
)

private val ROUTINE_TIME = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")

internal fun isValidRoutineTime(time: String): Boolean = ROUTINE_TIME.matches(time.trim())

internal fun validateRoutineForm(form: RoutineForm): String? {
    if (form.name.isBlank()) return "Enter a name for the routine."
    if (form.prompt.isBlank()) return "Enter the prompt the routine runs."
    return when (form.kind) {
        RoutineScheduleKind.Hourly -> {
            val minute = form.minute.trim()
            val value = minute.toIntOrNull()
            if (!Regex("^[0-9]{1,2}$").matches(minute) || value == null || value !in 0..59) {
                "Enter a minute from 0 to 59."
            } else {
                null
            }
        }

        else -> {
            if (!isValidRoutineTime(form.time)) {
                return "Enter the time as HH:MM (24-hour), for example 09:00."
            }
            val zone = form.timezone.trim()
            if (zone.isEmpty()) return "Enter a time zone such as Europe/London."
            if (runCatching { ZoneId.of(zone) }.isFailure) {
                return "Use a time zone name such as Europe/London."
            }
            if (form.kind == RoutineScheduleKind.Weekly && form.weekday !in 0..6) {
                "Choose a weekday from Sunday to Saturday."
            } else {
                null
            }
        }
    }
}

internal fun buildRoutineCreateBody(form: RoutineForm): JsonObject {
    val schedule = when (form.kind) {
        RoutineScheduleKind.Hourly -> buildJsonObject {
            put("kind", "hourly")
            put("minute", form.minute.trim().toInt())
        }

        RoutineScheduleKind.Daily -> buildJsonObject {
            put("kind", "daily")
            put("time", form.time.trim())
            put("timezone", form.timezone.trim())
        }

        RoutineScheduleKind.Weekdays -> buildJsonObject {
            put("kind", "weekdays")
            put("time", form.time.trim())
            put("timezone", form.timezone.trim())
        }

        RoutineScheduleKind.Weekly -> buildJsonObject {
            put("kind", "weekly")
            put("time", form.time.trim())
            put("timezone", form.timezone.trim())
            put("weekday", form.weekday)
        }
    }
    return buildJsonObject {
        put("name", form.name.trim())
        put("prompt", form.prompt.trim())
        put("schedule", schedule)
        put("target", buildJsonObject { put("mode", "create_each_run") })
        put("enabled", true)
    }
}

internal fun buildRoutineEnabledPatch(enabled: Boolean): JsonObject = buildJsonObject {
    put("enabled", enabled)
}

// --- Automation templates ------------------------------------------------------------------------

internal data class AutomationTemplateStage(
    val id: String = "",
    val kind: String = "",
    val title: String = "",
    val description: String? = null,
)

internal data class AutomationTemplate(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val purpose: String = "",
    val triggerKinds: List<String> = emptyList(),
    val sourceKinds: List<String> = emptyList(),
    val stages: List<AutomationTemplateStage> = emptyList(),
    val outputSinks: List<String> = emptyList(),
    val reviewPolicy: String = "",
    val tokenCompression: String = "",
    val tags: List<String> = emptyList(),
)

internal fun parseAutomationTemplate(raw: JsonObject): AutomationTemplate = AutomationTemplate(
    id = raw.string("id").orEmpty(),
    title = raw.string("title")?.takeIf { it.isNotBlank() } ?: raw.string("id").orEmpty(),
    description = raw.string("description").orEmpty(),
    purpose = raw.string("purpose").orEmpty(),
    triggerKinds = raw.strings("triggerKinds"),
    sourceKinds = raw.strings("sourceKinds"),
    stages = raw.objects("stages").map { stage ->
        AutomationTemplateStage(
            id = stage.string("id").orEmpty(),
            kind = stage.string("kind").orEmpty(),
            title = stage.string("title").orEmpty(),
            description = stage.string("description")?.takeIf { it.isNotBlank() },
        )
    },
    outputSinks = raw.strings("outputSinks"),
    reviewPolicy = raw.string("reviewPolicy").orEmpty(),
    tokenCompression = raw.string("tokenCompression").orEmpty(),
    tags = raw.strings("tags"),
)

internal fun parseAutomationTemplates(element: JsonElement?): List<AutomationTemplate> {
    val array = when (element) {
        is JsonArray -> element
        is JsonObject -> element.array("templates")
        else -> null
    } ?: return emptyList()
    return array.mapNotNull { it as? JsonObject }.map(::parseAutomationTemplate)
}

/** `GET /automation-templates/{id}` answers `{template}`; a bare template object is accepted too. */
internal fun parseAutomationTemplateResponse(element: JsonElement?): AutomationTemplate? {
    val outer = element as? JsonObject ?: return null
    val inner = outer.obj("template")
        ?: outer.takeIf { it.string("id")?.isNotBlank() == true || it.string("title") != null }
        ?: return null
    return parseAutomationTemplate(inner).takeIf { it.id.isNotBlank() }
}

internal fun filterAutomationTemplates(
    templates: List<AutomationTemplate>,
    query: String,
): List<AutomationTemplate> {
    val term = query.trim()
    if (term.isEmpty()) return templates
    return templates.filter { template ->
        (listOf(
            template.title,
            template.description,
            template.purpose,
            template.reviewPolicy,
            template.tokenCompression,
        ) + template.tags + template.triggerKinds + template.sourceKinds + template.outputSinks)
            .any { it.contains(term, ignoreCase = true) }
    }
}

// --- Automation proposals ------------------------------------------------------------------------

internal data class ProposalPatch(
    val format: String? = null,
    val before: String? = null,
    val after: String? = null,
    val diffSummary: String? = null,
)

internal data class AutomationProposal(
    val id: String = "",
    val title: String = "",
    val summary: String = "",
    val targetKind: String = "",
    val action: String = "",
    val status: String = "",
    val reviewPolicy: String = "",
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val updatedAtRaw: String? = null,
    val sourcePacketIds: List<String> = emptyList(),
    val targetRef: String? = null,
    val patch: ProposalPatch = ProposalPatch(),
    val confidence: Double? = null,
) {
    val isPending: Boolean get() = status == "pending-review" || status == "draft"
}

private fun JsonElement?.textValue(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> content
    else -> toString()
}

internal fun parseProposal(raw: JsonObject): AutomationProposal {
    val updatedElement = raw["updatedAt"]
    val createdElement = raw["createdAt"]
    val patch = raw.obj("patch")?.let { patch ->
        ProposalPatch(
            format = patch.string("format")?.takeIf { it.isNotBlank() },
            before = patch["before"].textValue(),
            after = patch["after"].textValue(),
            diffSummary = patch.string("diffSummary")?.takeIf { it.isNotBlank() },
        )
    } ?: ProposalPatch()
    return AutomationProposal(
        id = raw.string("id").orEmpty(),
        title = raw.string("title")?.takeIf { it.isNotBlank() } ?: raw.string("id").orEmpty(),
        summary = raw.string("summary").orEmpty(),
        targetKind = raw.string("targetKind").orEmpty(),
        action = raw.string("action").orEmpty(),
        status = raw.string("status").orEmpty(),
        reviewPolicy = raw.string("reviewPolicy").orEmpty(),
        createdAt = parseTimestamp(createdElement),
        updatedAt = parseTimestamp(updatedElement),
        updatedAtRaw = (updatedElement as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() },
        sourcePacketIds = raw.strings("sourcePacketIds"),
        targetRef = raw.string("targetRef")?.takeIf { it.isNotBlank() },
        patch = patch,
        confidence = raw.double("confidence"),
    )
}

internal fun parseAutomationProposals(element: JsonElement?): List<AutomationProposal> {
    val array = when (element) {
        is JsonArray -> element
        is JsonObject -> element.array("proposals")
        else -> null
    } ?: return emptyList()
    return array.mapNotNull { it as? JsonObject }
        .map(::parseProposal)
        .filter { it.id.isNotBlank() }
}

internal fun parseProposalResponse(element: JsonElement?): AutomationProposal? {
    val outer = element as? JsonObject ?: return null
    val inner = outer.obj("proposal")
        ?: outer.takeIf { it.string("id")?.isNotBlank() == true || it.string("title") != null }
        ?: return null
    return parseProposal(inner).takeIf { it.id.isNotBlank() || inner.string("title") != null }
}

internal fun formatProposalTimestamp(
    updatedAt: Long?,
    raw: String? = null,
    timeText: (Long?) -> String? = ::formatTime,
): String? {
    timeText(updatedAt)?.let { return it }
    return raw?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun buildProposalApplyBody(): JsonObject = JsonObject(emptyMap())

internal fun buildProposalRejectBody(reason: String): JsonObject {
    val trimmed = reason.trim()
    return if (trimmed.isEmpty()) {
        JsonObject(emptyMap())
    } else {
        buildJsonObject { put("reason", trimmed) }
    }
}

// --- Timestamps ----------------------------------------------------------------------------------

internal fun parseTimestamp(element: JsonElement?): Long? = when (element) {
    is JsonPrimitive -> if (element.isString) parseTimestampText(element.content) else element.longOrNull
    else -> null
}

internal fun parseTimestampText(text: String?): Long? {
    val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    value.toLongOrNull()?.let { return it.takeIf { millis -> millis > 0 } }
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()?.takeIf { it > 0 }
}

// --- Design-system import ------------------------------------------------------------------------

internal enum class DesignSystemImportSource(val label: String, val apiValue: String) {
    GitHub("GitHub", "github"),
    Shadcn("shadcn", "shadcn"),
    Local("Local folder", "local"),
}

internal data class DesignSystemImportForm(
    val source: DesignSystemImportSource = DesignSystemImportSource.GitHub,
    val url: String = "",
    val branch: String = "",
    val reference: String = "",
    val baseDir: String = "",
    val name: String = "",
)

internal fun isValidGitHubRepoUrl(value: String): Boolean {
    val text = value.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() }) return false
    val uri = runCatching { URI(text) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase() != "https") return false
    if (uri.host?.lowercase() != "github.com") return false
    if (uri.userInfo != null || uri.port != -1 || uri.query != null || uri.fragment != null) return false
    val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
    return segments.size == 2
}

internal fun isValidShadcnReference(value: String): Boolean {
    val text = value.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() }) return false
    val lower = text.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://")) {
        val uri = runCatching { URI(text) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }
    val parts = text.split('/')
    return parts.size == 3 && parts.all { it.isNotBlank() }
}

internal fun validateDesignSystemImportForm(form: DesignSystemImportForm): String? = when (form.source) {
    DesignSystemImportSource.GitHub -> when {
        form.url.isBlank() ->
            "Enter the GitHub repository URL, for example https://github.com/owner/repo."
        !isValidGitHubRepoUrl(form.url) ->
            "Enter a GitHub URL in the form https://github.com/owner/repo."
        else -> null
    }

    DesignSystemImportSource.Shadcn -> when {
        form.reference.isBlank() -> "Enter a shadcn registry URL or owner/repo/item."
        !isValidShadcnReference(form.reference) -> "Enter a shadcn registry URL or owner/repo/item."
        else -> null
    }

    DesignSystemImportSource.Local -> when {
        form.baseDir.isBlank() ->
            "Enter the folder's absolute path on the computer running the design service."
        !form.baseDir.isHostAbsolutePath() ->
            "That path is not absolute. Start it at the computer's disk root, for example /srv/system."
        else -> null
    }
}

internal fun buildDesignSystemImportBody(form: DesignSystemImportForm): JsonObject = buildJsonObject {
    put("source", form.source.apiValue)
    when (form.source) {
        DesignSystemImportSource.GitHub -> {
            put("url", form.url.trim())
            form.branch.trim().takeIf { it.isNotEmpty() }?.let { put("branch", it) }
        }

        DesignSystemImportSource.Shadcn -> put("reference", form.reference.trim())
        DesignSystemImportSource.Local -> put("baseDir", form.baseDir.trim())
    }
    form.name.trim().takeIf { it.isNotEmpty() }?.let { put("name", it) }
}

internal fun designSystemImportError(error: Throwable): String {
    val gateway = error as? GatewayException ?: return describe(error)
    if (gateway.isUnauthorized) return describe(gateway)
    val lower = gateway.message.trim().lowercase()
    return when {
        "local project path was not found" in lower ->
            "That folder was not found on the computer running the design service. Check the path and try again."

        "local project path must be absolute" in lower ->
            "That path is not absolute. Start it at the computer's disk root, for example /srv/system."

        "local project path must be a directory" in lower ->
            "That path is not a folder. Choose a folder on the computer running the design service."

        "local project path cannot be a filesystem root" in lower ->
            "Choose a folder inside the disk root, not the root itself."

        "cannot import opendesign runtime data" in lower ->
            "That folder is Open Design's own data folder. Choose a different folder."

        "a shadcn registry reference is required" in lower ->
            "Enter a shadcn registry URL or owner/repo/item."

        "github" in lower && ("url" in lower || "repository" in lower || "github.com" in lower) ->
            "Enter a GitHub URL in the form https://github.com/owner/repo."

        else -> describe(gateway)
    }
}
