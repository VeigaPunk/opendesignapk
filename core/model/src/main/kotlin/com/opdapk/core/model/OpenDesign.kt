package com.opdapk.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Open Design payloads come from a daemon whose field set drifts, so every type here wraps the raw
 * JSON object and reads the fields that matter with typed accessors. Nothing throws on a shape the
 * daemon adds or drops; unknown data stays in [raw] for detail screens.
 */
class OdProject(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val name: String get() = raw.string("name").orEmpty()
    val skillId: String? get() = raw.string("skillId")
    val designSystemId: String? get() = raw.string("designSystemId")
    val createdAt: Long get() = raw.long("createdAt") ?: 0L
    val updatedAt: Long get() = raw.long("updatedAt") ?: 0L
    val lastUserQueryAt: Long? get() = raw.long("lastUserQueryAt")
    val pendingPrompt: String? get() = raw.string("pendingPrompt")
    val customInstructions: String? get() = raw.string("customInstructions")
    val status: String? get() = raw.obj("status")?.string("value")
    val statusUpdatedAt: Long? get() = raw.obj("status")?.long("updatedAt")
    val statusRunId: String? get() = raw.obj("status")?.string("runId")
    val kind: String? get() = raw.obj("metadata")?.string("kind")
    val entryFile: String? get() = raw.obj("metadata")?.string("entryFile")
    val platform: String? get() = raw.obj("metadata")?.string("platform")
    val brandId: String? get() = raw.obj("metadata")?.string("brandId")

    val isActive: Boolean get() = status == "running" || status == "queued"

    override fun equals(other: Any?): Boolean = other is OdProject && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdProject(${id})"
}

/** `GET /v1/od/projects` → `{ projects: [...] }`. */
class OdProjects(val raw: JsonObject) {
    val projects: List<OdProject> get() = raw.objects("projects").map(::OdProject)
    val total: Int? get() = raw.int("total")
}

class OdProjectDetail(val raw: JsonObject) {
    val project: OdProject? get() = raw.obj("project")?.let(::OdProject)
    val resolvedDir: String? get() = raw.string("resolvedDir")
    val conversationId: String? get() = raw.string("conversationId")
}

class OdRun(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val projectId: String? get() = raw.string("projectId")
    val conversationId: String? get() = raw.string("conversationId")
    val status: String get() = raw.string("status").orEmpty()
    val createdAt: Long get() = raw.long("createdAt") ?: 0L
    val updatedAt: Long get() = raw.long("updatedAt") ?: 0L
    val startedAt: Long? get() = raw.long("startedAt")
    val terminalAt: Long? get() = raw.long("terminalAt")
    val cancelRequested: Boolean get() = raw.bool("cancelRequested") ?: false
    val error: String? get() = raw.string("error")
    val errorCode: String? get() = raw.string("errorCode")
    val retryable: Boolean? get() = raw.bool("retryable")
    val artifactCount: Int? get() = raw.int("artifactCount")
    val exitCode: Int? get() = raw.int("exitCode")

    val isActive: Boolean get() = status in setOf("queued", "running", "starting")
    val isTerminal: Boolean
        get() = status in setOf("succeeded", "failed", "canceled", "cancelled", "error", "interrupted")

    override fun equals(other: Any?): Boolean = other is OdRun && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdRun($id, $status)"
}

class OdRuns(val raw: JsonObject) {
    val runs: List<OdRun> get() = raw.objects("runs").map(::OdRun)
}

class OdDesignSystem(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val title: String get() = raw.string("title") ?: raw.string("name").orEmpty()
    val category: String? get() = raw.string("category")
    val summary: String? get() = raw.string("summary")
    val swatches: List<String> get() = raw.strings("swatches")
    val status: String? get() = raw.string("status")
    val isEditable: Boolean get() = raw.bool("isEditable") ?: false
    val projectId: String? get() = raw.string("projectId")

    override fun equals(other: Any?): Boolean = other is OdDesignSystem && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdDesignSystem($id)"
}

class OdDesignSystems(val raw: JsonObject) {
    val designSystems: List<OdDesignSystem> get() = raw.objects("designSystems").map(::OdDesignSystem)
}

/** A catalogue entry (skills, plugins, templates, brands) reduced to the fields every list needs. */
class OdCatalogItem(val raw: JsonObject) {
    val id: String get() = raw.string("id") ?: raw.string("slug") ?: raw.string("name").orEmpty()
    val title: String
        get() = raw.string("title") ?: raw.string("name") ?: raw.string("label") ?: raw.string("slug") ?: id
    val description: String? get() = raw.string("description") ?: raw.string("summary")
    val category: String? get() = raw.string("category") ?: raw.string("kind")
    val icon: String? get() = raw.string("icon") ?: raw.string("emoji")
    val installed: Boolean? get() = raw.bool("installed")
    val enabled: Boolean? get() = raw.bool("enabled")

    override fun equals(other: Any?): Boolean = other is OdCatalogItem && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdCatalogItem($id)"
}

/** `GET /v1/od/<area>` where the daemon answers `{ <listKey>: [ ... ] }` or a bare array. */
class OdCatalog(val listKey: String, val raw: JsonElement) {
    val items: List<OdCatalogItem>
        get() {
            return catalogItems(raw, listKey)
        }

    /** Nested-list fallback: some catalog routes answer `{ items: [...] }`. */
    val itemsAny: List<OdCatalogItem>
        get() {
            val direct = catalogItems(raw, listKey)
            return if (direct.isEmpty()) catalogItems(raw, "items") else direct
        }
}

private fun catalogItems(element: JsonElement, listKey: String): List<OdCatalogItem> = when (element) {
    is JsonArray -> element.mapNotNull { it.asObject() }.map { OdCatalogItem(it) }
    is JsonObject -> element.objects(listKey).map { OdCatalogItem(it) }
    else -> emptyList()
}

/** `POST /v1/od/projects/:id/preview-scope` — capability URL a WebView loads without a bearer. */
@Serializable
data class OdPreviewScope(
    val scope: String = "",
    val url: String = "",
    val expiresAt: Long? = null,
)

/** `GET /v1/od/status` */
@Serializable
data class OdStatus(
    val reachable: Boolean = false,
    val daemonUrl: String? = null,
    val version: String? = null,
    val auth: Boolean = false,
)

/** `POST /v1/od/clip` body. */
@Serializable
data class ClipRequest(
    val url: String,
    val title: String? = null,
    val html: String? = null,
    val selectionHtml: String? = null,
    val target: ClipTarget = ClipTarget(),
)

@Serializable
data class ClipTarget(
    val projectId: String? = null,
    val newProjectName: String? = null,
    val asBrand: Boolean? = null,
)

/** `POST /v1/od/projects/:id/export` */
@Serializable
data class OdExportRequest(val format: String)

/**
 * Which export formats a gateway can deliver. A headless renderer produces `html`, `zip` and `mp4`
 * (an existing file only); `pdf`, `pptx` and `image` need the desktop renderer and answer
 * `not_configured` without it.
 */
object OdExportFormats {
    val headless: List<String> = listOf("html", "zip", "mp4")
    val desktopOnly: List<String> = listOf("pdf", "pptx", "image")
    val all: List<String> = headless + desktopOnly

    fun available(renderer: String?): List<String> = when (renderer) {
        "desktop" -> all
        "headless" -> headless
        else -> emptyList()
    }

    fun requiresDesktop(format: String): Boolean = format in desktopOnly
}
