package com.opdapk.feature.pipeline

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ClipRange
import com.opdapk.core.model.DraftFields
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Job
import com.opdapk.core.model.MetadataRequest
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.Platform
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.UploadSurface
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PipelineViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun pipelineTest(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcher.scheduler) { body() }

    /** A pipeline with its platforms loaded, the first one (or the restored one) chosen and [assetId] picked. */
    private fun TestScope.pipeline(
        gateway: PipelineGateway,
        env: FakePipelineEnvironment = FakePipelineEnvironment(gateway),
        handle: SavedStateHandle = SavedStateHandle(),
        assetId: String? = "src-1",
        title: String = "Harbour at dusk",
    ): PipelineViewModel {
        val vm = PipelineViewModel(env, handle)
        advanceUntilIdle()
        if (vm.state.value.selection.platformId == null) {
            vm.state.value.platforms.firstOrNull()?.let { vm.selectPlatform(it.id) }
        }
        if (assetId != null) vm.selectAsset(assetId)
        vm.setTitle(title)
        return vm
    }

    /** Runs verify and lets it settle with [ok] as the gateway's verdict. */
    private fun TestScope.verify(vm: PipelineViewModel, gateway: PipelineGateway, ok: Boolean = true) {
        val previous = gateway.onStart
        gateway.onStart = { sent ->
            if (sent.route == PipelineGateway.VERIFY) {
                succeeded(sent.route, id = "verify-${gateway.sent.size}").copy(result = verdict(ok))
            } else {
                previous(sent)
            }
        }
        vm.runVerify()
        advanceUntilIdle()
        gateway.onStart = previous
    }

    // --- the outward path: disclosure, execute flag, resubmission, transport ---------------------

    @Test
    fun aDryRunOfASyntheticAssetSendsNothingUntilTheDisclosureIsAcknowledged() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway, FakePipelineEnvironment(gateway, assets = listOf(syntheticVideo())), assetId = "gen-1")
        assertTrue(vm.state.value.disclosurePending)

        vm.runUpload(execute = false)
        advanceUntilIdle()

        assertEquals(emptyList<String>(), gateway.routes())
        assertNotNull(vm.state.value.upload.message)

        vm.acknowledgeDisclosure()
        vm.runUpload(execute = false)
        advanceUntilIdle()

        assertEquals(
            listOf(
                UploadRequest(
                    surface = UploadSurface.API.wire,
                    action = null,
                    platform = "vimeo",
                    assetId = "gen-1",
                    execute = false,
                    ackDisclosure = true,
                    privacy = "nobody",
                    title = "Harbour at dusk",
                ),
            ),
            gateway.uploads,
        )
    }

    @Test
    fun aRealUploadOfASyntheticAssetSendsNothingUntilTheDisclosureIsAcknowledged() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway, FakePipelineEnvironment(gateway, assets = listOf(syntheticVideo())), assetId = "gen-1")
        verify(vm, gateway)

        vm.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(emptyList<UploadRequest>(), gateway.uploads)

        vm.acknowledgeDisclosure()
        vm.runUpload(execute = true)
        advanceUntilIdle()

        assertEquals(listOf(true to true), gateway.uploads.map { it.execute to it.ackDisclosure })
    }

    @Test
    fun aRealUploadWaitsForAPassingVerifyOfTheAssetBeingPublished() = pipelineTest {
        val gateway = PipelineGateway(
            onStart = { sent ->
                if (sent.route == PipelineGateway.RENDER) {
                    succeeded(sent.route).copy(result = buildJsonObject { put("asset", buildJsonObject { put("id", "out-1") }) })
                } else {
                    succeeded(sent.route)
                }
            },
        )
        val vm = pipeline(gateway)

        // Nothing verified yet: a dry run still checks, a real upload is refused.
        vm.runUpload(execute = false)
        advanceUntilIdle()
        vm.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(listOf(false), gateway.uploads.map { it.execute })
        assertTrue(vm.state.value.upload.failed)

        verify(vm, gateway, ok = false)
        vm.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(listOf(false), gateway.uploads.map { it.execute })

        verify(vm, gateway, ok = true)
        vm.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(listOf(false, true), gateway.uploads.map { it.execute })

        // A new render is a different file; the source's verdict does not cover it.
        vm.runRender()
        advanceUntilIdle()
        assertEquals("out-1", vm.state.value.renderedAsset?.id)
        vm.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(listOf("src-1", "src-1"), gateway.uploads.map { it.assetId })
    }

    @Test
    fun aDryRunSendsAnOverLimitTitleUnchangedSoTheGatewayCanRefuseIt() = pipelineTest {
        val limit = 128
        val longTitle = "a".repeat(limit + 1)
        val refusal = "title is ${longTitle.length} characters; Vimeo allows $limit"
        val gateway = PipelineGateway(
            onStart = { sent ->
                val upload = sent.body as? UploadRequest
                if (upload != null && (upload.title?.length ?: 0) > limit) {
                    throw GatewayException(code = "invalid_request", message = refusal, httpStatus = 400)
                }
                succeeded(sent.route)
            },
        )
        val vm = pipeline(gateway)
        verify(vm, gateway)
        vm.setTitle(longTitle)

        vm.runUpload(execute = false)
        advanceUntilIdle()

        assertEquals(listOf(longTitle to false), gateway.uploads.map { it.title to it.execute })
        assertEquals(refusal, vm.state.value.upload.message)
        assertTrue(vm.state.value.upload.failed)

        vm.runUpload(execute = true)
        advanceUntilIdle()

        assertEquals(listOf(longTitle to false, longTitle to true), gateway.uploads.map { it.title to it.execute })
    }

    @Test
    fun anUploadWithoutAMetadataDocumentStillSendsTheTypedDescription() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway)
        vm.setDescription("A dusk sail past the harbour")

        vm.runUpload(execute = false)
        advanceUntilIdle()

        assertNull(gateway.uploads.single().metadataAssetId)
        assertEquals("Harbour at dusk", gateway.uploads.single().title)
        assertEquals("A dusk sail past the harbour", gateway.uploads.single().description)
    }

    @Test
    fun aFailedUploadIsNeverResubmitted() = pipelineTest {
        val gateway = PipelineGateway(
            onStart = { sent -> running(sent.route) },
            onJob = { id -> failed(PipelineGateway.UPLOAD, id = id) },
        )
        val vm = pipeline(gateway)

        vm.runUpload(execute = false)
        advanceUntilIdle()
        advanceTimeBy(60_000)
        advanceUntilIdle()

        assertEquals(1, gateway.uploads.size)
        assertTrue(vm.state.value.upload.failed)
        assertFalse(vm.state.value.upload.isActive)
    }

    @Test
    fun aGatewayDisclosureRefusalWaitsForThePersonInsteadOfResending() = pipelineTest {
        val refusal = GatewayException(
            code = ErrorCodes.DISCLOSURE_UNACKNOWLEDGED,
            message = "acknowledge the disclosure step",
            httpStatus = 409,
        )
        val gateway = PipelineGateway(
            onStart = { sent ->
                val upload = sent.body as? UploadRequest
                if (upload != null && !upload.ackDisclosure) throw refusal
                succeeded(sent.route)
            },
        )
        val vm = pipeline(gateway)

        vm.runUpload(execute = false)
        advanceUntilIdle()
        assertEquals(refusal, vm.state.value.disclosureRequired)
        assertEquals("acknowledge the disclosure step", vm.state.value.upload.message)

        vm.acknowledgeDisclosure()
        advanceUntilIdle()
        assertEquals(1, gateway.uploads.size)

        vm.runUpload(execute = false)
        advanceUntilIdle()
        assertEquals(listOf(false, true), gateway.uploads.map { it.ackDisclosure })
        assertEquals(listOf(false, false), gateway.uploads.map { it.execute })
    }

    @Test
    fun theApiTransportIsUsedOnlyWhenThePlatformAdvertisesIt() = pipelineTest {
        val gateway = PipelineGateway(platformList = listOf(vimeo(apiAvailable = false)))
        val vm = pipeline(gateway)
        assertEquals(UploadSurface.WEB_BRIDGE.wire, vm.state.value.selection.surface)

        vm.runUpload(execute = false)
        advanceUntilIdle()

        val sent = gateway.uploads.single()
        assertEquals(UploadSurface.WEB_BRIDGE.wire, sent.surface)
        assertEquals("upload", sent.action)
        assertNull(sent.privacy)
    }

    @Test
    fun anAdvertisedApiTransportSendsTheNativeRequest() = pipelineTest {
        val gateway = PipelineGateway(platformList = listOf(vimeo(apiAvailable = true), tiktok()))
        val vm = pipeline(gateway)
        vm.selectPrivacy("unlisted")

        vm.runUpload(execute = false)
        advanceUntilIdle()
        val native = gateway.uploads.single()
        assertEquals(Triple(UploadSurface.API.wire, null, "unlisted"), Triple(native.surface, native.action, native.privacy))

        // A platform without an API client falls back to the transport it does offer.
        vm.selectPlatform("tiktok")
        vm.runUpload(execute = false)
        advanceUntilIdle()
        val fallback = gateway.uploads.last()
        assertEquals(Triple(UploadSurface.AGENT_BROWSER.wire, "upload", null), Triple(fallback.surface, fallback.action, fallback.privacy))
    }

    @Test
    fun aRestoredApiTransportFallsBackWhenTheRestoredPlatformDoesNotOfferIt() = pipelineTest {
        val handle = SavedStateHandle(mapOf("platformId" to "tiktok", "surface" to UploadSurface.API.wire))
        val gateway = PipelineGateway(platformList = listOf(vimeo(), tiktok()))
        val vm = pipeline(gateway, handle = handle)

        assertEquals("tiktok", vm.state.value.selection.platformId)
        assertEquals(UploadSurface.AGENT_BROWSER.wire, vm.state.value.selection.surface)
        assertEquals(UploadSurface.AGENT_BROWSER.wire, handle.get<String>("surface"))
    }

    // --- in-flight guards ------------------------------------------------------------------------

    @Test
    fun everyStepStartsOnceWhileItsRequestIsInFlight() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(
            onStart = { sent ->
                answer.await()
                succeeded(sent.route)
            },
            onDraft = {
                answer.await()
                DraftResponse()
            },
        )
        val vm = pipeline(gateway)

        val entries = listOf<() -> Unit>(
            vm::runProbe,
            vm::runPlan,
            vm::runRender,
            vm::runVerify,
            vm::runLoudness,
            vm::runMetadata,
            { vm.runUpload(execute = false) },
            vm::draftMetadata,
        )
        entries.forEach { tap ->
            tap()
            tap()
            advanceUntilIdle()
        }

        assertEquals(
            listOf("probe", "plan", "render", "verify", "loudness", "metadata", "upload", "draft"),
            gateway.routes(),
        )
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals(8, gateway.sent.size)
    }

    @Test
    fun aStepDoesNotStartAgainWhileItsJobIsStillRunning() = pipelineTest {
        val gateway = PipelineGateway(
            onStart = { sent -> running(sent.route) },
            onJob = { id -> running(PipelineGateway.PROBE, id = id) },
        )
        val vm = pipeline(gateway)

        vm.runProbe()
        advanceTimeBy(5_000)
        vm.runProbe()
        advanceTimeBy(5_000)

        assertEquals(listOf("probe"), gateway.routes())
        assertTrue(vm.state.value.probe.isActive)
    }

    @Test
    fun retryingThePlatformsWhileTheyLoadAsksOnce() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(onPlatforms = {
            answer.await()
            listOf(vimeo())
        })
        val vm = PipelineViewModel(FakePipelineEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        vm.retryPlatforms()
        vm.reload()
        advanceUntilIdle()
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, gateway.platformCalls)
        assertEquals(listOf("vimeo"), vm.state.value.platforms.map { it.id })
    }

    @Test
    fun aPlatformListThatFailsInTransitIsRetriedBeforeShowingAnError() = pipelineTest {
        var calls = 0
        val gateway = PipelineGateway(onPlatforms = {
            calls++
            if (calls < 3) throw GatewayException.transport(GatewayException.UNREACHABLE, "link down")
            listOf(vimeo())
        })
        val vm = PipelineViewModel(FakePipelineEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()

        assertEquals(3, gateway.platformCalls)
        assertNull(vm.state.value.platformsError)
        assertEquals(listOf("vimeo"), vm.state.value.platforms.map { it.id })
    }

    // --- platform choice -------------------------------------------------------------------------

    @Test
    fun noPlatformIsChosenForThePersonAndNothingIsSentWithoutOne() = pipelineTest {
        val gateway = PipelineGateway(platformList = listOf(vimeo(), tiktok()))
        val handle = SavedStateHandle()
        val vm = PipelineViewModel(FakePipelineEnvironment(gateway), handle)
        advanceUntilIdle()

        assertNull(vm.state.value.selection.platformId)
        assertNull(vm.state.value.selection.frame)
        assertNull(handle.get<String>("platformId"))

        vm.selectAsset("src-1")
        vm.setTitle("Harbour")
        vm.runPlan()
        vm.runVerify()
        vm.runUpload(execute = false)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), gateway.routes())
        assertEquals("Pick a platform first.", vm.state.value.plan.message)
        assertEquals("Pick a platform first.", vm.state.value.upload.message)

        vm.selectPlatform("vimeo")
        assertEquals("vimeo", vm.state.value.selection.platformId)
        assertEquals("16:9", vm.state.value.selection.frame)
    }

    @Test
    fun probeAndLoudnessReadTheFileWithoutAPlatform() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = PipelineViewModel(FakePipelineEnvironment(gateway), SavedStateHandle())
        advanceUntilIdle()
        vm.selectAsset("src-1")

        vm.runProbe()
        vm.runLoudness()
        advanceUntilIdle()

        assertEquals(listOf(PipelineGateway.PROBE, PipelineGateway.LOUDNESS), gateway.routes())
    }

    @Test
    fun aRestoredPlatformTheGatewayNoLongerListsIsDropped() = pipelineTest {
        val handle = SavedStateHandle(mapOf("platformId" to "gone"))
        val vm = PipelineViewModel(FakePipelineEnvironment(PipelineGateway()), handle)
        advanceUntilIdle()

        assertNull(vm.state.value.selection.platformId)
        assertNull(handle.get<String>("platformId"))
    }

    @Test
    fun anAcknowledgementGivenBeforeAPlatformIsChosenDoesNotCountForIt() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = PipelineViewModel(FakePipelineEnvironment(gateway, assets = listOf(syntheticVideo())), SavedStateHandle())
        advanceUntilIdle()
        vm.selectAsset("gen-1")
        vm.setTitle("Harbour")
        assertTrue(vm.state.value.disclosurePending)

        vm.acknowledgeDisclosure()
        vm.selectPlatform("vimeo")
        assertTrue(vm.state.value.disclosurePending)

        vm.runUpload(execute = false)
        advanceUntilIdle()
        assertEquals(emptyList<UploadRequest>(), gateway.uploads)
    }

    // --- stale answers ---------------------------------------------------------------------------

    @Test
    fun anAnswerForThePreviousAssetIsDropped() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(onStart = { sent ->
            answer.await()
            succeeded(sent.route).copy(result = buildJsonObject { put("asset", buildJsonObject { put("id", "out-old") }) })
        })
        val env = FakePipelineEnvironment(gateway, assets = listOf(sourceVideo("src-1"), sourceVideo("src-2")))
        val vm = pipeline(gateway, env)

        vm.runProbe()
        vm.runRender()
        advanceUntilIdle()
        vm.selectAsset("src-2")
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals(StepState(), vm.state.value.probe)
        assertEquals(StepState(), vm.state.value.render)
        assertNull(vm.state.value.renderedAsset)
        assertEquals("src-2", vm.state.value.publishAsset?.id)
    }

    @Test
    fun aPollAnswerForThePreviousPlatformIsDropped() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(
            platformList = listOf(vimeo(), tiktok()),
            onStart = { sent -> running(sent.route) },
            onJob = { id ->
                answer.await()
                succeeded(PipelineGateway.VERIFY, id = id)
            },
        )
        val vm = pipeline(gateway)

        vm.runVerify()
        advanceUntilIdle()
        assertTrue(vm.state.value.verify.isActive)
        vm.selectPlatform("tiktok")
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals(StepState(), vm.state.value.verify)
    }

    @Test
    fun anAnswerFromThePreviousGatewayIsDropped() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val first = PipelineGateway(onStart = { sent ->
            answer.await()
            succeeded(sent.route)
        })
        val second = PipelineGateway()
        val env = FakePipelineEnvironment(first)
        val vm = pipeline(first, env)

        vm.runVerify()
        advanceUntilIdle()
        env.repair(second)
        advanceUntilIdle()
        answer.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.verify.job)
        assertFalse(vm.state.value.verify.isActive)
        assertEquals(1, second.platformCalls)
        assertEquals(emptyList<String>(), second.routes())
    }

    @Test
    fun aDraftForThePreviousAssetDoesNotOverwriteTheFields() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(onDraft = {
            answer.await()
            DraftResponse(fields = DraftFields(title = "Old asset's title", tags = listOf("old")))
        })
        val env = FakePipelineEnvironment(gateway, assets = listOf(sourceVideo("src-1"), sourceVideo("src-2")))
        val vm = pipeline(gateway, env, title = "")

        // runCurrent, not advanceUntilIdle: idling would also run the draft's timeout.
        vm.draftMetadata()
        runCurrent()
        assertTrue(vm.state.value.draft.running)
        vm.selectAsset("src-2")
        answer.complete(Unit)
        runCurrent()

        assertEquals("", vm.state.value.selection.title)
        assertEquals("", vm.state.value.selection.tags)
        assertFalse(vm.state.value.draft.running)
    }

    // --- step results ----------------------------------------------------------------------------

    @Test
    fun aFailedRenderReportsTheChecksTheGatewayListed() = pipelineTest {
        val checks = buildJsonObject {
            put(
                "checks",
                buildJsonArray {
                    add(buildJsonObject { put("name", "frame"); put("ok", true) })
                    add(buildJsonObject { put("name", "duration"); put("ok", false); put("detail", "200 s over 180 s") })
                },
            )
        }
        val gateway = PipelineGateway(onStart = { sent -> failed(sent.route, detail = checks) })
        val vm = pipeline(gateway)

        vm.runRender()
        advanceUntilIdle()

        val render = vm.state.value.render
        assertTrue(render.failed)
        val outcome = PipelineResults.render(render.job!!)
        assertTrue(outcome.failed)
        assertEquals(listOf("duration" to "200 s over 180 s"), outcome.failedChecks.map { it.name to it.detail })
        assertNull(vm.state.value.renderedAsset)
        assertEquals("src-1", vm.state.value.publishAsset?.id)
    }

    @Test
    fun aStillImageIsRefusedBeforePlanOrRenderReachesTheGateway() = pipelineTest {
        val gateway = PipelineGateway()
        val env = FakePipelineEnvironment(gateway, assets = listOf(Asset(id = "img-1", kind = AssetKind.IMAGE)))
        val vm = pipeline(gateway, env, assetId = "img-1")

        vm.runPlan()
        vm.runRender()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), gateway.routes())
        assertTrue(vm.state.value.plan.message!!.startsWith("A still image is not a video source"))
        assertTrue(vm.state.value.render.failed)
    }

    @Test
    fun invalidClipOrPosterValuesAreRefusedBeforePlanOrRenderReachesTheGateway() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway)

        for (duration in listOf("", "0", "-2", "abc", "NaN", "Infinity")) {
            vm.setClip(enabled = true, start = "0", duration = duration)
            vm.runPlan()
            vm.runRender()
            advanceUntilIdle()
            assertEquals("duration '$duration' must not reach the gateway", emptyList<String>(), gateway.routes())
            assertEquals("A clip needs a start of 0 or more and a duration above 0.", vm.state.value.plan.message)
            assertEquals("A clip needs a start of 0 or more and a duration above 0.", vm.state.value.render.message)
            assertTrue(vm.state.value.plan.failed)
            assertTrue(vm.state.value.render.failed)
        }

        vm.setClip(enabled = true, start = "1.5", duration = "5")
        for (at in listOf("", "-1", "abc", "NaN", "Infinity")) {
            vm.setPoster(enabled = true, at = at)
            vm.runPlan()
            vm.runRender()
            advanceUntilIdle()
            assertEquals("poster time '$at' must not reach the gateway", emptyList<String>(), gateway.routes())
            assertEquals("A poster frame needs a time of 0 or more seconds.", vm.state.value.plan.message)
            assertEquals("A poster frame needs a time of 0 or more seconds.", vm.state.value.render.message)
        }

        // Switched-off fields are not sent, so their text cannot block a valid whole-asset render.
        vm.setClip(enabled = false, start = "0", duration = "")
        vm.setPoster(enabled = false, at = "")
        vm.runPlan()
        vm.runRender()
        advanceUntilIdle()
        assertEquals(listOf("plan", "render"), gateway.routes())
        val wholeAsset = gateway.sent.first { it.route == "plan" }.body as PlanRequest
        assertNull(wholeAsset.clip)
        assertNull(wholeAsset.posterAt)

        // Switched on with valid values, both reach the gateway unchanged.
        vm.setClip(enabled = true, start = "1.5", duration = "5")
        vm.setPoster(enabled = true, at = "0")
        vm.runPlan()
        vm.runRender()
        advanceUntilIdle()
        assertEquals(listOf("plan", "render", "plan", "render"), gateway.routes())
        val clipped = gateway.sent.last { it.route == "plan" }.body as PlanRequest
        assertEquals(ClipRange(start = 1.5, duration = 5.0), clipped.clip)
        assertEquals(0.0, clipped.posterAt ?: -1.0, 0.0)
    }

    @Test
    fun metadataIsSentOnlyWithATitleAndWellFormedChapters() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway, title = "  ")

        vm.runMetadata()
        vm.setTitle("Harbour")
        for (chapters in listOf(
            "00:00 Intro\nlater Outro",
            "05:00 Late start",
            "01:00 First\n00:30 Second",
            "00:00 First\n00:00 Second",
            "00:99 Bad seconds",
            "00:00 Intro\n01:60 Bad minutes",
        )) {
            vm.setChapters(chapters)
            vm.runMetadata()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), gateway.routes())
            assertTrue(vm.state.value.metadata.failed)
        }

        vm.setChapters("00:00 Intro\n01:30 Outro")
        vm.setTags("sea, dusk,")
        vm.runMetadata()
        advanceUntilIdle()

        val sent = gateway.sent.single().body as MetadataRequest
        assertEquals("Harbour", sent.title)
        assertEquals(listOf("sea", "dusk"), sent.tags)
        assertEquals(2, sent.chapters?.size)
        assertEquals(listOf("src-1"), sent.generatedAssetIds)
    }

    // --- saved state -----------------------------------------------------------------------------

    @Test
    fun selectionsSurviveARestoreFromTheSavedState() = pipelineTest {
        val handle = SavedStateHandle()
        val gateway = PipelineGateway(platformList = listOf(vimeo(), tiktok()))
        val first = pipeline(gateway, handle = handle)
        first.selectPlatform("tiktok")
        first.selectAsset("src-1")
        first.setTitle("Harbour")
        first.setTags("sea, dusk")
        first.setClip(enabled = true, start = "2", duration = "15")
        first.selectFit("cover")
        val before = first.state.value.selection

        val restored = PipelineViewModel(FakePipelineEnvironment(PipelineGateway(platformList = listOf(vimeo(), tiktok()))), handle)
        advanceUntilIdle()

        assertEquals(before, restored.state.value.selection)
        assertEquals("tiktok", restored.state.value.platform?.id)
        assertEquals(PipelineStep.SETUP, restored.state.value.step)
    }

    /** A first process that probed, rendered to out-1 and verified out-1; returns its jobs. */
    private fun TestScope.runFirstProcess(handle: SavedStateHandle): List<Job> {
        val gateway = PipelineGateway(onStart = { sent ->
            if (sent.route == PipelineGateway.RENDER) {
                succeeded(sent.route).copy(result = assetResult("out-1"))
            } else {
                succeeded(sent.route)
            }
        })
        val first = pipeline(gateway, handle = handle)
        first.runProbe()
        first.runRender()
        advanceUntilIdle()
        verify(first, gateway)
        val state = first.state.value
        return listOfNotNull(state.probe.job, state.render.job, state.verify.job)
    }

    /** The gateway after the restart: it still holds [kept] and has forgotten every other job. */
    private fun restartedGateway(kept: List<Job>) = PipelineGateway(onJob = { id ->
        kept.firstOrNull { it.id == id }
            ?: throw GatewayException(code = ErrorCodes.NOT_FOUND, message = "no such job", httpStatus = 404)
    })

    @Test
    fun stepResultsAreFetchedAgainAfterTheProcessIsRecreated() = pipelineTest {
        val handle = SavedStateHandle()
        val jobs = runFirstProcess(handle)
        val restarted = restartedGateway(kept = jobs.filter { it.id != "probe-job" })

        val restored = PipelineViewModel(FakePipelineEnvironment(restarted), handle)
        advanceUntilIdle()

        val state = restored.state.value
        assertEquals(3, restarted.jobCalls)
        assertEquals("render-job", state.render.job?.id)
        assertEquals("out-1", state.renderedAsset?.id)
        assertEquals("out-1", state.verify.assetId)
        // The gateway forgot the probe: the step is empty, not an error.
        assertEquals(StepState(), state.probe)

        // The restored verify of out-1 still covers a real upload of out-1.
        restored.runUpload(execute = true)
        advanceUntilIdle()
        assertEquals(listOf("out-1" to true), restarted.uploads.map { it.assetId to it.execute })
    }

    @Test
    fun stepResultsAreFetchedOnceThePairingIsReadAfterTheRestart() = pipelineTest {
        val handle = SavedStateHandle()
        val jobs = runFirstProcess(handle)
        val restarted = restartedGateway(kept = jobs)
        val env = FakePipelineEnvironment(api = null)

        val restored = PipelineViewModel(env, handle)
        advanceUntilIdle()
        env.repair(restarted)
        advanceUntilIdle()

        assertEquals("out-1", restored.state.value.renderedAsset?.id)
        assertEquals(jobs.last().id, restored.state.value.verify.job?.id)
    }

    // --- pairing ---------------------------------------------------------------------------------

    @Test
    fun unpairingLeavesNoPlatformOrResultOfThePreviousGateway() = pipelineTest {
        val gateway = PipelineGateway()
        val env = FakePipelineEnvironment(gateway)
        val vm = pipeline(gateway, env)
        verify(vm, gateway)

        env.repair(null)
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(emptyList<Platform>(), state.platforms)
        assertNull(state.platform)
        assertEquals("Pair this device with a gateway first.", state.platformsError)
        assertEquals(StepState(), state.verify)

        vm.runProbe()
        advanceUntilIdle()
        assertEquals("Pair this device with a gateway first.", vm.state.value.probe.message)
        assertEquals(listOf("verify"), gateway.routes())
    }

    @Test
    fun aPlatformListStillOnItsWayWhenTheDeviceIsUnpairedIsDropped() = pipelineTest {
        val answer = CompletableDeferred<Unit>()
        val gateway = PipelineGateway(onPlatforms = {
            answer.await()
            listOf(vimeo())
        })
        val env = FakePipelineEnvironment(gateway)
        val vm = PipelineViewModel(env, SavedStateHandle())
        advanceUntilIdle()

        env.repair(null)
        advanceUntilIdle()
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptyList<Platform>(), vm.state.value.platforms)
        assertFalse(vm.state.value.loadingPlatforms)
    }

    // --- metadata document -----------------------------------------------------------------------

    @Test
    fun anUploadCarriesOnlyTheMetadataDocumentWrittenForTheFileItSends() = pipelineTest {
        var renders = 0
        val gateway = PipelineGateway(onStart = { sent ->
            when (sent.route) {
                PipelineGateway.RENDER -> {
                    renders++
                    succeeded(sent.route, id = "render-$renders").copy(result = assetResult("out-$renders"))
                }
                PipelineGateway.METADATA -> {
                    val document = "meta-for-" + (sent.body as MetadataRequest).assetId
                    succeeded(sent.route, id = document).copy(result = assetResult(document))
                }
                else -> succeeded(sent.route)
            }
        })
        val vm = pipeline(gateway)
        fun dryRun() {
            vm.runUpload(execute = false)
            advanceUntilIdle()
        }

        vm.runMetadata()
        advanceUntilIdle()
        dryRun()
        vm.runRender()
        advanceUntilIdle()
        dryRun()
        vm.runMetadata()
        advanceUntilIdle()
        dryRun()
        vm.runRender()
        advanceUntilIdle()
        dryRun()

        assertEquals(listOf("src-1", "out-1", "out-1", "out-2"), gateway.uploads.map { it.assetId })
        assertEquals(listOf("meta-for-src-1", null, "meta-for-out-1", null), gateway.uploads.map { it.metadataAssetId })
        assertNull(vm.state.value.attachedMetadataAssetId)
    }

    // --- real upload gate ------------------------------------------------------------------------

    @Test
    fun theRealUploadGateFollowsTheVerifyOfTheFileBeingSent() = pipelineTest {
        val gateway = PipelineGateway(onStart = { sent ->
            if (sent.route == PipelineGateway.RENDER) {
                succeeded(sent.route).copy(result = assetResult("out-1"))
            } else {
                succeeded(sent.route)
            }
        })
        val vm = pipeline(gateway)
        assertFalse(vm.state.value.verifiedForUpload)

        verify(vm, gateway)
        assertTrue(vm.state.value.verifiedForUpload)

        vm.runRender()
        advanceUntilIdle()
        assertFalse(vm.state.value.verifiedForUpload)
    }

    // --- share -----------------------------------------------------------------------------------

    @Test
    fun theShareSheetDoesNotOpenForAnUnacknowledgedSyntheticAsset() = pipelineTest {
        val gateway = PipelineGateway()
        val vm = pipeline(gateway, FakePipelineEnvironment(gateway, assets = listOf(syntheticVideo())), assetId = "gen-1")
        val device = RecordingShareGateway()

        vm.share { device }
        assertEquals(0, device.prepared)
        assertTrue(vm.state.value.shareMessage!!.contains("nothing was shared"))

        vm.acknowledgeDisclosure()
        vm.share { device }
        assertEquals(1, device.prepared)
    }

    private fun assetResult(id: String) = buildJsonObject { put("asset", buildJsonObject { put("id", id) }) }
}

/** A device with no share target: it counts the files it was asked to prepare and never starts anything. */
private class RecordingShareGateway : ShareGateway {
    var prepared = 0
        private set

    override fun handlers(intent: Intent): List<String> = emptyList()

    override suspend fun contentUri(asset: Asset): Uri? {
        prepared++
        return null
    }

    override fun mimeType(uri: Uri, asset: Asset): String = "video/mp4"

    override fun start(intent: Intent) = Unit
}
