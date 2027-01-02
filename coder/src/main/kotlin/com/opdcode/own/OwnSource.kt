package com.opdcode.own

/** Where the source of this app is, and which part of it the app needs to build itself. */
object OwnSource {
    const val REPOSITORY = "VeigaPunk/opendesignapk"
    const val WORKFLOW = "own-code.yml"

    /** The file the workflow hands over: the finished app, not signed yet. */
    const val ARTIFACT = "opd-code-unsigned"
    const val BRANCHES = "own-code/"
    const val RELEASES = "https://github.com/$REPOSITORY/tree/downloads"

    private val FOLDERS = listOf("coder/", "core/connect/", "core/designsystem/", "core/model/", "core/voice/", "gradle/")
    private val FILES = setOf("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "NOTICE", "docs/OWN_CODE.md", "docs/ARCHITECTURE.md")

    /**
     * Not OPD Studio, the gateway and the iPhone app: with them the repository has more files than a project can hold.
     * Nor the bundled design content, which is large and written by a script.
     */
    fun keeps(path: String): Boolean = path in FILES || FOLDERS.any { path.startsWith(it) } && !path.startsWith("coder/src/main/assets/od/")
}
