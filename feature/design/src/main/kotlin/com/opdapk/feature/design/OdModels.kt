package com.opdapk.feature.design

import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Typed reads of the Open Design payloads this feature shows. Every accessor is total: a field the
 * daemon moved, dropped or typed differently reads as null or an empty list instead of throwing.
 */

/** One file of a project (`GET /projects/:id/files`). */
internal class OdFile(val raw: JsonObject) {
    val name: String get() = raw.string("name") ?: raw.string("path").orEmpty()
    val path: String get() = raw.string("path") ?: name
    val type: String? get() = raw.string("type")
    val size: Long? get() = raw.long("size") ?: raw.double("size")?.toLong()
    val mtime: Long? get() = raw.long("mtime") ?: raw.double("mtime")?.toLong()
    val kind: String? get() = raw.string("kind")
    val mime: String? get() = raw.string("mime")
    val artifactKind: String? get() = raw.string("artifactKind")
    val isDirectory: Boolean get() = type == "dir"

    /** True for a file a preview scope can address as its entry (HTML). */
    val isHtml: Boolean
        get() = name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true)

    val isVideo: Boolean get() = name.endsWith(".mp4", ignoreCase = true) || kind == "video"

    /**
     * True for a file a WebView can show as its main document. A preview capability serves the
     * file with its own content type, so an image loads directly instead of being decoded as text.
     */
    val isImage: Boolean
        get() = name.lowercase().let { lower ->
            lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".avif") ||
                lower.endsWith(".svg")
        }
}

internal fun JsonElement?.files(): List<OdFile> =
    (this as? JsonObject)?.objects("files")?.map(::OdFile).orEmpty()

/** One conversation of a project. */
internal class OdConversation(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val title: String? get() = raw.string("title")
    val sessionMode: String? get() = raw.string("sessionMode")
    val messageCount: Int get() = raw.int("messageCount") ?: 0
    val createdAt: Long get() = raw.long("createdAt") ?: 0L
    val updatedAt: Long get() = raw.long("updatedAt") ?: 0L
}

internal fun JsonElement?.conversations(): List<OdConversation> = when (val root = this) {
    is JsonObject -> root.objects("conversations").ifEmpty { root.objects("items") }.map(::OdConversation)
    is JsonArray -> root.mapNotNull { it as? JsonObject }.map(::OdConversation)
    else -> emptyList()
}

/** `{conversation: {...}}` from create/patch, or a bare conversation object. */
internal fun JsonElement?.conversation(): OdConversation? {
    val root = this as? JsonObject ?: return null
    val wrapped = root.obj("conversation")
    if (wrapped != null && wrapped.string("id") != null) return OdConversation(wrapped)
    return if (root.string("id") != null) OdConversation(root) else null
}

/** One message of a conversation transcript (`GET .../conversations/{cid}/messages`). */
internal class OdMessage(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val role: String get() = raw.string("role")?.lowercase().orEmpty()
    val content: String get() = raw.string("content").orEmpty()
    val agentId: String? get() = raw.string("agentId")
    val agentName: String? get() = raw.string("agentName")?.takeIf { it.isNotBlank() }
    val createdAt: Long? get() = raw.long("createdAt") ?: raw.double("createdAt")?.toLong()
    val runId: String? get() = raw.string("runId")?.takeIf { it.isNotBlank() }
    val runStatus: String? get() = raw.string("runStatus")?.takeIf { it.isNotBlank() }
    val producedFiles: List<String>
        get() = (raw["producedFiles"] as? JsonArray)?.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.takeIf { it.isString }?.content
                is JsonObject -> item.string("name") ?: item.string("path")
                else -> null
            }
        }.orEmpty()
    val isUser: Boolean get() = role == "user"
    val isAssistant: Boolean get() = role == "assistant"
    val roleLabel: String get() = when {
        isUser -> "You"
        isAssistant -> agentName ?: "Assistant"
        role.isBlank() -> "Message"
        else -> role.replaceFirstChar { it.uppercase() }
    }

    /** A copy of the whole message with edited text, so fields this app does not show survive a save. */
    fun withContent(text: String): JsonObject = JsonObject(raw + ("content" to JsonPrimitive(text)))
}

/**
 * Parses a transcript answer. The gateway normalizes to `{messages: [...]}`; a bare array, a
 * wrapped `{message}` or a single record is tolerated so mixed daemon shapes still render.
 */
internal fun JsonElement?.messages(): List<OdMessage> {
    val list = when (val root = this) {
        is JsonObject -> root["messages"] as? JsonArray
            ?: (root.obj("message")?.let { listOf(it) }?.let(::JsonArray))
            ?: if (root.string("role") != null) JsonArray(listOf(root)) else null
        is JsonArray -> root
        else -> null
    }
    return list?.mapNotNull { it as? JsonObject }?.map(::OdMessage).orEmpty()
}

/** `GET /projects/:id/text-preview/:name` — bounded text plus the metadata the editor needs. */
internal class OdFileTextPreview(val raw: JsonObject) {
    val text: String get() = raw.string("text").orEmpty()
    val truncated: Boolean get() = raw.bool("truncated") ?: false
    val size: Long? get() = raw.long("size") ?: raw.double("size")?.toLong()
    val limit: Int? get() = raw.int("limit")
    val mime: String? get() = raw.string("mime")?.takeIf { it.isNotBlank() }
    val kind: String? get() = raw.string("kind")?.lowercase()?.takeIf { it.isNotBlank() }
    val poweredPreviewRequired: Boolean get() = raw.obj("poweredPreview")?.bool("required") ?: false

