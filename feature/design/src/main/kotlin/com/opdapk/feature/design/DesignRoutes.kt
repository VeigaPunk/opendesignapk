package com.opdapk.feature.design

import kotlinx.serialization.Serializable

/**
 * Destinations inside the Design area. They are declared in one place so a screen can navigate to
 * another area's screen without depending on that area's file; each area registers its own
 * `composable<…>` in its graph extension.
 *
 * A picker is opened with `pick = true`. When the user chooses something it writes the chosen id
 * into the opener's [androidx.lifecycle.SavedStateHandle] under the matching [PickerKeys] entry and
 * pops itself; the opener reads and clears that value. Nothing else crosses screens.
 */
object PickerKeys {
    const val DESIGN_SYSTEM_ID = "designSystemId"
    const val SKILL_ID = "skillId"
    const val TEMPLATE_ID = "templateId"
}

@Serializable
data class ProjectDetailRoute(val projectId: String)

/** Project media: models, one generation behind the cost gate, and the daemon's task rows. */
@Serializable
data class ProjectMediaRoute(val projectId: String)

/** One project's files: browse, edit, upload, versions and restore. */
@Serializable
data class ProjectFilesRoute(val projectId: String)

/** One conversation's message transcript. */
@Serializable
data class ConversationDetailRoute(val projectId: String, val conversationId: String)

/** Sandboxed preview of one project file through a minted preview capability. */
@Serializable
data class PreviewRoute(val projectId: String, val entry: String? = null)

/**
 * An HTML body the gateway serves with a bearer (design-system preview or showcase, skill and
 * template examples). [path] is relative to `/v1/od`.
 */
@Serializable
data class HtmlPreviewRoute(val title: String, val path: String)

/** Every chat that belongs to no project. */
@Serializable
data object ChatsRoute

/** One of them. */
@Serializable
data class ChatRoute(val id: String)

@Serializable
data class NewProjectRoute(val name: String? = null)

@Serializable
data class ImportFolderRoute(val projectId: String? = null)

@Serializable
data class RunsRoute(val projectId: String? = null, val status: String? = null)

/** With [pluginId] the run uses that plugin, which the composer shows with the access it asks for. */
@Serializable
data class RunComposerRoute(
    val projectId: String,
    val conversationId: String? = null,
    val pluginId: String? = null,
)

@Serializable
data class RunDetailRoute(
    val runId: String,
    val projectId: String? = null,
    /** True when the run was started from the project's Critique action. */
    val critique: Boolean = false,
)

@Serializable
data object CatalogsRoute

@Serializable
data class DesignSystemsRoute(val pick: Boolean = false)

@Serializable
data class DesignSystemDetailRoute(val id: String, val pick: Boolean = false)

@Serializable
data class SkillsRoute(val pick: Boolean = false)

@Serializable
data class SkillDetailRoute(val id: String, val pick: Boolean = false)

@Serializable
data class TemplatesRoute(val pick: Boolean = false)

/** [kind] is `design` or `prompt`. */
@Serializable
data class TemplateDetailRoute(val kind: String, val id: String, val pick: Boolean = false)

@Serializable
data object PluginsRoute

@Serializable
data class PluginDetailRoute(val id: String)

/** Install and uninstall live here, behind an explicit confirmation. */
@Serializable
data object PluginManageRoute

@Serializable
data object BrandsRoute

@Serializable
data class BrandDetailRoute(val id: String)

@Serializable
data object BrandExtractRoute

@Serializable
data class LiveArtifactsRoute(val projectId: String)

@Serializable
data object RoutinesRoute

@Serializable
data class RoutineDetailRoute(val id: String)

@Serializable
data class AutomationTemplateDetailRoute(val id: String)

@Serializable
data object OpenDesignRoute

@Serializable
data object IntegrationsRoute

@Serializable
data object MemoryRoute

@Serializable
data class MemoryDetailRoute(val id: String)

@Serializable
data object MarketplaceRoute

/** Clip a link or supplied HTML, optionally into an existing project. */
@Serializable
data class ClipRoute(
    val url: String? = null,
    val title: String? = null,
    val projectId: String? = null,
)
