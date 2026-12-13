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

internal fun JsonElement?.conversations(): List<OdConversation> =
    (this as? JsonObject)?.objects("conversations")?.map(::OdConversation).orEmpty()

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