    /** True for payloads an editor should never load as text. */
    val isBinary: Boolean
        get() {
            val m = mime?.lowercase().orEmpty()
            if (m.startsWith("image/") || m.startsWith("video/") || m.startsWith("audio/") ||
                m.startsWith("font/")
            ) {
                return true
            }
            if (m == "application/pdf" || m == "application/zip" || m == "application/octet-stream") {
                return true
            }
            return kind in BINARY_KINDS
        }

    /** Editable only when the whole file was returned and it is not a binary payload. */
    val editable: Boolean get() = !truncated && !isBinary

    private companion object {
        val BINARY_KINDS = setOf("binary", "image", "video", "audio", "font", "archive", "pdf")
    }
}

internal fun JsonElement?.fileTextPreview(): OdFileTextPreview =
    OdFileTextPreview((this as? JsonObject) ?: JsonObject(emptyMap()))

/** One recorded version of an HTML project file. */
internal class OdFileVersion(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val fileName: String? get() = raw.string("fileName")?.takeIf { it.isNotBlank() }
    val number: Int get() = raw.int("version") ?: 0
    val label: String? get() = raw.string("label")?.takeIf { it.isNotBlank() }
    val createdAt: Long? get() = raw.long("createdAt") ?: raw.double("createdAt")?.toLong()
    val source: String? get() = raw.string("source")?.takeIf { it.isNotBlank() }
    val prompt: String? get() = raw.string("prompt")?.takeIf { it.isNotBlank() }
    val size: Long? get() = raw.long("size") ?: raw.double("size")?.toLong()
    val current: Boolean get() = raw.bool("current") ?: false

    val title: String
        get() = label ?: if (number > 0) "Version $number" else "Version"

    val sourceLabel: String
        get() = source?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } ?: "Manual"
}

internal fun JsonElement?.fileVersions(): List<OdFileVersion> =
    (this as? JsonObject)?.objects("versions")?.map(::OdFileVersion).orEmpty()

internal fun JsonElement?.fileVersionContent(): String? =
    (this as? JsonObject)?.string("content")

internal fun JsonElement?.fileVersion(): OdFileVersion? =
    (this as? JsonObject)?.obj("version")?.let(::OdFileVersion)

internal fun JsonElement?.fileVersionWarning(): String? =
    (this as? JsonObject)?.obj("versionWarning")?.string("message")?.takeIf { it.isNotBlank() }

/** One entry of `GET /run-notices?after=`. */
internal class OdRunNotice(val raw: JsonObject) {
    val seq: Long get() = raw.long("seq") ?: 0L
    val runId: String get() = raw.string("runId").orEmpty()
    val projectId: String? get() = raw.string("projectId")?.takeIf { it.isNotBlank() }
    val projectName: String? get() = raw.string("projectName")?.takeIf { it.isNotBlank() }
    val conversationId: String? get() = raw.string("conversationId")?.takeIf { it.isNotBlank() }
    val kind: String get() = raw.string("kind").orEmpty()
    val at: Long get() = raw.long("at") ?: 0L

    val label: String
        get() = when (kind) {
            "awaiting_input" -> "Needs your reply"
            "new_reply" -> "Finished"
            "failed" -> "Failed"
            else -> kind.replace('_', ' ').replaceFirstChar { it.uppercase() }.ifBlank { "Update" }
        }
}

internal class OdRunNotices(val raw: JsonObject) {
    val epoch: String get() = raw.string("epoch").orEmpty()
    val latestSeq: Long get() = raw.long("latestSeq") ?: 0L
    val notices: List<OdRunNotice> get() = raw.objects("notices").map(::OdRunNotice)

    /** `"unavailable"` (no log wired) is not a real epoch; it never triggers a reset. */
    val hasRealEpoch: Boolean get() = epoch.isNotBlank() && epoch != "unavailable"
}

internal fun JsonElement?.runNotices(): OdRunNotices =
    OdRunNotices((this as? JsonObject) ?: JsonObject(emptyMap()))

/** `POST /projects/:id/figma/import` inventory. */
internal class OdFigmaInventory(val raw: JsonObject) {
    val decoded: Boolean get() = raw.bool("decoded") ?: false
    val source: String? get() = raw.string("source")?.takeIf { it.isNotBlank() }
    val nodeCount: Int get() = raw.int("nodeCount") ?: 0
    val pageCount: Int get() = raw.int("pageCount") ?: 0
    val frameCount: Int get() = raw.int("frameCount") ?: 0
    val componentCount: Int get() = raw.int("componentCount") ?: 0
    val assetCount: Int get() = raw.int("assetCount") ?: 0
    val hasThumbnail: Boolean get() = raw.bool("hasThumbnail") ?: false
    val warnings: List<String> get() = raw.strings("warnings").filter { it.isNotBlank() }

    val summary: String
        get() = buildList {
            add(if (decoded) "Decoded" else "Partially decoded")
            add("$pageCount page" + if (pageCount == 1) "" else "s")
            add("$frameCount frame" + if (frameCount == 1) "" else "s")
            add("$componentCount component" + if (componentCount == 1) "" else "s")
            add("$assetCount asset" + if (assetCount == 1) "" else "s")
        }.joinToString(" · ")
}

internal class OdFigmaImport(val raw: JsonObject) {
    val snapshotDir: String? get() = raw.string("snapshotDir")?.takeIf { it.isNotBlank() }
    val files: List<String> get() = raw.strings("files").filter { it.isNotBlank() }
    val inventory: OdFigmaInventory? get() = raw.obj("inventory")?.let(::OdFigmaInventory)
    val contextPath: String? get() = raw.string("contextPath")?.takeIf { it.isNotBlank() }
    val thumbnailPath: String? get() = raw.string("thumbnailPath")?.takeIf { it.isNotBlank() }
    val suggestedPrompt: String? get() = raw.string("suggestedPrompt")?.takeIf { it.isNotBlank() }
    val label: String? get() = raw.string("label")?.takeIf { it.isNotBlank() }
}

