package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.objects
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.OdWorkspaceLimits
import com.opdapk.core.network.UploadSource
import com.opdapk.core.network.odDeleteProjectFile
import com.opdapk.core.network.odProjectFileRaw
import com.opdapk.core.network.odProjectFileVersion
import com.opdapk.core.network.odProjectFileVersions
import com.opdapk.core.network.odRenameProjectFile
import com.opdapk.core.network.odRestoreProjectFileVersion
import com.opdapk.core.network.odSaveProjectFile
import com.opdapk.core.network.odUploadProjectFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The project-file calls the Files screen makes, narrowed so a fake can exercise the state machine. */
internal interface ProjectFilesApi {
    suspend fun previewText(projectId: String, path: String): JsonObject
    suspend fun saveFile(projectId: String, name: String, content: String, overwrite: Boolean): JsonObject
    suspend fun uploadFiles(projectId: String, sources: List<UploadSource>): JsonObject
    suspend fun renameFile(projectId: String, from: String, to: String): JsonObject
    suspend fun deleteFile(projectId: String, path: String): JsonObject
    suspend fun listVersions(projectId: String, path: String): JsonObject
    suspend fun versionContent(projectId: String, path: String, versionId: String): JsonObject
    suspend fun restoreVersion(projectId: String, path: String, versionId: String): JsonObject
}

internal fun GatewayApi.asProjectFilesApi(): ProjectFilesApi = GatewayProjectFilesApi(this)

