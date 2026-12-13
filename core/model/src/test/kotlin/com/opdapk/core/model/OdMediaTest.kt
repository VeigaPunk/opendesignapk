package com.opdapk.core.model

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The project-media payloads the gateway forwards from the Open Design daemon. Every fixture is a
 * slice of the daemon's own answer, plus fields a later daemon may add; the wrappers must keep
 * reading through both.
 */
class OdMediaTest {

    private val requestJson: Json = Json(OpdJson) { encodeDefaults = true }

    private fun parse(text: String): JsonObject = parseObject(text)

    // --- model catalogue -------------------------------------------------------------------------

    @Test
    fun staticCatalogueReadsEverySurface() {
        val list = OdMediaModelList(
            parse(
                """
                {
                  "providers": [{"id":"vela","label":"OpenDesign Cloud","hint":"managed","integrated":true,
                                 "credentialsRequired":false,"newProviderField":"ignored"}],
                  "image": [
                    {"id":"vela/nano-banana-2-lite","label":"nano-banana-2-lite (Cloud)",
                     "hint":"fast managed image","provider":"vela","caps":["t2i","i2i"],"default":true,
                     "priceUsdPerImage":0.042},
                    {"id":"gpt-image-2","label":"gpt-image-2","provider":"openai","caps":["t2i"]}
                  ],
                  "video": [{"id":"vela/seedance-2","label":"seedance-2","provider":"vela","caps":["t2v"]}],
                  "audio": {
                    "music": [{"id":"suno-v5","label":"suno-v5","provider":"suno","caps":["music"]}],
                    "speech": [{"id":"minimax-tts","label":"minimax-tts","provider":"minimax","caps":["tts"]}],
                    "sfx": [{"id":"elevenlabs-sfx","label":"elevenlabs-sfx","provider":"elevenlabs","caps":["sfx"]}]
                  },
                  "aspects": ["1:1","16:9","9:16"],
                  "videoLengthsSec": [3,5,8],
                  "audioDurationsSec": [5,10,30],
                  "aFieldThisAppDoesNotKnow": {"deep": true}
                }
                """.trimIndent(),
            ),
        )
        assertFalse(list.isCloudCatalogue)
        assertEquals(listOf("vela/nano-banana-2-lite", "gpt-image-2"), list.image.map { it.id })
        assertEquals(listOf("vela/seedance-2"), list.video.map { it.id })
        assertEquals(
            listOf("suno-v5", "minimax-tts", "elevenlabs-sfx"),
            list.audio.map { it.id },
        )
        assertEquals(listOf("minimax-tts"), list.audioModels("speech").map { it.id })
        assertEquals(listOf("1:1", "16:9", "9:16"), list.aspects)
        assertEquals(listOf(3, 5, 8), list.videoLengthsSec)
        assertEquals(listOf(5, 10, 30), list.audioDurationsSec)
        assertEquals("OpenDesign Cloud", list.providers.first().label)
        assertTrue(list.providers.first().integrated)
        assertFalse(list.providers.first().requiresCredentials)
        val cloudModel = list.image.first()
        assertTrue(cloudModel.isCloud)
        assertTrue(cloudModel.acceptsImageReference)
        assertTrue(cloudModel.isDefault)
        assertFalse(list.image.last().acceptsImageReference)
        assertFalse(list.isEmpty())
    }

    @Test
    fun cloudCatalogueReadsAccountModelsOnly() {
        val list = OdMediaModelList(
            parse(
                """
                {
                  "source": "account_workspace_catalogue",
                  "video": [{"id":"vela/video-2","label":"video-2","hint":"workspace","provider":"vela","caps":["t2v"]}],
                  "image": [{"id":"vela/nano-banana-2-lite","label":"nano-banana-2-lite","provider":"vela","caps":["t2i","i2i"]}],
                  "unknownExtra": [1,2,3]
                }
                """.trimIndent(),
            ),
        )
        assertTrue(list.isCloudCatalogue)
        assertEquals("account_workspace_catalogue", list.source)
        assertEquals(listOf("vela/nano-banana-2-lite"), list.models("image").map { it.id })
        assertEquals(listOf("vela/video-2"), list.models("video").map { it.id })
        assertTrue(list.audio.isEmpty())
        assertTrue(list.aspects.isEmpty())
        assertTrue(list.videoLengthsSec.isEmpty())
    }