/** Accepts the bare result, `{import: ...}` or `{result: ...}` from the gateway. */
internal fun JsonElement?.figmaImport(): OdFigmaImport {
    val root = this as? JsonObject ?: JsonObject(emptyMap())
    val inner = root.obj("import") ?: root.obj("result") ?: root
    return OdFigmaImport(inner)
}

/** `GET|PUT /projects/:id/tabs` — the daemon's saved workspace tab state. */
internal class OdProjectTabs(val raw: JsonObject) {
    val tabs: List<String> get() = raw.strings("tabs")
    val active: String? get() = raw.string("active")?.takeIf { it.isNotBlank() }
    val hasSavedState: Boolean get() = raw.bool("hasSavedState") ?: false
}

/** An agent as `/v1/od/agents` lists it. Only an available agent can start a run. */
internal class OdAgent(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val name: String get() = raw.string("name")?.takeIf { it.isNotBlank() } ?: id
    val available: Boolean get() = raw.bool("available") ?: false
    val version: String? get() = raw.string("version")
    val supportsCustomModel: Boolean get() = raw.bool("supportsCustomModel") ?: false
    val modelsSource: String? get() = raw.string("modelsSource")
    val diagnostics: List<String>
        get() = raw.objects("diagnostics").mapNotNull { it.string("message") ?: it.string("detail") }

    /** Only models the agent itself lists and that are not disabled; never a free-form id. */
    val models: List<OdAgentModel>
        get() = raw.objects("models")
            .filter { (it.bool("enabled") ?: true) && !it.string("id").isNullOrBlank() }
            .map(::OdAgentModel)

    val defaultModel: OdAgentModel?
        get() = models.firstOrNull { it.isDefault } ?: models.firstOrNull()
}

internal class OdAgentModel(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val label: String get() = raw.string("label")?.takeIf { it.isNotBlank() } ?: id
    val isDefault: Boolean get() = raw.bool("default") ?: false
    val cost: String? get() = raw.obj("metadata")?.string("cost")
    val capability: String? get() = raw.obj("metadata")?.string("capability")
    val inputPriceUsdPerMillion: Double? get() = raw.double("inputPriceUsdPerMillion")
    val outputPriceUsdPerMillion: Double? get() = raw.double("outputPriceUsdPerMillion")
}

internal fun JsonElement?.agents(): List<OdAgent> =
    (this as? JsonObject)?.objects("agents")?.map(::OdAgent).orEmpty()

/** The `POST /runs` answer: a run id, never the Run object. */
internal class OdRunCreated(val raw: JsonObject) {
    val runId: String get() = raw.string("runId").orEmpty()
    val conversationId: String? get() = raw.string("conversationId")
    val reused: Boolean get() = raw.bool("reused") ?: false
    val resumed: Boolean get() = raw.bool("resumed") ?: false
}

/** `GET /projects/:id/export/manifest`. */
internal class OdExportManifest(val raw: JsonObject) {
    val entryFile: String? get() = raw.string("entryFile")
    val projectName: String? get() = raw.string("projectName")
    val files: List<JsonObject> get() = raw.objects("files")
    val artifacts: List<JsonObject> get() = raw.objects("artifacts")

    val mp4Files: List<String>
        get() = files.mapNotNull { it.string("name") }
            .filter { it.endsWith(".mp4", ignoreCase = true) }
}

internal class OdDeployPreflight(val raw: JsonObject) {
    val providerId: String? get() = raw.string("providerId")
    val entry: String? get() = raw.string("entry")
    val totalFiles: Int get() = raw.int("totalFiles") ?: 0
    val totalBytes: Long get() = raw.long("totalBytes") ?: 0L
    val warnings: List<String> get() = raw.strings("warnings")
    val files: List<JsonObject> get() = raw.objects("files")
}

internal fun JsonElement?.deployments(): List<JsonObject> =
    (this as? JsonObject)?.objects("deployments").orEmpty()

/** A design system as the catalog list and the detail route both shape it. */
internal class OdDesignSystemInfo(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val title: String get() = raw.string("title") ?: raw.string("name") ?: id
    val category: String? get() = raw.string("category")
    val summary: String? get() = raw.string("summary") ?: raw.string("description")
    val swatches: List<String> get() = raw.strings("swatches")
    val surface: String? get() = raw.string("surface")
    val source: String? get() = raw.string("source")
    val status: String? get() = raw.string("status")
    val isEditable: Boolean get() = raw.bool("isEditable") ?: false
    val body: String? get() = raw.string("body")
    val availableFiles: List<String>
        get() = raw.obj("packageInfo")?.strings("availableFiles").orEmpty()
}

/** A skill, design template or prompt template record (the three share most fields). */
internal class OdSkillInfo(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val name: String get() = raw.string("name") ?: raw.string("title") ?: id
    val title: String get() = raw.string("title") ?: raw.string("displayName")?.let { name } ?: name
    val description: String? get() = raw.string("description") ?: raw.string("summary")
    val body: String? get() = raw.string("body")
    val examplePrompt: String? get() = raw.string("examplePrompt")
    val triggers: List<String> get() = raw.strings("triggers")
    val mode: String? get() = raw.string("mode")
    val surface: String? get() = raw.string("surface")
    val source: String? get() = raw.string("source")
    val category: String? get() = raw.string("category")
    val tags: List<String> get() = raw.strings("tags")
    val model: String? get() = raw.string("model")
    val aspect: String? get() = raw.string("aspect")
    val previewImageUrl: String? get() = raw.string("previewImageUrl")
    val designSystemRequired: Boolean get() = raw.bool("designSystemRequired") ?: false
}

