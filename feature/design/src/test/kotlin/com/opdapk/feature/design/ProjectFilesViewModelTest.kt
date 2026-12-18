package com.opdapk.feature.design

import com.opdapk.core.model.parseObject
import com.opdapk.core.network.BytesUploadSource
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The project Files screen state machine: open/save, read-only files, create, upload, rename, delete, versions. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectFilesViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    @Test
    fun openingATextFileLoadsItAndSavingOverwritesIt() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.previewAnswer = {
            parseObject(
                """{"text":"<h1>Hi</h1>","truncated":false,"size":11,"limit":262144,
                   "mime":"text/html","kind":"html"}""",
            )
        }
        api.saveAnswer = { parseObject("""{"file":{"name":"index.html","size":20}}""") }
        val viewModel = ProjectFilesViewModel("p1") { api }

        viewModel.openFile("index.html")
        advanceUntilIdle()
        val opened = viewModel.state.value.file
        assertNotNull(opened)
        assertTrue(opened!!.loaded)
        assertTrue(opened.editable)
        assertFalse(opened.dirty)
        assertEquals("<h1>Hi</h1>", opened.text)

        viewModel.updateDraft("<h1>Changed</h1>")
        assertTrue(viewModel.state.value.file!!.dirty)

        viewModel.saveOpenFile()
        advanceUntilIdle()
        val saved = viewModel.state.value.file!!
        assertEquals("<h1>Changed</h1>", saved.original)
        assertFalse(saved.dirty)
        assertFalse(saved.saving)
        assertEquals(1, viewModel.state.value.filesRevision)
        assertEquals("Saved index.html", viewModel.state.value.message)
        val call = api.saves.single()
        assertEquals("index.html", call.name)
        assertEquals("<h1>Changed</h1>", call.content)
        assertTrue("editing an existing file overwrites it", call.overwrite)
    }

    @Test
    fun binaryAndTruncatedFilesOpenReadOnlyAndNeverSave() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.previewAnswer = {
            parseObject("""{"text":"PNG","truncated":false,"size":3,"mime":"image/png","kind":"image"}""")
        }
        val viewModel = ProjectFilesViewModel("p1") { api }
        viewModel.openFile("logo.png")
        advanceUntilIdle()

        val binary = viewModel.state.value.file!!
        assertTrue(binary.loaded)
        assertTrue(binary.binary)
        assertFalse(binary.editable)
        viewModel.updateDraft("changed")
        assertEquals("PNG", viewModel.state.value.file!!.text)
        viewModel.saveOpenFile()
        advanceUntilIdle()
        assertTrue(api.saves.isEmpty())

        api.previewAnswer = {
            parseObject("""{"text":"first part","truncated":true,"size":900000,"limit":262144,
               "mime":"text/plain","kind":"text"}""")
        }
        viewModel.openFile("huge.txt", force = true)
        advanceUntilIdle()
        val truncated = viewModel.state.value.file!!
        assertTrue(truncated.truncated)
        assertFalse(truncated.editable)
        assertFalse(truncated.dirty)
    }

    @Test
    fun createValidatesThePathAndNeverOverwrites() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.saveAnswer = { parseObject("""{"file":{"name":"pages/new.html"}}""") }
        val viewModel = ProjectFilesViewModel("p1") { api }

        viewModel.createFile("../escape.html", "x")
        assertNotNull(viewModel.state.value.createError)
        assertTrue(api.saves.isEmpty())

        viewModel.createFile("pages/new.html", "<p>new</p>")
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.createSucceeded)
        assertEquals(1, viewModel.state.value.filesRevision)
        val created = viewModel.state.value.file!!
        assertEquals("pages/new.html", created.path)
        assertEquals("<p>new</p>", created.text)
        assertTrue(created.loaded)
        assertTrue(created.editable)
        val call = api.saves.single()
        assertEquals("pages/new.html", call.name)
        assertFalse("creating a new file must not overwrite an existing one", call.overwrite)

        viewModel.acknowledgeCreate()
        assertEquals(0, viewModel.state.value.createSucceeded)

        api.saveAnswer = {
            throw GatewayException("FILE_EXISTS", "A file named pages/new.html already exists.", httpStatus = 409)
        }
        viewModel.createFile("pages/new.html", "again")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.createError.orEmpty().contains("already exists"))
        assertEquals(0, viewModel.state.value.createSucceeded)
    }

    @Test
    fun uploadIsSingleFlightBumpsRevisionAndCapsTheBatch() = runTest(dispatcher) {
        val api = FakeFilesApi()
        val gate = CompletableDeferred<JsonObject>()
        api.uploadAnswer = { gate.await() }
        val viewModel = ProjectFilesViewModel("p1") { api }

        val thirteen = (1..13).map { BytesUploadSource(byteArrayOf(1), "f$it.txt") }
        viewModel.uploadFiles(thirteen)
        assertTrue(api.uploadBatches.isEmpty())
        assertTrue(viewModel.state.value.messageIsError)

        val sources = listOf(
            BytesUploadSource("a".encodeToByteArray(), "a.txt"),
            BytesUploadSource("b".encodeToByteArray(), "b.txt"),
        )
        viewModel.uploadFiles(sources)
        advanceUntilIdle()
        viewModel.uploadFiles(sources)
        advanceUntilIdle()
        assertEquals(1, api.uploadBatches.size)
        assertEquals("upload", viewModel.state.value.busy)

        gate.complete(parseObject("""{"files":[{"name":"a.txt"},{"name":"b.txt"}]}"""))
        advanceUntilIdle()
        assertNull(viewModel.state.value.busy)
        assertEquals(1, viewModel.state.value.filesRevision)
        assertEquals("Uploaded 2 files", viewModel.state.value.message)
    }

    @Test
    fun renameAndDeleteRefreshTheListAndCloseTheAffectedEditor() = runTest(dispatcher) {
        val api = FakeFilesApi()
        val viewModel = ProjectFilesViewModel("p1") { api }
        viewModel.openFile("index.html")
        advanceUntilIdle()
        assertEquals("index.html", viewModel.state.value.file?.path)

        viewModel.renameFile("index.html", "../bad")
        assertTrue(viewModel.state.value.messageIsError)
        assertTrue(api.renames.isEmpty())

        viewModel.renameFile("index.html", "pages/home.html")
        advanceUntilIdle()
        assertEquals(Triple("p1", "index.html", "pages/home.html"), api.renames.single())
        assertNull(viewModel.state.value.file)
        assertEquals(1, viewModel.state.value.filesRevision)
        assertEquals("Renamed to pages/home.html", viewModel.state.value.message)

        viewModel.deleteFile("old.txt")
        advanceUntilIdle()
        assertEquals(listOf("old.txt" to "p1"), api.deletes)
        assertEquals(2, viewModel.state.value.filesRevision)
        assertEquals("Deleted old.txt", viewModel.state.value.message)
    }

    @Test
    fun versionsListViewAndRestoreReloadTheOpenFileAndRecordTheWarning() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.versionsAnswer = {
            parseObject(
                """{"file":{"name":"index.html"},"versions":[
                   {"id":"v2","version":2,"label":"Latest","current":true,"source":"ai","createdAt":2},
                   {"id":"v1","version":1,"label":"First","current":false,"source":"manual","createdAt":1}]}""",
            )
        }
        api.versionContentAnswer = {
            parseObject("""{"version":{"id":"v1"},"content":"<h1>old</h1>"}""")
        }
        api.restoreAnswer = {
            parseObject(
                """{"file":{"name":"index.html"},"version":{"id":"v3"},"versionWarning":{"message":"History capture failed."}}""",
            )
        }
        val viewModel = ProjectFilesViewModel("p1") { api }
        viewModel.openFile("index.html")
        advanceUntilIdle()
        assertEquals(1, api.previews.size)

        viewModel.loadVersions("index.html")
        advanceUntilIdle()
        val versions = viewModel.state.value.versions!!
        assertEquals(listOf("v2", "v1"), versions.items.map { it.id })
        assertEquals("Latest", versions.items.first().title)
        assertTrue(versions.items.first().current)

        viewModel.openVersion("v1")
        advanceUntilIdle()
        assertEquals("<h1>old</h1>", viewModel.state.value.versionContent?.content)
        assertEquals("First", viewModel.state.value.versionContent?.label)

        viewModel.restoreVersion("v1")
        advanceUntilIdle()
        assertEquals(Triple("p1", "index.html", "v1"), api.restores.single())
        assertEquals(1, viewModel.state.value.filesRevision)
        assertTrue(viewModel.state.value.message.orEmpty().contains("Restored First"))
        assertTrue(viewModel.state.value.message.orEmpty().contains("History capture failed."))
        assertEquals("the versions list reloads after a restore", 2, api.versionListCalls)
        assertEquals("an open file is reloaded after a restore", 2, api.previews.size)
    }

    @Test
    fun aFailedSaveKeepsTheDraftEditableForAnotherTry() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.previewAnswer = { parseObject("""{"text":"v1","truncated":false,"mime":"text/plain"}""") }
        api.saveAnswer = { throw GatewayException("upstream_error", "The daemon failed.") }
        val viewModel = ProjectFilesViewModel("p1") { api }
        viewModel.openFile("note.txt")
        advanceUntilIdle()
        viewModel.updateDraft("v2")

        viewModel.saveOpenFile()
        advanceUntilIdle()
        val failed = viewModel.state.value.file!!
        assertTrue(failed.loaded)
        assertTrue(failed.editable)
        assertTrue(failed.dirty)
        assertTrue(failed.error.orEmpty().contains("daemon failed"))
        assertEquals(0, viewModel.state.value.filesRevision)

        api.saveAnswer = { parseObject("""{"file":{"name":"note.txt"}}""") }
        viewModel.saveOpenFile()
        advanceUntilIdle()
        val saved = viewModel.state.value.file!!
        assertNull(saved.error)
        assertFalse(saved.dirty)
        assertEquals("v2", saved.original)
        assertEquals(1, viewModel.state.value.filesRevision)
    }

    @Test
    fun aFailedOpenIsShownAndCanBeRetried() = runTest(dispatcher) {
        val api = FakeFilesApi()
        api.previewAnswer = { throw GatewayException("not_found", "No such file.") }
        val viewModel = ProjectFilesViewModel("p1") { api }

        viewModel.openFile("missing.txt")
        advanceUntilIdle()
        val failed = viewModel.state.value.file!!
        assertFalse(failed.loaded)
        assertFalse(failed.editable)
        assertTrue(failed.error.orEmpty().contains("No such file"))

        api.previewAnswer = { parseObject("""{"text":"ok","truncated":false,"mime":"text/plain"}""") }
        viewModel.openFile("missing.txt", force = true)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.file!!.loaded)
        assertEquals("ok", viewModel.state.value.file!!.text)
    }

    private data class SaveCall(val name: String, val content: String, val overwrite: Boolean)

    private class FakeFilesApi : ProjectFilesApi {
        var previewAnswer: suspend () -> JsonObject = {
            parseObject("""{"text":"","truncated":false,"mime":"text/plain"}""")
        }
        var saveAnswer: suspend () -> JsonObject = { parseObject("""{"file":{}}""") }
        var uploadAnswer: suspend () -> JsonObject = { parseObject("""{"files":[]}""") }
        var versionsAnswer: suspend () -> JsonObject = { parseObject("""{"versions":[]}""") }
        var versionContentAnswer: suspend () -> JsonObject = { parseObject("""{"content":""}""") }
        var restoreAnswer: suspend () -> JsonObject = { parseObject("""{"file":{}}""") }

        val previews = mutableListOf<String>()
        val saves = mutableListOf<SaveCall>()
        val uploadBatches = mutableListOf<List<UploadSource>>()
        val renames = mutableListOf<Triple<String, String, String>>()
        val deletes = mutableListOf<Pair<String, String>>()
        val restores = mutableListOf<Triple<String, String, String>>()
        var versionListCalls = 0
            private set

        override suspend fun previewText(projectId: String, path: String): JsonObject {
            previews += path
            return previewAnswer()
        }

        override suspend fun saveFile(
            projectId: String,
            name: String,
            content: String,
            overwrite: Boolean,
        ): JsonObject {
            saves += SaveCall(name, content, overwrite)
            return saveAnswer()
        }

        override suspend fun uploadFiles(projectId: String, sources: List<UploadSource>): JsonObject {
            uploadBatches += sources
            return uploadAnswer()
        }

        override suspend fun renameFile(projectId: String, from: String, to: String): JsonObject {
            renames += Triple(projectId, from, to)
            return parseObject("""{"file":{"name":"$to"}}""")
        }

        override suspend fun deleteFile(projectId: String, path: String): JsonObject {
            deletes += path to projectId
            return parseObject("""{"ok":true}""")
        }

        override suspend fun listVersions(projectId: String, path: String): JsonObject {
            versionListCalls++
            return versionsAnswer()
        }

        override suspend fun versionContent(projectId: String, path: String, versionId: String): JsonObject =
            versionContentAnswer()

        override suspend fun restoreVersion(projectId: String, path: String, versionId: String): JsonObject {
            restores += Triple(projectId, path, versionId)
            return restoreAnswer()
        }
    }
}