    @Test
    fun malformedCatalogueReadsAsEmpty() {
        val list = OdMediaModelList(parse("""{"image":"not-an-array","video":[1,2],"audio":[]}"""))
        assertTrue(list.image.isEmpty())
        assertTrue(list.video.isEmpty())
        assertTrue(list.audio.isEmpty())
        assertTrue(list.isEmpty())
        assertTrue(OdMediaModelList(JsonObject(emptyMap())).models(null).isEmpty())
    }

    // --- task rows and wait snapshots ------------------------------------------------------------

    @Test
    fun taskRowsReadFileProgressAndNextStep() {
        val tasks = OdMediaTasks(
            parse(
                """
                {
                  "tasks": [
                    {"taskId":"t-done","status":"done","surface":"image","model":"vela/nano-banana-2-lite",
                     "startedAt":1765000000000,"endedAt":1765000009000,"elapsed":9000,
                     "progressCount":3,"file":{"name":"media/out.png","size":184320,"mtime":1765000009000,
                     "kind":"image","mime":"image/png"},"sequence":42},
                    {"taskId":"t-failed","status":"failed","surface":"video","model":"vela/seedance-2",
                     "startedAt":1765000000000,"progress":["queued","calling"],
                     "error":{"message":"The provider refused this request.","code":"MEDIA_DISPATCH_FAILED",
                              "subject":"prompt","retryable":false,"nextStep":"revise-request"}},
                    {"taskId":"t-weird","status":"paused-by-a-newer-daemon"}
                  ],
                  "total": 3
                }
                """.trimIndent(),
            ),
        )
        val (done, failed, weird) = tasks.tasks
        assertEquals("t-done", done.taskId)
        assertTrue(done.isDone)
        assertTrue(done.isTerminal)
        assertEquals(3, done.progressCount)
        assertEquals("media/out.png", done.file?.name)
        assertEquals(184320L, done.file?.size)
        assertEquals("image/png", done.file?.mime)
        assertEquals(42L, done.raw.long("sequence"))

        assertEquals("t-failed", failed.taskId)
        assertEquals(2, failed.progressCount)
        assertEquals("revise-request", failed.error?.nextStep)
        assertEquals("MEDIA_DISPATCH_FAILED", failed.error?.code)

        // A status added after this app shipped is not treated as finished or live.
        assertEquals("t-weird", weird.taskId)
        assertFalse(weird.isDone)
        assertFalse(weird.isTerminal)
        assertFalse(weird.isActive)
        assertNull(weird.file)
        assertNull(weird.error)
    }

    @Test
    fun taskListAcceptsABareArray() {
        val tasks = OdMediaTasks(OpdJson.parseToJsonElement("""[{"taskId":"a","status":"queued"}]"""))
        assertEquals(listOf("a"), tasks.tasks.map { it.taskId })
        assertTrue(OdMediaTasks(parse("""{"notTasks":[]}""")).tasks.isEmpty())
    }

    @Test
    fun waitSnapshotReadsCursorAndFinalFile() {
        val running = OdMediaTaskSnapshot(
            parse("""{"taskId":"t1","status":"running","progress":["one","two"],"nextSince":2}"""),
        )
        assertTrue(running.isActive)
        assertFalse(running.isTerminal)
        assertEquals(listOf("one", "two"), running.progress)
        assertEquals(2L, running.nextSince)
        assertNull(running.file)

        val done = OdMediaTaskSnapshot(
            parse(
                """
                {"taskId":"t1","status":"done","startedAt":1,"endedAt":2,"progress":[],"nextSince":4,
                 "file":{"name":"image.png","size":10,"kind":"image"}}
                """.trimIndent(),
            ),
        )
        assertTrue(done.isDone)
        assertEquals("image.png", done.file?.name)
        assertEquals(4L, done.nextSince)
    }

    // --- job result ------------------------------------------------------------------------------