/** A prompt-template detail wraps its record in `promptTemplate`. */
internal fun JsonElement?.promptTemplate(): OdSkillInfo? {
    val outer = this as? JsonObject ?: return null
    val inner = outer.obj("promptTemplate") ?: outer
    return OdSkillInfo(inner)
}

/** A plugin as the full catalog and the detail route shape it. */
internal class OdPluginInfo(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val title: String get() = raw.string("title") ?: raw.obj("manifest")?.string("title") ?: id
    val version: String? get() = raw.string("version") ?: raw.obj("manifest")?.string("version")
    val summary: String?
        get() = raw.string("summary")
            ?: raw.string("description")
            ?: raw.obj("manifest")?.string("description")
    val trust: String? get() = raw.string("trust") ?: raw.string("marketplaceTrust")
    val marketplaceTrust: String? get() = raw.string("marketplaceTrust")
    val sourceKind: String? get() = raw.string("sourceKind") ?: raw.string("source")
    val installed: Boolean
        get() = raw.bool("installed") ?: (raw.long("installedAt") != null)
    val capabilitiesGranted: List<String> get() = raw.strings("capabilitiesGranted")
    val capabilitiesRequired: List<String>
        get() = raw.obj("manifest")?.obj("od")?.strings("capabilitiesRequired")
            ?: raw.strings("capabilitiesRequired")
    val manifest: JsonObject? get() = raw.obj("manifest")
    val tags: List<String> get() = raw.obj("manifest")?.strings("tags").orEmpty()
    val author: String? get() = raw.obj("manifest")?.string("author")
    val license: String? get() = raw.obj("manifest")?.string("license")
    val homepage: String? get() = raw.obj("manifest")?.string("homepage")
    val description: String? get() = raw.obj("manifest")?.string("description")
}

internal class OdBrand(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val name: String get() = raw.string("name") ?: raw.string("title") ?: id
    val status: String? get() = raw.string("status")
    val sourceUrl: String? get() = raw.string("sourceUrl") ?: raw.string("url")
    val designSystemId: String? get() = raw.string("designSystemId")
    val projectId: String? get() = raw.string("projectId")
    val description: String? get() = raw.string("description")
}

internal fun JsonElement?.brands(): List<OdBrand> =
    (this as? JsonObject)?.objects("brands")?.map(::OdBrand).orEmpty()

internal class OdLiveArtifact(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val title: String get() = raw.string("title") ?: raw.string("name") ?: id
    val kind: String? get() = raw.string("kind") ?: raw.string("type")
    val status: String? get() = raw.string("status")
    val variant: String? get() = raw.string("variant")
    val sourceType: String? get() = raw.string("sourceType")
    val refreshable: Boolean get() = raw.bool("refreshable") ?: false
    val updatedAt: Long? get() = raw.long("updatedAt")
}

internal fun JsonElement?.liveArtifacts(): List<OdLiveArtifact> =
    (this as? JsonObject)?.objects("artifacts")?.map(::OdLiveArtifact).orEmpty()

internal class OdRoutine(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val name: String get() = raw.string("name") ?: raw.string("title") ?: id
    val description: String? get() = raw.string("description") ?: raw.string("summary")
    val schedule: String? get() = raw.string("schedule") ?: raw.string("cron")
    val enabled: Boolean get() = raw.bool("enabled") ?: true
    val projectId: String? get() = raw.string("projectId")
    val lastRunAt: Long? get() = raw.long("lastRunAt")
}

internal fun JsonElement?.routines(): List<OdRoutine> =
    (this as? JsonObject)?.objects("routines")?.map(::OdRoutine).orEmpty()

/**
 * The `?summary=1` catalog projection `{items, total}`, or the daemon's own `{<key>: [...]}` list
 * when a gateway answers without the projection. Both reduce to the same item list.
 */
internal class OdCatalogPage(val raw: JsonObject, val listKey: String) {
    val items: List<JsonObject>
        get() = when {
            raw.array("items") != null -> raw.objects("items")
            else -> raw.objects(listKey)
        }
    val total: Int get() = raw.int("total") ?: items.size
    val isEmpty: Boolean get() = items.isEmpty()
}

internal fun JsonElement?.catalogPage(listKey: String): OdCatalogPage =
    OdCatalogPage(this as? JsonObject ?: JsonObject(emptyMap()), listKey)

