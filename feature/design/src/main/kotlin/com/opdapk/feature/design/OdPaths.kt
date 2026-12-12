package com.opdapk.feature.design

/**
 * Every Open Design proxy path this feature calls, relative to `/v1/od`.
 *
 * The gateway refuses any path outside its allowlist, so a screen must never hand-build one:
 * ids go through these helpers and the client encodes each path segment.
 */
object OdPaths {
    const val STATUS = "/status"
    const val AGENTS = "/agents"
    const val PROJECTS = "/projects"
    const val RUNS = "/runs"
    const val TEMPLATES = "/templates"
    const val DESIGN_TEMPLATES = "/design-templates"
    const val PROMPT_TEMPLATES = "/prompt-templates"
    const val DESIGN_SYSTEMS = "/design-systems"
    const val SKILLS = "/skills"
    const val PLUGINS = "/plugins"
    const val BRANDS = "/brands"
    const val ROUTINES = "/routines"
    const val LIVE_ARTIFACTS = "/live-artifacts"
    const val CLIP = "/clip"
    const val IMPORT_ZIP = "/import/claude-design"
    const val IMPORT_FOLDER = "/import/folder"
    const val BRANDS_EXTRACT = "/brands/extract"
    const val PLUGINS_INSTALL = "/plugins/install"
    const val CONFORMANCE = "/critique/conformance"

    fun project(id: String): String = "/projects/$id"
    fun projectFiles(id: String): String = "/projects/$id/files"
    fun projectConversations(id: String): String = "/projects/$id/conversations"
    fun projectDuplicate(id: String): String = "/projects/$id/duplicate"
    fun projectPreviewScope(id: String): String = "/projects/$id/preview-scope"
    fun projectExportManifest(id: String): String = "/projects/$id/export/manifest"
    fun projectDeployPreflight(id: String): String = "/projects/$id/deploy/preflight"
    fun projectDeploy(id: String): String = "/projects/$id/deploy"
    fun projectDeployments(id: String): String = "/projects/$id/deployments"
    fun projectCritique(id: String): String = "/projects/$id/critique"
    fun projectMediaTasks(id: String): String = "/projects/$id/media/tasks"

    fun run(id: String): String = "/runs/$id"
    fun runCancel(id: String): String = "/runs/$id/cancel"

    fun designSystem(id: String): String = "/design-systems/$id"
    fun designSystemPreview(id: String): String = "/design-systems/$id/preview"
    fun designSystemShowcase(id: String): String = "/design-systems/$id/showcase"
    fun designSystemImport(): String = "/design-systems/import"

    fun skill(id: String): String = "/skills/$id"
    fun skillExample(id: String): String = "/skills/$id/example"

    fun designTemplate(id: String): String = "/design-templates/$id"
    fun designTemplateExample(id: String): String = "/design-templates/$id/example"
    fun promptTemplate(id: String): String = "/prompt-templates/$id"
    fun promptTemplateExample(id: String): String = "/prompt-templates/$id/example"

    fun plugin(id: String): String = "/plugins/$id"
    fun pluginApply(id: String): String = "/plugins/$id/apply"
    fun pluginUninstall(id: String): String = "/plugins/$id/uninstall"

    fun brand(id: String): String = "/brands/$id"

    fun routine(id: String): String = "/routines/$id"
    fun routineRun(id: String): String = "/routines/$id/run"

    fun liveArtifactPreview(id: String): String = "/live-artifacts/$id/preview"
    fun liveArtifactRefresh(id: String): String = "/live-artifacts/$id/refresh"
}