    @Test
    fun odMediaJobCarriesFilesAssetsAndPlaceholder() {
        val job = OpdJson.decodeFromString<Job>(
            """
            {
              "id":"job-1","kind":"od.media","status":"succeeded","providerTaskId":"task-1",
              "assetIds":["asset-1"],"createdAt":"2026-12-12T10:00:00Z",
              "result":{"taskId":"task-1","projectId":"proj-1","placeholder":true,
                        "files":[{"name":"out.png","path":"media/out.png","mime":"image/png","bytes":2048}],
                        "assetIds":["asset-1"],"extra":"ignored"},
              "futureField":true
            }
            """.trimIndent(),
        )
        assertEquals(JobKinds.OD_MEDIA, job.kind)
        val result = job.mediaResult()
        assertEquals("task-1", result?.taskId)
        assertEquals("proj-1", result?.projectId)
        assertTrue(result?.placeholder == true)
        assertTrue(result?.hasOutput == true)
        assertEquals("media/out.png", result?.files?.first()?.path)
        assertEquals(2048L, result?.files?.first()?.bytes)
        assertEquals(listOf("asset-1"), result?.assetIds)
        assertEquals("Design media", JobKinds.label(job.kind))
    }

    @Test
    fun resultOfAnotherKindIsNotAReadAsMedia() {
        val job = OpdJson.decodeFromString<Job>("""{"id":"j","kind":"amr.image","result":{"files":[]}}""")
        assertNull(job.mediaResult())
    }

    @Test
    fun assetOriginAndKindDecode() {
        val asset = OpdJson.decodeFromString<Asset>(
            """
            {"id":"a1","kind":"image","origin":"od-media","synthetic":true,"bytes":10,"name":"out.png",
             "provenance":{"source":"open-design","projectId":"p","intentionalStub":false,
                           "usedStubFallback":false},"originUnknownToThisApp":"x"}
            """.trimIndent(),
        )
        assertEquals(AssetOrigin.OD_MEDIA, asset.origin)
        assertEquals("Design media", asset.origin.label)
        assertTrue(asset.requiresDisclosure)
        assertFalse(asset.provenance?.bool("intentionalStub") == true)

        val unknown = OpdJson.decodeFromString<Asset>("""{"id":"a2","origin":"a-new-origin"}""")
        assertEquals(AssetOrigin.UNKNOWN, unknown.origin)
    }

    // --- request encoding ------------------------------------------------------------------------

    @Test
    fun requestOmitsUnsetFieldsAndCarriesConfirmWhenAsked() {
        val unconfirmed = OdMediaGenerateRequest(
            surface = OdMediaSurfaces.IMAGE,
            model = "vela/nano-banana-2-lite",
            prompt = "a red door",
        )
        val first = requestJson.encodeToString(unconfirmed)
        assertTrue(first.contains(""""surface":"image""""))
        assertTrue(first.contains(""""model":"vela/nano-banana-2-lite""""))
        assertTrue(first.contains(""""prompt":"a red door""""))
        assertFalse(first.contains("confirm"))
        assertFalse(first.contains("aspect"))
        assertFalse(first.contains("null"))

        val confirmed = unconfirmed.copy(
            aspect = "1:1",
            images = listOf("refs/a.png"),
            confirm = true,
        )
        val second = requestJson.encodeToString(confirmed)
        assertTrue(second.contains(""""confirm":true"""))
        assertTrue(second.contains(""""aspect":"1:1""""))
        assertTrue(second.contains(""""images":["refs/a.png"]"""))
    }

    @Test
    fun referenceNamesCombineSingleAndList() {
        val request = OdMediaGenerateRequest(
            surface = OdMediaSurfaces.IMAGE,
            model = "m",
            image = "a.png",
            images = listOf("b.png", " "),
        )
        assertEquals(listOf("a.png", "b.png"), request.imageReferenceNames)
        assertTrue(
            OdMediaGenerateRequest(surface = OdMediaSurfaces.IMAGE, model = "m").imageReferenceNames.isEmpty(),
        )
    }

    @Test
    fun generateReceiptToleratesAShapeChange() {
        val withJob = OdMediaGenerateResponse(
            parse("""{"job":{"id":"job-1","kind":"od.media","status":"queued"},"taskId":"task-1"}"""),
        )
        assertEquals("task-1", withJob.taskId)
        assertEquals("job-1", withJob.job?.id)

        val taskIdOnly = OdMediaGenerateResponse(
            parse("""{"job":{"id":"job-2","kind":"od.media","providerTaskId":"task-2"}}"""),
        )
        assertEquals("task-2", taskIdOnly.taskId)
        assertEquals("job-2", taskIdOnly.job?.id)

        assertNull(OdMediaGenerateResponse(parse("{}")).job)
    }
}