/** True when a JSON value is a non-blank string; used for ids the user chose. */
internal fun JsonElement?.asId(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

internal fun JsonObject.firstId(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { string(it)?.takeIf(String::isNotBlank) }

internal val WHITESPACE_RUN = Regex("\\s+")

/** A path that starts with a Windows drive letter. */
internal val WINDOWS_DRIVE = Regex("^[A-Za-z]:/")

/** `verified`, `needs_auth` and the like as a person reads them. */
internal fun readableLabel(value: String): String =
    value.trim()
        .replace('_', ' ')
        .replace('-', ' ')
        .replace(WHITESPACE_RUN, " ")
        .trim()
        .replaceFirstChar { it.uppercaseChar() }

private fun JsonObject.timestamp(key: String): String? =
    string(key)?.takeIf { it.isNotBlank() } ?: long(key)?.let(::formatTime)

/** A safe display form of a URL or source: local host paths and credentials never reach the screen. */
internal const val HIDDEN_HOST_PATH = "Local path on design host"

internal fun isLocalHostPathLike(value: String): Boolean {
    if (value.startsWith("/") || value.startsWith("~") || value.startsWith(".") || '\\' in value) {
        return true
    }
    if (value.lowercase().startsWith("file:")) return true
    return value.length >= 3 && value[0].isLetter() && value[1] == ':' &&
        (value[2] == '/' || value[2] == '\\')
}

/** An opaque source id with a ref after `@`, e.g. `github:org/repo@main/path`. */
private val OPAQUE_SOURCE_REF = Regex("^[A-Za-z][A-Za-z0-9+.-]*:[A-Za-z0-9._/-]+@[A-Za-z0-9._/-]+$")

/**
 * Shows a URL or plugin source without user info, query, fragment or a path on the design host.
 * A local path becomes [HIDDEN_HOST_PATH]; an opaque id such as `github:org/repo` stays readable.
 */
internal fun sanitizeDisplayUrl(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (isLocalHostPathLike(value)) return HIDDEN_HOST_PATH
    if ("://" in value) {
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme == "file") return HIDDEN_HOST_PATH
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.rawPath?.takeIf { it.isNotEmpty() && it != "/" }.orEmpty()
        return "$scheme://$host$port$path"
    }
    if (value.any { it.isISOControl() }) return null
    // A source id such as `github:org/repo@ref/path` carries its ref after `@`; that is not URL
    // user info. Anything else with `@` stays hidden rather than risk echoing credentials.
    if ('@' in value && !OPAQUE_SOURCE_REF.matches(value)) return null
    return value
}

/** `GET/PUT /app-config` projected config. Writes from this app only send telemetry and custom instructions. */
internal class OdAppConfig(val raw: JsonObject) {
    private val telemetry: JsonObject? get() = raw.obj("telemetry")
    val metrics: Boolean get() = telemetry?.bool("metrics") ?: false
    val content: Boolean get() = telemetry?.bool("content") ?: false
    val customInstructions: String get() = raw.string("customInstructions").orEmpty()
}

internal fun JsonElement?.appConfig(): OdAppConfig {
    val outer = this as? JsonObject ?: return OdAppConfig(JsonObject(emptyMap()))
    return OdAppConfig(outer.obj("config") ?: outer)
}

/** The config in a write answer, or null when the answer carries no config fields. */
internal fun JsonElement?.appConfigOrNull(): OdAppConfig? {
    val outer = this as? JsonObject ?: return null
    val config = outer.obj("config") ?: outer
    if (!config.containsKey("telemetry") && !config.containsKey("customInstructions")) return null
    return OdAppConfig(config)
}

/**
 * The only keys `PUT /app-config` may send from this app. Unknown keys are rejected by the gateway,
 * so `privacyDecisionAt`, `agentId` and `odNextStrategyMode` are never echoed back.
 */
internal fun buildAppConfigUpdate(
    metrics: Boolean,
    content: Boolean,
    customInstructions: String,
): JsonObject = JsonObject(
    mapOf(
        "telemetry" to JsonObject(
            mapOf(
                "metrics" to JsonPrimitive(metrics),
                "content" to JsonPrimitive(content),
            ),
        ),
        "customInstructions" to JsonPrimitive(customInstructions),
    ),
)

/** `GET /vela/status`; the account fields may sit under `user`, `account` or `profile`. */
internal class OdVelaStatus(val raw: JsonObject) {
    val loggedIn: Boolean get() = raw.bool("loggedIn") ?: false
    val sessionState: String? get() = raw.string("sessionState")?.takeIf { it.isNotBlank() }
    val loginInFlight: Boolean get() = raw.bool("loginInFlight") ?: false
    val loginError: String? get() = raw.string("loginError")?.takeIf { it.isNotBlank() }
    val plan: String?
        get() = listOf("user", "account", "profile").firstNotNullOfOrNull { name ->
            raw.obj(name)?.string("plan")?.takeIf { it.isNotBlank() }
        } ?: raw.string("plan")?.takeIf { it.isNotBlank() }
    val balanceUsd: Double?
        get() = listOf("user", "account", "profile").firstNotNullOfOrNull { name ->
            raw.obj(name)?.double("balanceUsd")
        } ?: raw.double("balanceUsd")
}

internal fun JsonElement?.velaStatus(): OdVelaStatus =
    OdVelaStatus(this as? JsonObject ?: JsonObject(emptyMap()))

internal fun formatBalanceUsd(amount: Double?): String? {
    if (amount == null) return null
    return "$" + String.format(Locale.US, "%.2f", amount)
}

internal class OdMediaProvider(val id: String, val raw: JsonObject) {
    val configured: Boolean get() = raw.bool("configured") ?: false
    val source: String? get() = raw.string("source")?.takeIf { it.isNotBlank() }
    val apiKeyTail: String? get() = raw.string("apiKeyTail")?.takeIf { it.isNotBlank() }
    val baseUrl: String? get() = raw.string("baseUrl")?.takeIf { it.isNotBlank() }
    val model: String? get() = raw.string("model")?.takeIf { it.isNotBlank() }
}

internal class OdMediaConfig(val raw: JsonObject) {
    val providers: List<OdMediaProvider>
        get() = raw.obj("providers")?.entries.orEmpty()
            .mapNotNull { (id, value) -> (value as? JsonObject)?.let { OdMediaProvider(id, it) } }
            .filter { it.id.isNotBlank() }
            .sortedBy { it.id }
}

internal fun JsonElement?.mediaConfig(): OdMediaConfig =
    OdMediaConfig(this as? JsonObject ?: JsonObject(emptyMap()))

/** `GET /orbit/status`; the schedule sits under `config`, the run state beside it. */
internal class OdOrbitStatus(val raw: JsonObject) {
    private val config: JsonObject? get() = raw.obj("config")
    val enabled: Boolean get() = config?.bool("enabled") ?: false
    val time: String? get() = config?.string("time")?.takeIf { it.isNotBlank() }
    val templateSkillId: String? get() = config?.string("templateSkillId")?.takeIf { it.isNotBlank() }
    val running: Boolean get() = raw.bool("running") ?: false
    val nextRunAt: String? get() = raw.string("nextRunAt")?.takeIf { it.isNotBlank() }
    val lastRun: JsonObject? get() = raw.obj("lastRun")

    val lastRunSummary: String?
        get() {
            val run = lastRun ?: return null
            val status = (run.string("status") ?: run.string("state"))
                ?.takeIf { it.isNotBlank() }
                ?.let(::readableLabel)
            val ok = run.bool("ok")?.let { if (it) "Succeeded" else "Failed" }
            val at = run.string("finishedAt")?.takeIf { it.isNotBlank() }
                ?: run.string("completedAt")?.takeIf { it.isNotBlank() }
                ?: run.string("startedAt")?.takeIf { it.isNotBlank() }
                ?: run.string("at")?.takeIf { it.isNotBlank() }
                ?: run.string("timestamp")?.takeIf { it.isNotBlank() }
            val parts = listOfNotNull(status ?: ok, at)
            return when {
                parts.isNotEmpty() -> parts.joinToString(" · ")
                else -> run.string("summary")?.takeIf { it.isNotBlank() } ?: "Recorded"
            }
        }
}

internal fun JsonElement?.orbitStatus(): OdOrbitStatus =
    OdOrbitStatus(this as? JsonObject ?: JsonObject(emptyMap()))

internal data class OdConnector(
    val id: String,
    val name: String,
    val provider: String?,
    val category: String?,
    val description: String?,
    val status: String?,
    val toolCount: Int,
    val accountLabel: String?,
    val lastError: String?,
) {
    companion object {
        fun from(raw: JsonObject): OdConnector? {
            val id = raw.string("id")?.takeIf { it.isNotBlank() } ?: return null
            return OdConnector(
                id = id,
                name = raw.string("name")?.takeIf { it.isNotBlank() } ?: id,
                provider = raw.string("provider")?.takeIf { it.isNotBlank() },
                category = raw.string("category")?.takeIf { it.isNotBlank() },
                description = raw.string("description")?.takeIf { it.isNotBlank() },
                status = raw.string("status")?.takeIf { it.isNotBlank() },
                toolCount = raw.int("toolCount") ?: 0,
                accountLabel = raw.string("accountLabel")?.takeIf { it.isNotBlank() },
                lastError = raw.string("lastError")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

internal fun JsonElement?.connectors(): List<OdConnector> =
    (this as? JsonObject)?.objects("connectors").orEmpty().mapNotNull(OdConnector::from)

internal data class OdConnectorStatus(
    val status: String?,
    val accountLabel: String?,
    val lastError: String?,
)

internal fun JsonElement?.connectorStatuses(): Map<String, OdConnectorStatus> {
    val statuses = (this as? JsonObject)?.obj("statuses") ?: return emptyMap()
    return statuses.entries.mapNotNull { (id, element) ->
        val record = element as? JsonObject ?: return@mapNotNull null
        id to OdConnectorStatus(
            status = record.string("status")?.takeIf { it.isNotBlank() },
            accountLabel = record.string("accountLabel")?.takeIf { it.isNotBlank() },
            lastError = record.string("lastError")?.takeIf { it.isNotBlank() },
        )
    }.toMap()
}

/** Uses `/connectors/status` as the live overlay while keeping fields the list already carried. */
internal fun mergeConnectorStatuses(
    connectors: List<OdConnector>,
    statuses: Map<String, OdConnectorStatus>,
): List<OdConnector> = connectors.map { connector ->
    val overlay = statuses[connector.id] ?: return@map connector
    connector.copy(
        status = overlay.status ?: connector.status,
        accountLabel = overlay.accountLabel ?: connector.accountLabel,
        lastError = overlay.lastError ?: connector.lastError,
    )
}

internal fun filterConnectors(connectors: List<OdConnector>, query: String): List<OdConnector> {
    val term = query.trim()
    if (term.isEmpty()) return connectors
    return connectors.filter { connector ->
        listOf(
            connector.id,
            connector.name,
            connector.provider,
            connector.category,
            connector.description,
            connector.accountLabel,
            connector.status,
        ).any { it?.contains(term, ignoreCase = true) == true }
    }
}

internal data class OdComposioConfig(val configured: Boolean, val apiKeyTail: String?)

internal fun JsonElement?.composioConfig(): OdComposioConfig {
    val raw = this as? JsonObject ?: return OdComposioConfig(configured = false, apiKeyTail = null)
    return OdComposioConfig(
        configured = raw.bool("configured") ?: false,
        apiKeyTail = raw.string("apiKeyTail")?.takeIf { it.isNotBlank() },
    )
}

internal data class OdMcpServer(
    val id: String,
    val label: String?,
    val templateId: String?,
    val transport: String?,
    val enabled: Boolean,
    val authMode: String?,
    val url: String?,
) {
    val displayName: String get() = label?.takeIf { it.isNotBlank() } ?: id
    val displayUrl: String? get() = sanitizeDisplayUrl(url)

    companion object {
        fun from(raw: JsonObject): OdMcpServer? {
            val id = raw.string("id")?.takeIf { it.isNotBlank() } ?: return null
            return OdMcpServer(
                id = id,
                label = raw.string("label")?.takeIf { it.isNotBlank() },
                templateId = raw.string("templateId")?.takeIf { it.isNotBlank() },
                transport = raw.string("transport")?.takeIf { it.isNotBlank() },
                enabled = raw.bool("enabled") ?: false,
                authMode = raw.string("authMode")?.takeIf { it.isNotBlank() },
                url = raw.string("url")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

internal fun JsonElement?.mcpServers(): List<OdMcpServer> =
    (this as? JsonObject)?.objects("servers").orEmpty().mapNotNull(OdMcpServer::from)

private val MEMORY_ID_PATTERN = Regex("[a-z0-9_]{1,96}")

internal fun isValidMemoryId(id: String): Boolean = MEMORY_ID_PATTERN.matches(id)

internal fun memoryIdProblem(id: String): String? =
    if (isValidMemoryId(id)) {
        null
    } else {
        "This memory cannot be edited because its id is not one the design service accepts."
    }

/** Empty names never reach `PUT /memory/{id}`; the service also requires a valid id. */
internal fun memoryEditProblem(id: String, name: String): String? {
    memoryIdProblem(id)?.let { return it }
    return if (name.isBlank()) "Give this memory a name." else null
}

internal data class OdMemoryEntry(
    val id: String,
    val name: String,
    val description: String?,
    val type: String,
    val source: String?,
    val updatedAt: String?,
) {
    companion object {
        fun from(raw: JsonObject): OdMemoryEntry? {
            val id = raw.string("id")?.takeIf { it.isNotBlank() } ?: return null
            return OdMemoryEntry(
                id = id,
                name = raw.string("name")?.takeIf { it.isNotBlank() } ?: id,
                description = raw.string("description")?.takeIf { it.isNotBlank() },
                type = raw.string("type")?.takeIf { it.isNotBlank() }.orEmpty(),
                source = raw.string("source")?.takeIf { it.isNotBlank() },
                updatedAt = raw.timestamp("updatedAt"),
            )
        }
    }
}

internal class OdMemoryList(val raw: JsonObject) {
    val enabled: Boolean get() = raw.bool("enabled") ?: false
    val chatExtractionEnabled: Boolean? get() = raw.bool("chatExtractionEnabled")
    val profileEnabled: Boolean? get() = raw.bool("profileEnabled")
    val rewriteEnabled: Boolean? get() = raw.bool("rewriteEnabled")
    val verifyEnabled: Boolean? get() = raw.bool("verifyEnabled")
    val entries: List<OdMemoryEntry>
        get() = raw.objects("entries").mapNotNull(OdMemoryEntry::from).filter { isValidMemoryId(it.id) }
}

internal fun JsonElement?.memoryList(): OdMemoryList =
    OdMemoryList(this as? JsonObject ?: JsonObject(emptyMap()))

internal fun filterMemories(entries: List<OdMemoryEntry>, query: String): List<OdMemoryEntry> {
    val term = query.trim()
    if (term.isEmpty()) return entries
    return entries.filter { entry ->
        listOf(entry.name, entry.description, entry.type, entry.source)
            .any { it?.contains(term, ignoreCase = true) == true }
    }
}

/** One node of `GET /memory/tree`: either a folder bucket or an entry under a folder. */
internal data class OdMemoryTreeNode(
    val id: String,
    val parentId: String?,
    val name: String,
    val description: String?,
    val kind: String,
    val type: String,
    val scope: String?,
    val updatedAt: String?,
    val childrenCount: Int?,
) {
    val isFolder: Boolean get() = kind == "folder" || id.startsWith("folder:")

    /** Entry ids the detail route accepts; folders are buckets, not memories. */
    val detailId: String? get() = if (!isFolder) id.takeIf(::isValidMemoryId) else null

    companion object {
        fun from(raw: JsonObject): OdMemoryTreeNode? {
            val id = raw.string("id")?.takeIf { it.isNotBlank() } ?: return null
            return OdMemoryTreeNode(
                id = id,
                parentId = raw.string("parentId")?.takeIf { it.isNotBlank() },
                name = raw.string("name")?.takeIf { it.isNotBlank() } ?: id,
                description = raw.string("description")?.takeIf { it.isNotBlank() },
                kind = raw.string("kind")?.trim().orEmpty(),
                type = raw.string("type")?.trim().orEmpty(),
                scope = raw.string("scope")?.takeIf { it.isNotBlank() },
                updatedAt = raw.timestamp("updatedAt"),
                childrenCount = raw.int("childrenCount"),
            )
        }
    }
}

/** One folder section of the memory tree and the entries it holds. */
internal data class OdMemoryTreeSection(
    val id: String,
    val title: String,
    val description: String?,
    val folderId: String?,
    val entries: List<OdMemoryTreeNode>,
)

/**
 * `GET /memory/tree` returns a flat node list: folder nodes plus entry nodes carrying `parentId`.
 * The tree is grouped here so the screen can show each folder with its entries and filter both.
 */
internal class OdMemoryTree(val raw: JsonObject) {
    val enabled: Boolean get() = raw.bool("enabled") ?: false

    val nodes: List<OdMemoryTreeNode> =
        raw.objects("tree").mapNotNull(OdMemoryTreeNode::from).distinctBy { it.id }

    private val folders: List<OdMemoryTreeNode> = nodes.filter { it.isFolder }

    private val entries: List<OdMemoryTreeNode> =
        nodes.filterNot { it.isFolder }.filter { it.detailId != null }

    /** Folders in daemon order with their entries; orphans land in a final "Other" section. */
    fun sections(query: String = ""): List<OdMemoryTreeSection> {
        val term = query.trim()
        val folderNodes = folders
        val folderIds = folderNodes.map { it.id }.toSet()
        val grouped = entries.groupBy { it.parentId?.takeIf(folderIds::contains) }

        fun matches(node: OdMemoryTreeNode): Boolean =
            listOf(node.name, node.description, node.type, node.scope)
                .any { it?.contains(term, ignoreCase = true) == true }

        val result = mutableListOf<OdMemoryTreeSection>()
        folderNodes.forEach { folder ->
            val children = grouped[folder.id].orEmpty()
            val matching = when {
                term.isEmpty() || matches(folder) -> children
                else -> children.filter(::matches)
            }
            if (term.isEmpty() || matches(folder) || matching.isNotEmpty()) {
                result += OdMemoryTreeSection(
                    id = folder.id,
                    title = folder.name,
                    description = folder.description,
                    folderId = folder.id,
                    entries = matching,
                )
            }
        }
        val orphans = grouped[null].orEmpty().filter { term.isEmpty() || matches(it) }
        if (orphans.isNotEmpty()) {
            result += OdMemoryTreeSection(
                id = ORPHAN_MEMORY_SECTION,
                title = "Other memories",
                description = null,
                folderId = null,
                entries = orphans,
            )
        }
        return result
    }

    private companion object {
        const val ORPHAN_MEMORY_SECTION = "orphans"
    }
}

internal fun JsonElement?.memoryTree(): OdMemoryTree =
    OdMemoryTree(this as? JsonObject ?: JsonObject(emptyMap()))

internal data class OdMemoryEntryDetail(
    val id: String,
    val name: String,
    val description: String?,
    val type: String,
    val source: String?,
    val updatedAt: String?,
    val body: String,
)

internal fun JsonElement?.memoryEntryDetail(): OdMemoryEntryDetail? {
    val root = this as? JsonObject ?: return null
    val entry = root.obj("entry") ?: root
    val id = entry.string("id")?.takeIf { it.isNotBlank() } ?: return null
    return OdMemoryEntryDetail(
        id = id,
        name = entry.string("name")?.takeIf { it.isNotBlank() } ?: id,
        description = entry.string("description")?.takeIf { it.isNotBlank() },
        type = entry.string("type")?.takeIf { it.isNotBlank() }.orEmpty(),
        source = entry.string("source")?.takeIf { it.isNotBlank() },
        updatedAt = entry.timestamp("updatedAt"),
        body = entry.string("body").orEmpty(),
    )
}

/** `PUT /memory/{id}` body: [type] is the existing type and is never edited by the screen. */
internal fun buildMemoryUpdate(
    type: String,
    name: String,
    description: String,
    body: String,
): JsonObject = JsonObject(
    mapOf(
        "type" to JsonPrimitive(type),
        "name" to JsonPrimitive(name),
        "description" to JsonPrimitive(description),
        "body" to JsonPrimitive(body),
    ),
)

internal data class OdMarketplace(
    val id: String,
    val url: String?,
    val specVersion: String?,
    val version: String?,
    val trust: String?,
    val addedAt: String?,
    val refreshedAt: String?,
    val pluginCount: Int,
    val manifestName: String?,
    val manifestTitle: String?,
    val manifestDescription: String?,
) {
    val displayName: String
        get() = manifestTitle?.takeIf { it.isNotBlank() }
            ?: manifestName?.takeIf { it.isNotBlank() }
            ?: id
    val description: String? get() = manifestDescription?.takeIf { it.isNotBlank() }
    val displayUrl: String? get() = sanitizeDisplayUrl(url)

    companion object {
        fun from(raw: JsonObject): OdMarketplace? {
            val id = raw.string("id")?.takeIf { it.isNotBlank() } ?: return null
            val manifest = raw.obj("manifest")
            return OdMarketplace(
                id = id,
                url = raw.string("url")?.takeIf { it.isNotBlank() },
                specVersion = raw.string("specVersion")?.takeIf { it.isNotBlank() },
                version = raw.string("version")?.takeIf { it.isNotBlank() },
                trust = raw.string("trust")?.takeIf { it.isNotBlank() },
                addedAt = raw.timestamp("addedAt"),
                refreshedAt = raw.timestamp("refreshedAt"),
                pluginCount = raw.int("pluginCount") ?: 0,
                manifestName = manifest?.string("name")?.takeIf { it.isNotBlank() },
                manifestTitle = manifest?.string("title")?.takeIf { it.isNotBlank() },
                manifestDescription = manifest?.string("description")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

internal fun JsonElement?.marketplaces(): List<OdMarketplace> =
    (this as? JsonObject)?.objects("marketplaces").orEmpty().mapNotNull(OdMarketplace::from)

internal data class OdMarketplacePlugin(
    val name: String,
    val title: String?,
    val version: String?,
    val source: String?,
    val publisher: String?,
    val description: String?,
    val tags: List<String>,
    val mode: String?,
    val installSource: String?,
) {
    val displayName: String
        get() = title?.takeIf { it.isNotBlank() } ?: name.ifBlank { "Unnamed plugin" }

    companion object {
        fun from(raw: JsonObject): OdMarketplacePlugin = OdMarketplacePlugin(
            name = raw.string("name")?.trim().orEmpty(),
            title = raw.string("title")?.takeIf { it.isNotBlank() },
            version = raw.string("version")?.takeIf { it.isNotBlank() },
            source = raw.string("source")?.takeIf { it.isNotBlank() },
            publisher = raw.string("publisher")?.takeIf { it.isNotBlank() },
            description = raw.string("description")?.takeIf { it.isNotBlank() },
            tags = raw.strings("tags"),
            mode = raw.string("mode")?.takeIf { it.isNotBlank() },
            installSource = raw.string("installSource")?.takeIf { it.isNotBlank() },
        )
    }
}

internal fun JsonElement?.marketplacePlugins(): List<OdMarketplacePlugin> =
    (this as? JsonObject)?.objects("plugins").orEmpty().map(OdMarketplacePlugin::from)

/** Install source preference: `installSource`, then `source`, then a non-blank `name`. */
internal fun marketplacePluginSource(plugin: OdMarketplacePlugin): String? =
    listOf(plugin.installSource, plugin.source, plugin.name)
        .firstOrNull { !it.isNullOrBlank() }
        ?.trim()

internal fun pluginCountLabel(count: Int): String {
    val safe = count.coerceAtLeast(0)
    return if (safe == 1) "1 plugin" else "$safe plugins"
}