private class GatewayProjectFilesApi(private val gateway: GatewayApi) : ProjectFilesApi {
    /**
     * Reads the raw file rather than the text-preview JSON: the preview's `text` passes through the
     * gateway's host-path scrubber, which would rewrite path-like fragments inside source files on
     * the way to the editor. The raw read is capped at the editor's byte limit and the same MIME and
     * size checks drive the read-only/binary decisions.
     */
    override suspend fun previewText(projectId: String, path: String): JsonObject {
        val raw = try {
            gateway.odProjectFileRaw(projectId, path, maxBytes = OdWorkspaceLimits.TEXT_PREVIEW_LIMIT.toLong())
        } catch (e: GatewayException) {
            if (e.code == GatewayException.PAYLOAD_TOO_LARGE) {
                return buildJsonObject {
                    put("text", "")
                    put("truncated", true)
                }
            }
            throw e
        }
        val mime = raw.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
        if (mime != null && mimeLooksBinary(mime)) {
            return buildJsonObject {
                put("text", "")
                put("size", raw.bytes.size)
                put("mime", mime)
                put("truncated", false)
            }
        }
        val text = runCatching { raw.bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        if (text == null || raw.bytes.any { it == 0.toByte() }) {
            return buildJsonObject {
                put("text", "")
                put("size", raw.bytes.size)
                put("mime", "application/octet-stream")
                put("truncated", false)
            }
        }
        return buildJsonObject {
            put("text", text)
            put("size", raw.bytes.size)
            mime?.let { put("mime", it) }
            put("truncated", false)
        }
    }

    override suspend fun saveFile(
        projectId: String,
        name: String,
        content: String,
        overwrite: Boolean,
    ): JsonObject = gateway.odSaveProjectFile(projectId, name, content, overwrite = overwrite)

    override suspend fun uploadFiles(projectId: String, sources: List<UploadSource>): JsonObject =
        gateway.odUploadProjectFiles(projectId, sources)

    override suspend fun renameFile(projectId: String, from: String, to: String): JsonObject =
        gateway.odRenameProjectFile(projectId, from, to)

    override suspend fun deleteFile(projectId: String, path: String): JsonObject =
        gateway.odDeleteProjectFile(projectId, path)

    override suspend fun listVersions(projectId: String, path: String): JsonObject =
        gateway.odProjectFileVersions(projectId, path)

    override suspend fun versionContent(projectId: String, path: String, versionId: String): JsonObject =
        gateway.odProjectFileVersion(projectId, path, versionId)

    override suspend fun restoreVersion(projectId: String, path: String, versionId: String): JsonObject =
        gateway.odRestoreProjectFileVersion(projectId, path, versionId)
}

private fun mimeLooksBinary(mime: String): Boolean {
    val value = mime.lowercase()
    if (value.startsWith("image/") || value.startsWith("video/") || value.startsWith("audio/") ||
        value.startsWith("font/")
    ) {
        return true
    }
    return value == "application/pdf" || value == "application/zip" || value == "application/octet-stream"
}

/** The text editor's state for one opened (or just-created) project file. */
internal data class OpenProjectFile(
    val path: String,
    val text: String = "",
    val original: String = "",
    val truncated: Boolean = false,
    val binary: Boolean = false,
    val loaded: Boolean = false,
    val size: Long? = null,
    val mime: String? = null,
    val kind: String? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val dirty: Boolean get() = loaded && text != original
    val editable: Boolean get() = loaded && !loading && !saving && !binary && !truncated
}

internal data class ProjectFileVersions(
    val path: String,
    val items: List<OdFileVersion> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class ProjectFileVersionContent(
    val versionId: String,
    val label: String? = null,
    val content: String = "",
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class ProjectFilesState(
    /** The mutation in flight (`upload`, `rename`, `delete`, `restore:<id>`), or null. */
    val busy: String? = null,
    /** One-shot snackbar text and whether it is an error. */
    val message: String? = null,
    val messageIsError: Boolean = false,
    val messageId: Int = 0,
    /** Bumped after every successful mutation so the shared file list refreshes. */
    val filesRevision: Int = 0,
    val file: OpenProjectFile? = null,
    val versions: ProjectFileVersions? = null,
    val versionContent: ProjectFileVersionContent? = null,
    val creating: Boolean = false,
    val createError: String? = null,
    val createSucceeded: Int = 0,
)

/**
 * Project files: open a text file, edit and save it, create a new one, upload picked files, rename,
 * delete, and inspect or restore HTML versions. Mutations are single-flight so a double tap cannot
 * send two writes; a successful mutation bumps [ProjectFilesState.filesRevision] so the screen's
 * shared `files:<projectId>` cache is read again.
 */
internal class ProjectFilesViewModel(
    private val projectId: String,
    private val api: () -> ProjectFilesApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(ProjectFilesState())
    val state: StateFlow<ProjectFilesState> = _state.asStateFlow()

    private var openSeq = 0
    private var versionsSeq = 0
    private var versionSeq = 0

    fun messageShown(id: Int) {
        _state.update { if (it.messageId == id) it.copy(message = null, messageIsError = false) else it }
    }

    fun openFile(path: String, force: Boolean = false) {
        if (!force && _state.value.file?.path == path && _state.value.file?.loading != true) return
        val client = api()
        if (client == null) {
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        val seq = ++openSeq
        _state.update {
            it.copy(
                file = OpenProjectFile(path = path, loading = true),
                versionContent = null,
            )
        }
        viewModelScope.launch {
            try {
                val preview = client.previewText(projectId, path).fileTextPreview()
                if (seq != openSeq) return@launch
                _state.update { state ->
                    if (state.file?.path != path) return@update state
                    state.copy(
                         file = OpenProjectFile(
                             path = path,
                             text = preview.text,
                             original = preview.text,
                             truncated = preview.truncated,
                             binary = preview.isBinary,
                             loaded = true,
                             size = preview.size,
                             mime = preview.mime,
                             kind = preview.kind,
                             loading = false,
                         ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != openSeq) return@launch
                _state.update { state ->
                    val current = state.file
                    if (current?.path != path) state else state.copy(file = current.copy(loading = false, error = describe(e)))
                }
            }
        }
    }

    fun updateDraft(text: String) {
        _state.update { state ->
            val file = state.file ?: return@update state
            if (!file.editable) state else state.copy(file = file.copy(text = text))
        }
    }

    fun closeOpenFile() {
        openSeq++
        _state.update { it.copy(file = null) }
    }

    fun saveOpenFile() {
        val file = _state.value.file ?: return
        if (file.saving || !file.editable || !file.dirty) return
        val client = api()
        if (client == null) {
            _state.update { state ->
                state.copy(file = state.file?.copy(error = "This phone is not paired with a gateway."))
            }
            return
        }
        val path = file.path
        val text = file.text
        val seq = openSeq
        _state.update { state ->
            state.copy(file = state.file?.copy(saving = true, error = null))
        }
        viewModelScope.launch {
            try {
                val answer = client.saveFile(projectId, path, text, overwrite = true)
                if (seq != openSeq) return@launch
                val warning = answer.fileVersionWarning()
                _state.update { state ->
                    val current = state.file
                    if (current?.path != path) return@update state
                    state.copy(
                        file = current.copy(
                            original = text,
                            saving = false,
                            error = null,
                            size = current.size ?: text.encodeToByteArray().size.toLong(),
                        ),
                        filesRevision = state.filesRevision + 1,
                    )
                }
                notify(if (warning == null) "Saved $path" else "Saved $path. $warning")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != openSeq) return@launch
                _state.update { state ->
                    val current = state.file
                    if (current?.path != path) state else state.copy(file = current.copy(saving = false, error = describe(e)))
                }
            }
        }
    }

    fun createFile(name: String, content: String) {
        if (_state.value.creating) return
        val path = normalizeProjectFilePath(name)
        if (path == null) {
            _state.update {
                it.copy(createError = "Use a project-relative file name with no leading slash or \"..\".")
            }
            return
        }
        val client = api()
        if (client == null) {
            _state.update { it.copy(createError = "This phone is not paired with a gateway.") }
            return
        }
        _state.update { it.copy(creating = true, createError = null) }
        viewModelScope.launch {
            try {
                client.saveFile(projectId, path, content, overwrite = false)
                openSeq++
                _state.update { state ->
                    state.copy(
                        creating = false,
                        createError = null,
                        createSucceeded = state.createSucceeded + 1,
                        filesRevision = state.filesRevision + 1,
                         file = OpenProjectFile(
                             path = path,
                             text = content,
                             original = content,
                             loaded = true,
                             size = content.encodeToByteArray().size.toLong(),
                             mime = if (path.endsWith(".html", ignoreCase = true)) "text/html" else null,
                         ),
                    )
                }
                notify("Created $path")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(creating = false, createError = describe(e)) }
            }
        }
    }

    /** Closes the result of a create once the dialog has taken it (or after a failed attempt). */
    fun acknowledgeCreate() {
        _state.update { it.copy(createSucceeded = 0, createError = null) }
    }

    fun dismissCreateError() {
        _state.update { it.copy(createError = null) }
    }

    fun uploadFiles(sources: List<UploadSource>) {
        if (sources.isEmpty()) return
        if (sources.size > OdWorkspaceLimits.MAX_UPLOAD_FILES) {
            notify("Up to ${OdWorkspaceLimits.MAX_UPLOAD_FILES} files can be uploaded at once.", error = true)
            return
        }
        if (!begin("upload")) return
        val client = api()
        if (client == null) {
            end()
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        viewModelScope.launch {
            try {
                val answer = client.uploadFiles(projectId, sources)
                val answerCount = answer.objects("files").size
                val count = if (answerCount > 0) answerCount else sources.size
                _state.update { it.copy(filesRevision = it.filesRevision + 1) }
                notify(if (count == 1) "Uploaded 1 file" else "Uploaded $count files")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notify(describe(e), error = true)
            } finally {
                end()
            }
        }
    }

    fun renameFile(from: String, to: String) {
        val target = normalizeProjectFilePath(to)
        if (target == null) {
            notify("Use a project-relative file name with no leading slash or \"..\".", error = true)
            return
        }
        if (target == from) return
        if (!begin("rename")) return
        val client = api()
        if (client == null) {
            end()
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        viewModelScope.launch {
            try {
                client.renameFile(projectId, from, target)
                _state.update { state ->
                    state.copy(
                        filesRevision = state.filesRevision + 1,
                        file = if (state.file?.path == from) null else state.file,
                        versions = if (state.versions?.path == from) null else state.versions,
                        versionContent = if (state.versions?.path == from) null else state.versionContent,
                    )
                }
                notify("Renamed to $target")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notify(describe(e), error = true)
            } finally {
                end()
            }
        }
    }

    fun deleteFile(path: String) {
        if (!begin("delete")) return
        val client = api()
        if (client == null) {
            end()
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        viewModelScope.launch {
            try {
                client.deleteFile(projectId, path)
                _state.update { state ->
                    state.copy(
                        filesRevision = state.filesRevision + 1,
                        file = if (state.file?.path == path) null else state.file,
                        versions = if (state.versions?.path == path) null else state.versions,
                        versionContent = if (state.versions?.path == path) null else state.versionContent,
                    )
                }
                notify("Deleted $path")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notify(describe(e), error = true)
            } finally {
                end()
            }
        }
    }

    fun loadVersions(path: String) {
        val client = api()
        if (client == null) {
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        val seq = ++versionsSeq
        versionSeq++
        _state.update {
            it.copy(
                versions = ProjectFileVersions(path = path, loading = true),
                versionContent = null,
            )
        }
        viewModelScope.launch {
            try {
                val answer = client.listVersions(projectId, path)
                if (seq != versionsSeq) return@launch
                _state.update { state ->
                    if (state.versions?.path != path) return@update state
                    state.copy(versions = ProjectFileVersions(path = path, items = answer.fileVersions()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != versionsSeq) return@launch
                _state.update { state ->
                    val current = state.versions
                    if (current?.path != path) {
                        state
                    } else {
                        state.copy(versions = current.copy(loading = false, error = describe(e)))
                    }
                }
            }
        }
    }

    fun openVersion(versionId: String) {
        val current = _state.value.versions ?: return
        val client = api()
        if (client == null) {
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        val seq = ++versionSeq
        val label = current.items.firstOrNull { it.id == versionId }?.title
        _state.update {
            it.copy(versionContent = ProjectFileVersionContent(versionId = versionId, label = label, loading = true))
        }
        viewModelScope.launch {
            try {
                val answer = client.versionContent(projectId, current.path, versionId)
                if (seq != versionSeq) return@launch
                _state.update { state ->
                    val current = state.versionContent
                    if (current?.versionId != versionId) return@update state
                    state.copy(
                        versionContent = current.copy(
                            content = answer.fileVersionContent().orEmpty(),
                            loading = false,
                            error = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != versionSeq) return@launch
                _state.update { state ->
                    val current = state.versionContent
                    if (current?.versionId != versionId) {
                        state
                    } else {
                        state.copy(versionContent = current.copy(loading = false, error = describe(e)))
                    }
                }
            }
        }
    }

    fun closeVersionContent() {
        versionSeq++
        _state.update { it.copy(versionContent = null) }
    }

    fun restoreVersion(versionId: String) {
        val current = _state.value.versions ?: return
        if (!begin("restore:$versionId")) return
        val client = api()
        if (client == null) {
            end()
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        val path = current.path
        val label = current.items.firstOrNull { it.id == versionId }?.title ?: "version"
        viewModelScope.launch {
            try {
                val answer = client.restoreVersion(projectId, path, versionId)
                val warning = answer.fileVersionWarning()
                _state.update { state ->
                    state.copy(filesRevision = state.filesRevision + 1, versionContent = null)
                }
                notify(if (warning == null) "Restored $label" else "Restored $label. $warning")
                loadVersions(path)
                if (_state.value.file?.path == path) openFile(path, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notify(describe(e), error = true)
            } finally {
                end()
            }
        }
    }

    private fun begin(action: String): Boolean {
        if (_state.value.busy != null) return false
        _state.update { it.copy(busy = action) }
        return true
    }

    private fun end() {
        _state.update { it.copy(busy = null) }
    }

    private fun notify(text: String, error: Boolean = false) {
        _state.update {
            it.copy(
                message = text,
                messageIsError = error,
                messageId = it.messageId + 1,
            )
        }
    }
}

/**
 * A project-relative path the daemon will accept: no leading slash, drive letter, control or
 * empty/`.`/`..` segment, and no reserved internal directory.
 */
internal fun normalizeProjectFilePath(raw: String): String? {
    val path = raw.trim().replace('\\', '/')
    if (path.isEmpty() || path.length > 1024) return null
    if (path.startsWith('/') || Regex("^[A-Za-z]:/").containsMatchIn(path)) return null
    if (path.any { it.code < 0x20 || it == '\u007f' }) return null
    val segments = path.split('/')
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
    if (segments.any { it == ".file-versions" || it == ".live-artifacts" }) return null
    return path
}

/** The file name part of a project-relative path, for labels. */
internal fun projectFileDisplayName(path: String): String =
    path.substringAfterLast('/').ifBlank { path }
