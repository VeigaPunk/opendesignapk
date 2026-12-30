package com.opdapk.feature.pipeline

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.opdapk.core.data.AppGraph
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ClipRange
import com.opdapk.core.model.DraftContext
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.DraftTask
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.LoudnessRequest
import com.opdapk.core.model.MetadataRequest
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.Platform
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.UploadSurface
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Everything the pipeline screen shows. One [StepState] per step, plus what the user picked.
 *
 * The screen never invents server state: each step's job comes from the gateway, is polled while it
 * is running, and is then replaced by the live cache the event stream keeps. A step that never
 * reached the gateway keeps the message it failed with, so an error is never silently replaced by
 * an empty card.
 */
data class PipelineUiState(
    val loadingPlatforms: Boolean = true,
    val platforms: List<Platform> = emptyList(),
    val platformsError: String? = null,
    val assets: List<Asset> = emptyList(),
    val selection: PipelineSelection = PipelineSelection(),
    val step: PipelineStep = PipelineStep.SETUP,
    val probe: StepState = StepState(),
    val plan: StepState = StepState(),
    val render: StepState = StepState(),
    val verify: StepState = StepState(),
    val loudness: StepState = StepState(),
    val metadata: StepState = StepState(),
    val upload: StepState = StepState(),
    val draft: DraftState = DraftState(),
    /** The metadata document the gateway wrote last. */
    val metadataAssetId: String? = null,
    /** The file that document describes; an upload of any other file must not carry it. */
    val metadataForAssetId: String? = null,
    /** The rendered asset an upload and a share work on. */
    val renderedAsset: Asset? = null,
    /** A disclosure acknowledgement the user gave for this platform and asset. */
    val acknowledged: Boolean = false,
    /** Set when the gateway refused an upload for a missing acknowledgement. */
    val disclosureRequired: GatewayException? = null,
    val shareMessage: String? = null,
    val banner: String? = null,
) {
    val platform: Platform? get() = platforms.firstOrNull { it.id == selection.platformId }
    val asset: Asset? get() = assets.firstOrNull { it.id == selection.assetId }
    val publishAsset: Asset? get() = renderedAsset ?: asset

    /** The id of the file an upload, a verify or a share works on: the rendered output, else the source. */
    val publishAssetId: String? get() = effectiveAssetId(selection, renderedAsset)
    val limits: MetadataLimits get() = MetadataLimits.of(platform)

    /** The metadata document an upload carries: only one written for the file it sends. */
    val attachedMetadataAssetId: String?
        get() = metadataAssetId?.takeIf { metadataForAssetId != null && metadataForAssetId == publishAssetId }

    /**
     * True when Verify passed on the file an upload would send, for the selected platform (a platform
     * change clears it). The one rule both the "Upload for real" button and [PipelineViewModel.runUpload] read.
     */
    val verifiedForUpload: Boolean
        get() = verify.assetId != null && verify.assetId == publishAssetId &&
            verify.succeeded && verify.job?.resultOk() == true

    /** True when the asset an upload or share would use needs the disclosure acknowledgement. */
    val needsAcknowledgement: Boolean
        get() = (publishAsset?.requiresDisclosure == true || renderedAsset?.requiresDisclosure == true) &&
            platform?.hasDisclosureStep != false

    /**
     * True while an upload or a share must ask for the acknowledgement instead of sending: the
     * buttons route to the acknowledgement sheet, so nothing reaches the gateway unacknowledged.
     */
    val disclosurePending: Boolean get() = needsAcknowledgement && !acknowledged
}

/** The drafting call: what it is doing, what it produced, what it could not do. */
data class DraftState(
    val running: Boolean = false,
    val response: DraftResponse? = null,
    val error: String? = null,
)

/**
 * Owns the publishing flow: platform and asset choices, one job per step, and the disclosure gate.
 *
 * Selections live in the [SavedStateHandle] so a rotation, a font-scale change or a process death
 * keeps the user's work. Jobs are polled because the pipeline steps are asynchronous gateway work;
 * the live event cache is merged in when it already knows a newer state.
 */
class PipelineViewModel(
    private val env: PipelineEnvironment,
    private val handle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(PipelineUiState(selection = handle.selection()))
    val state: StateFlow<PipelineUiState> = _state.asStateFlow()

    private val pollers = mutableMapOf<String, CoroutineJob>()

    /**
     * The jobs a previous process ran, waiting for a gateway to re-read them from. Emptied once they
     * are asked for, or when a new choice makes them irrelevant.
     */
    private var restoring: Map<PipelineStep, StepState> = handle.savedSteps()

    private val api: GatewayApi? get() = env.api

    /**
     * Bumped whenever the asset, the platform or the gateway changes. A request carries the value it
     * was sent under, and an answer that comes back under another one belongs to the old choice.
     */
    private var generation = 0

    /** The gateway the step results on screen came from. */
    private var gatewayFor: GatewayApi? = env.api

    private var platformsLoad: CoroutineJob? = null
    private var platformsFor: GatewayApi? = null

    init {
        loadPlatforms()
        api?.let(::restoreJobs)
        // The pairing can become readable after this screen was composed (a fresh install, a
        // re-pair); the picker must not stay empty because it asked once, too early.
        viewModelScope.launch {
            env.connection.collect { snapshot ->
                val gateway = api
                if (gateway !== gatewayFor && gateway != null && restoring.isNotEmpty()) {
                    // The first gateway after a restart is the one the saved jobs ran on.
                    gatewayFor = gateway
                    loadPlatforms()
                    restoreJobs(gateway)
                } else if (gateway !== gatewayFor) {
                    // Jobs and platforms belong to the gateway that listed them; another one starts over.
                    gatewayFor = gateway
                    resetDerived()
                    loadPlatforms()
                } else if (snapshot.pairing != null && _state.value.platforms.isEmpty() && !_state.value.loadingPlatforms) {
                    loadPlatforms()
                }
            }
        }
        viewModelScope.launch {
            env.jobs.collect { snapshot ->
                _state.update { current ->
                    current.copy(
                        assets = snapshot.assets,
                        renderedAsset = current.renderedAsset?.let { rendered ->
                            snapshot.assets.firstOrNull { it.id == rendered.id } ?: rendered
                        },
                    )
                }
                // The live cache is the freshest word on a job that is already known here.
                snapshot.jobs.forEach { job -> mergeCachedJob(job) }
            }
        }
    }

    fun reload() {
        loadPlatforms()
        viewModelScope.launch { env.refreshJobs() }
    }

    private fun loadPlatforms() {
        val gateway = api
        if (gateway == null) {
            // Nothing the previous gateway listed may stay on screen, or land later.
            platformsLoad?.cancel()
            platformsFor = null
            _state.update { it.copy(loadingPlatforms = false, platforms = emptyList(), platformsError = NOT_PAIRED) }
            return
        }
        // A second tap while this gateway's list is on its way would only ask again.
        if (platformsLoad?.isActive == true && platformsFor === gateway) return
        platformsLoad?.cancel()
        platformsFor = gateway
        platformsLoad = viewModelScope.launch {
            _state.update { it.copy(loadingPlatforms = true, platformsError = null) }
            var attempt = 0
            while (true) {
                try {
                    val platforms = gateway.platforms()
                    _state.update { current ->
                        // Where a file goes is the person's choice: none is made for them, and a
                        // restored one this gateway no longer lists is dropped.
                        val platform = platforms.firstOrNull { it.id == current.selection.platformId }
                        current.copy(
                            loadingPlatforms = false,
                            platforms = platforms,
                            platformsError = null,
                            selection = current.selection.copy(
                                platformId = platform?.id,
                                frame = current.selection.frame ?: platform?.profile?.string("default_frame"),
                                // A restored or default transport the platform does not offer would
                                // send the upload down a path the gateway refuses.
                                surface = platform?.surfaceFor(current.selection.surface) ?: current.selection.surface,
                            ),
                        )
                    }
                    handle.saveSelection(_state.value.selection)
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A link that is still coming up answers the first call with a transport failure;
                    // a retry after a short pause keeps the picker from showing a dead end.
                    if (e is GatewayException && e.isTransport && attempt < 2) {
                        delay(PLATFORM_RETRY_MS)
                        attempt++
                        continue
                    }
                    _state.update {
                        it.copy(loadingPlatforms = false, platformsError = e.message ?: "The platforms did not load.")
                    }
                    return@launch
                }
            }
        }
    }

    /** Retries the platform list after the user asked for it. */
    fun retryPlatforms() = loadPlatforms()

    // --- selections ------------------------------------------------------------------------------

    fun selectAsset(assetId: String?) {
        if (assetId == _state.value.selection.assetId) return
        updateSelection { it.copy(assetId = assetId) }
        // Every derived result belongs to the previous asset; none of it may be read as this one's.
        resetDerived()
    }

    fun selectPlatform(platformId: String) {
        val platform = _state.value.platforms.firstOrNull { it.id == platformId }
        updateSelection { current ->
            current.copy(
                platformId = platformId,
                frame = platform?.profile?.string("default_frame"),
                surface = platform?.surfaceFor(current.surface) ?: current.surface,
            )
        }
        // A platform change invalidates every derived result.
        resetDerived()
    }

    /** Drops every result derived from the previous asset, platform or gateway, and any answer still on its way. */
    private fun resetDerived() {
        generation++
        restoring = emptyMap()
        pollers.values.forEach { it.cancel() }
        pollers.clear()
        _state.update {
            it.copy(
                probe = StepState(),
                plan = StepState(),
                render = StepState(),
                verify = StepState(),
                loudness = StepState(),
                metadata = StepState(),
                upload = StepState(),
                metadataAssetId = null,
                metadataForAssetId = null,
                renderedAsset = null,
                acknowledged = false,
                disclosureRequired = null,
                draft = DraftState(),
                shareMessage = null,
                banner = null,
            )
        }
        JOB_STEPS.forEach { handle.saveStep(it, StepState()) }
    }

    fun selectFrame(frame: String) = updateSelection { it.copy(frame = frame) }

    fun selectFit(fit: String) = updateSelection { it.copy(fit = fit) }

    fun setClip(enabled: Boolean, start: String, duration: String) =
        updateSelection { it.copy(clipEnabled = enabled, clipStart = start, clipDuration = duration) }

    fun setPoster(enabled: Boolean, at: String) =
        updateSelection { it.copy(posterEnabled = enabled, posterAt = at) }

    fun setTitle(value: String) = updateSelection { it.copy(title = value) }

    fun setDescription(value: String) = updateSelection { it.copy(description = value) }

    fun setTags(value: String) = updateSelection { it.copy(tags = value) }

    fun setChapters(value: String) = updateSelection { it.copy(chapters = value) }

    fun setDraftNotes(value: String) = updateSelection { it.copy(draftNotes = value) }

    fun selectSurface(surface: String) = updateSelection { it.copy(surface = surface) }

    fun selectPrivacy(privacy: String) = updateSelection { it.copy(privacy = privacy) }

    fun goTo(step: PipelineStep) = _state.update { it.copy(step = step, banner = null) }

    fun dismissBanner() = _state.update { it.copy(banner = null, shareMessage = null) }

    private fun updateSelection(block: (PipelineSelection) -> PipelineSelection) {
        val selection = block(_state.value.selection)
        _state.update { it.copy(selection = selection) }
        handle.saveSelection(selection)
    }

    // --- steps -----------------------------------------------------------------------------------

    fun runProbe() = submit(PipelineStep.PROBE) { gateway, assetId ->
        gateway.mediaProbe(ProbeRequest(assetId))
    }

    /** Plan and render turn a video into a platform deliverable, so they refuse anything else up front. */
    private fun refuseNonVideo(step: PipelineStep): Boolean {
        val asset = _state.value.asset
        if (asset == null || asset.kind == AssetKind.VIDEO) return false
        val message = when (asset.kind) {
            AssetKind.IMAGE -> "A still image is not a video source; generate or upload a video clip first."
            AssetKind.AUDIO -> "An audio file is not a video source; generate or upload a video clip first."
            AssetKind.DOCUMENT -> "A document is not a video source; generate or upload a video clip first."
            else -> "This asset is not a video source; generate or upload a video clip first."
        }
        setStep(step, StepState(message = message))
        return true
    }

    fun runPlan() {
        if (isBusy(PipelineStep.PLAN) || refuseNonVideo(PipelineStep.PLAN)) return
        val selection = _state.value.selection
        if (selection.clipEnabled && selection.clip() == null) {
            setStep(PipelineStep.PLAN, StepState(message = "A clip needs a start of 0 or more and a duration above 0."))
            return
        }
        if (selection.posterEnabled && selection.posterAtSeconds() == null) {
            setStep(PipelineStep.PLAN, StepState(message = "A poster frame needs a time of 0 or more seconds."))
            return
        }
        submit(PipelineStep.PLAN) { gateway, assetId -> gateway.mediaPlan(planRequest(assetId)) }
    }

    fun runRender() {
        if (isBusy(PipelineStep.RENDER) || refuseNonVideo(PipelineStep.RENDER)) return
        val selection = _state.value.selection
        if (selection.clipEnabled && selection.clip() == null) {
            setStep(PipelineStep.RENDER, StepState(message = "A clip needs a start of 0 or more and a duration above 0."))
            return
        }
        if (selection.posterEnabled && selection.posterAtSeconds() == null) {
            setStep(PipelineStep.RENDER, StepState(message = "A poster frame needs a time of 0 or more seconds."))
            return
        }
        submit(PipelineStep.RENDER) { gateway, assetId -> gateway.mediaRender(planRequest(assetId)) }
    }

    /** Verifies what a publish would use: the rendered output once there is one, else the source. */
    fun runVerify() = submit(PipelineStep.VERIFY, assetIdOverride = publishAssetId()) { gateway, assetId ->
        gateway.mediaVerify(VerifyRequest(assetId, requirePlatform()))
    }

    fun runLoudness() = submit(PipelineStep.LOUDNESS, assetIdOverride = publishAssetId()) { gateway, assetId ->
        gateway.mediaLoudness(LoudnessRequest(assetId))
    }

    fun runMetadata() {
        if (isBusy(PipelineStep.METADATA)) return
        val selection = _state.value.selection
        val title = selection.title.trim()
        if (title.isEmpty()) {
            setStep(PipelineStep.METADATA, StepState(message = "A title is required before metadata can be written."))
            return
        }
        val chapters = parseChapters(selection.chapterLines())
        if (chapters == null) {
            setStep(
                PipelineStep.METADATA,
                StepState(message = "Each chapter line must read 00:00 Title, starting at 00:00 and rising."),
            )
            return
        }
        submit(PipelineStep.METADATA, assetIdOverride = publishAssetId()) { gateway, assetId ->
            gateway.mediaMetadata(
                MetadataRequest(
                    assetId = assetId,
                    platform = requirePlatform(),
                    title = title,
                    description = selection.description.takeIf { it.isNotBlank() },
                    tags = selection.tagList().takeIf { it.isNotEmpty() },
                    chapters = chapters.takeIf { it.isNotEmpty() },
                    generatedAssetIds = lineageIds().takeIf { it.isNotEmpty() },
                ),
            )
        }
    }

    /**
     * A dry run unless [execute], which the screen passes only after the person confirmed a real
     * upload. Nothing is sent for a synthetic asset before the disclosure step is acknowledged, and
     * a real upload also needs a passing Verify of the very file it sends.
     */
    fun runUpload(execute: Boolean) {
        if (isBusy(PipelineStep.PUBLISH)) return
        val selection = _state.value.selection
        val assetId = publishAssetId()
        if (assetId == null) {
            setStep(PipelineStep.PUBLISH, StepState(message = "Pick an asset first."))
            return
        }
        if (_state.value.disclosurePending) {
            setStep(
                PipelineStep.PUBLISH,
                StepState(message = "This asset is AI-generated. Acknowledge the platform's disclosure step first; nothing was sent."),
            )
            return
        }
        if (execute && !_state.value.verifiedForUpload) {
            setStep(
                PipelineStep.PUBLISH,
                StepState(
                    message = "A real upload needs a passing Verify of this file for this platform. " +
                        "Run Verify, then upload; nothing was sent.",
                ),
            )
            return
        }
        val surface = selection.surface
        val action = if (surface == UploadSurface.API.wire) null else "upload"
        val typedTitle = selection.title.trim().takeIf { it.isNotEmpty() }
        // The API surface refuses a dry run without a title, so say what is missing rather than
        // sending a request the gateway is known to reject.
        if (!execute && surface == UploadSurface.API.wire && typedTitle == null) {
            setStep(
                PipelineStep.PUBLISH,
                StepState(
                    message = "A title is required before a dry run can be checked. " +
                        "Type one in the Metadata step, or attach the metadata document from that step.",
                ),
            )
            return
        }
        // A dry run checks what would be sent, so an over-limit title reaches the gateway unchanged.
        // A document written for an earlier render describes another file; the upload goes without it.
        val metadataAssetId = _state.value.attachedMetadataAssetId
        submit(PipelineStep.PUBLISH, assetIdOverride = assetId) { gateway, id ->
            gateway.mediaUpload(
                UploadRequest(
                    surface = surface,
                    action = action,
                    platform = requirePlatform(),
                    assetId = id,
                    metadataAssetId = metadataAssetId,
                    execute = execute,
                    ackDisclosure = _state.value.acknowledged,
                    privacy = selection.privacy.takeIf { surface == UploadSurface.API.wire },
                    title = typedTitle,
                    description = selection.description.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    /** The user acknowledged the platform's disclosure step for this asset. */
    fun acknowledgeDisclosure() {
        _state.update {
            it.copy(
                acknowledged = true,
                disclosureRequired = null,
                banner = null,
                // The refusal is superseded by "Disclosure step acknowledged"; leaving the
                // gateway's old error under the buttons makes the screen contradict itself.
                upload = StepState(),
            )
        }
        handle.saveStep(PipelineStep.PUBLISH, StepState())
    }

    fun dismissDisclosure() = _state.update { it.copy(disclosureRequired = null) }

    /** Draft title, description and tags with the text model; the user edits what comes back. */
    fun draftMetadata() {
        if (_state.value.draft.running) return
        val gateway = api
        if (gateway == null) {
            _state.update {
                it.copy(draft = DraftState(error = "This device is not paired with a gateway, so nothing could be drafted."))
            }
            return
        }
        val selection = _state.value.selection
        val platformId = selection.platformId
        val assetId = effectiveAssetId(selection, _state.value.renderedAsset)
        val issued = generation
        _state.update { it.copy(draft = DraftState(running = true)) }
        viewModelScope.launch {
            try {
                val request = DraftRequest(
                    task = DraftTask.METADATA,
                    platform = platformId,
                    context = DraftContext(
                        title = selection.title.takeIf { it.isNotBlank() },
                        notes = selection.draftNotes.takeIf { it.isNotBlank() },
                        assetId = assetId,
                    ),
                )
                // A hung call must not leave the button saying "Drafting…" forever.
                val response = withTimeoutOrNull(DRAFT_TIMEOUT_MS) { gateway.draft(request) }
                    ?: throw IllegalStateException("The draft did not come back in time. Try again.")
                // Fields drafted for the previous asset or platform must not land on this one.
                if (isStale(issued, gateway)) return@launch
                val fields = response.fields
                val bareFields = fields == null || (
                    fields.title.isNullOrBlank() &&
                        fields.description.isNullOrBlank() &&
                        fields.tags.isEmpty()
                    )
                updateSelection { current ->
                    current.copy(
                        title = fields?.title?.takeIf { it.isNotBlank() } ?: current.title,
                        description = fields?.description?.takeIf { it.isNotBlank() } ?: current.description,
                        tags = fields?.tags?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: current.tags,
                    )
                }
                _state.update {
                    it.copy(
                        draft = if (bareFields) {
                            DraftState(
                                response = response,
                                error = "The draft came back without a title, description or tags. " +
                                    "Edit the fields yourself or try again.",
                            )
                        } else {
                            DraftState(response = response)
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isStale(issued, gateway)) return@launch
                _state.update { it.copy(draft = DraftState(error = e.message ?: "The draft did not come back.")) }
            }
        }
    }

    fun setShareMessage(message: String?) = _state.update { it.copy(shareMessage = message) }

    /**
     * Hands the file a publish would use to an app on this device. A synthetic asset is refused here
     * until the disclosure step is acknowledged, whichever control asked, so no chooser opens for it.
     */
    suspend fun share(device: (GatewayApi) -> ShareGateway) {
        val current = _state.value
        val platform = current.platform
        val asset = current.publishAsset
        val gateway = api
        if (platform == null || asset == null || gateway == null) {
            setShareMessage("Pick an asset and a platform first.")
            return
        }
        if (current.disclosurePending) {
            setShareMessage("This asset is AI-generated. Acknowledge the platform's disclosure step first; nothing was shared.")
            return
        }
        val outcome = PipelineShare.share(platform = platform, asset = asset, gateway = device(gateway))
        setShareMessage(
            when (outcome) {
                is ShareOutcome.Ready -> outcome.plan.explanation
                is ShareOutcome.Blocked -> "${outcome.blocked.title}. ${outcome.blocked.message}"
                is ShareOutcome.Failed -> "${outcome.blocked.title}. ${outcome.blocked.message}"
            },
        )
    }

    // --- job plumbing ----------------------------------------------------------------------------

    /** The sentence a person reads when a step is refused because the asset is not a video. */
    private fun notAVideoMessage(e: GatewayException): String? =
        if (e.code == "invalid_request" && e.detail?.string("assetKind") != null) {
            e.message.ifBlank { "This asset is not a video source; generate or upload a video clip first." }
        } else {
            null
        }

    private fun submit(
        step: PipelineStep,
        assetIdOverride: String? = null,
        start: suspend (GatewayApi, String) -> Job,
    ) {
        if (isBusy(step)) return
        val gateway = api
        if (gateway == null) {
            setStep(step, StepState(message = NOT_PAIRED))
            return
        }
        val assetId = assetIdOverride ?: _state.value.selection.assetId
        if (assetId == null) {
            setStep(step, StepState(message = "Pick an asset first."))
            return
        }
        if (step.needsPlatform && _state.value.selection.platformId == null) {
            setStep(step, StepState(message = "Pick a platform first."))
            return
        }
        setStep(step, StepState(submitting = true, assetId = assetId))
        val issued = generation
        viewModelScope.launch {
            try {
                val job = start(gateway, assetId)
                // An answer for the previous asset, platform or gateway must not land on this one.
                if (isStale(issued, gateway)) return@launch
                // A step the gateway already finished must settle at once; the stream may have
                // delivered the terminal job before this call returned.
                applyJob(step, job)
                if (!job.status.isTerminal) poll(step, job.id, gateway, issued)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                if (isStale(issued, gateway)) return@launch
                val refusal = notAVideoMessage(e)
                if (refusal != null) {
                    setStep(step, StepState(message = refusal))
                    return@launch
                }
                if (e.isDisclosureUnacknowledged) {
                    _state.update { it.copy(disclosureRequired = e) }
                    setStep(PipelineStep.PUBLISH, StepState(message = e.message))
                } else {
                    setStep(step, StepState(message = e.message))
                }
            } catch (e: Exception) {
                if (isStale(issued, gateway)) return@launch
                setStep(step, StepState(message = e.message ?: "The gateway request failed."))
            }
        }
    }

    /** True while [step]'s request or job is still running; a second tap must not start another. */
    private fun isBusy(step: PipelineStep): Boolean = _state.value.stepState(step).isActive

    private fun isStale(issued: Int, gateway: GatewayApi): Boolean = issued != generation || api !== gateway

    /**
     * Re-reads the jobs a previous process ran from [gateway]. A job it no longer has clears its step
     * quietly; one it cannot answer for now is polled like any running job.
     */
    private fun restoreJobs(gateway: GatewayApi) {
        val saved = restoring
        restoring = emptyMap()
        val issued = generation
        saved.forEach { (step, restored) ->
            val jobId = restored.jobId ?: return@forEach
            // The id alone lets the live cache fill the step while the read is on its way.
            setStep(step, restored)
            viewModelScope.launch {
                val job = try {
                    gateway.job(jobId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GatewayException) {
                    if (isStale(issued, gateway)) return@launch
                    if (e.code == ErrorCodes.NOT_FOUND) setStep(step, StepState()) else poll(step, jobId, gateway, issued)
                    return@launch
                } catch (e: Exception) {
                    if (!isStale(issued, gateway)) poll(step, jobId, gateway, issued)
                    return@launch
                }
                if (isStale(issued, gateway)) return@launch
                applyJob(step, job)
                if (!job.status.isTerminal) poll(step, job.id, gateway, issued)
            }
        }
    }

    private fun poll(step: PipelineStep, jobId: String, gateway: GatewayApi, issued: Int) {
        pollers.put(jobId, viewModelScope.launch {
            var attempt = 0
            while (attempt < MAX_POLLS) {
                if (isStale(issued, gateway)) return@launch
                val job = try {
                    gateway.job(jobId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The stream may still deliver the job; do not fail the step on one missed poll.
                    delay(POLL_DELAY_MS)
                    attempt++
                    continue
                }
                if (isStale(issued, gateway)) return@launch
                applyJob(step, job)
                if (job.status.isTerminal) return@launch
                delay(POLL_DELAY_MS)
                attempt++
            }
        })
    }

    private fun onSettled(step: PipelineStep, job: Job) {
        when (step) {
            PipelineStep.RENDER -> {
                val asset = job.result?.obj("asset")
                val id = asset?.string("id") ?: job.assetIds.firstOrNull()
                val cached = _state.value.assets.firstOrNull { it.id == id }
                if (id != null) {
                    _state.update { it.copy(renderedAsset = cached ?: Asset(id = id, kind = AssetKind.VIDEO)) }
                    viewModelScope.launch { env.refreshAsset(id) }
                }
            }

            PipelineStep.METADATA -> {
                val id = job.result?.obj("asset")?.string("id") ?: job.assetIds.firstOrNull()
                if (id != null) {
                    _state.update { it.copy(metadataAssetId = id, metadataForAssetId = it.metadata.assetId) }
                    viewModelScope.launch { env.refreshAsset(id) }
                }
            }

            else -> Unit
        }
    }

    private fun mergeCachedJob(job: Job) {
        val current = _state.value
        val match = when (job.id) {
            current.probe.jobId -> PipelineStep.PROBE
            current.plan.jobId -> PipelineStep.PLAN
            current.render.jobId -> PipelineStep.RENDER
            current.verify.jobId -> PipelineStep.VERIFY
            current.loudness.jobId -> PipelineStep.LOUDNESS
            current.metadata.jobId -> PipelineStep.METADATA
            current.upload.jobId -> PipelineStep.PUBLISH
            else -> null
        } ?: return
        applyJob(match, job)
    }

    private fun applyJob(step: PipelineStep, job: Job) {
        val current = _state.value
        val existing = current.stepState(step)
        if (existing.jobId != null && existing.jobId != job.id) return
        // A terminal answer replaces a transient message; an active one never replaces a terminal one.
        if (existing.job?.status?.isTerminal == true && !job.status.isTerminal) return
        setStep(step, StepState(jobId = job.id, job = job, assetId = existing.assetId))
        if (job.status.isTerminal) onSettled(step, job)
    }

    private fun setStep(step: PipelineStep, value: StepState) {
        _state.update { current ->
            when (step) {
                PipelineStep.PROBE -> current.copy(probe = value)
                PipelineStep.PLAN -> current.copy(plan = value)
                PipelineStep.RENDER -> current.copy(render = value)
                PipelineStep.VERIFY -> current.copy(verify = value)
                PipelineStep.LOUDNESS -> current.copy(loudness = value)
                PipelineStep.METADATA -> current.copy(metadata = value)
                PipelineStep.PUBLISH -> current.copy(upload = value)
                PipelineStep.SETUP -> current
            }
        }
        handle.saveStep(step, value)
    }

    private fun PipelineUiState.stepState(step: PipelineStep): StepState = when (step) {
        PipelineStep.PROBE -> probe
        PipelineStep.PLAN -> plan
        PipelineStep.RENDER -> render
        PipelineStep.VERIFY -> verify
        PipelineStep.LOUDNESS -> loudness
        PipelineStep.METADATA -> metadata
        PipelineStep.PUBLISH -> upload
        PipelineStep.SETUP -> StepState()
    }

    private fun planRequest(assetId: String): PlanRequest {
        val selection = _state.value.selection
        val clip = selection.clip()
        return PlanRequest(
            assetId = assetId,
            platform = requirePlatform(),
            frame = selection.frame,
            fit = selection.fit,
            clip = clip?.let { (start, duration) -> ClipRange(start = start, duration = duration) },
            posterAt = selection.posterAtSeconds(),
        )
    }

    private fun requirePlatform(): String =
        _state.value.selection.platformId ?: error("A platform must be selected before a step runs")

    /** The asset a verify, loudness, metadata, upload or share step works on. */
    private fun publishAssetId(): String? = _state.value.publishAssetId

    /** Every asset whose provenance the metadata document must declare. */
    private fun lineageIds(): List<String> {
        val current = _state.value
        return listOfNotNull(current.renderedAsset?.id, current.selection.assetId).distinct()
    }

    private fun parseChapters(lines: List<String>): List<JsonObject>? {
        if (lines.isEmpty()) return emptyList()
        val chapters = mutableListOf<JsonObject>()
        var previousSeconds: Int? = null
        for (line in lines) {
            val parts = line.split(WHITESPACE_RUN, limit = 2)
            if (parts.size < 2 || !CHAPTER_TIME.matches(parts[0]) || parts[1].isBlank()) return null
            val fields = parts[0].split(':')
            if (fields.size !in 2..3 || fields.any { it.isEmpty() || !it.all(Char::isDigit) }) return null
            val values = fields.map { it.toIntOrNull() ?: return null }
            val minutes = values[values.lastIndex - 1]
            val seconds = values.last()
            if (values.size == 3 && minutes !in 0..59 || seconds !in 0..59) return null
            val totalSeconds = (if (values.size == 3) values[0] * 3600 else 0) + minutes * 60 + seconds
            val previous = previousSeconds
            if (previous == null && totalSeconds != 0 || previous != null && totalSeconds <= previous) return null
            previousSeconds = totalSeconds
            chapters += buildJsonObject {
                put("time", JsonPrimitive(parts[0]))
                put("title", JsonPrimitive(parts[1].trim()))
            }
        }
        return chapters
    }

    private fun SavedStateHandle.selection(): PipelineSelection = PipelineSelection(
        assetId = get<String>(KEY_ASSET),
        platformId = get<String>(KEY_PLATFORM),
        frame = get<String>(KEY_FRAME),
        fit = get<String>(KEY_FIT) ?: "contain",
        clipEnabled = get<Boolean>(KEY_CLIP_ON) ?: false,
        clipStart = get<String>(KEY_CLIP_START) ?: "0",
        clipDuration = get<String>(KEY_CLIP_DURATION) ?: "",
        posterEnabled = get<Boolean>(KEY_POSTER_ON) ?: false,
        posterAt = get<String>(KEY_POSTER_AT) ?: "1",
        title = get<String>(KEY_TITLE) ?: "",
        description = get<String>(KEY_DESCRIPTION) ?: "",
        tags = get<String>(KEY_TAGS) ?: "",
        chapters = get<String>(KEY_CHAPTERS) ?: "",
        draftNotes = get<String>(KEY_NOTES) ?: "",
        surface = get<String>(KEY_SURFACE) ?: UploadSurface.API.wire,
        privacy = get<String>(KEY_PRIVACY) ?: "nobody",
    )

    private fun SavedStateHandle.saveSelection(selection: PipelineSelection) {
        set(KEY_ASSET, selection.assetId)
        set(KEY_PLATFORM, selection.platformId)
        set(KEY_FRAME, selection.frame)
        set(KEY_FIT, selection.fit)
        set(KEY_CLIP_ON, selection.clipEnabled)
        set(KEY_CLIP_START, selection.clipStart)
        set(KEY_CLIP_DURATION, selection.clipDuration)
        set(KEY_POSTER_ON, selection.posterEnabled)
        set(KEY_POSTER_AT, selection.posterAt)
        set(KEY_TITLE, selection.title)
        set(KEY_DESCRIPTION, selection.description)
        set(KEY_TAGS, selection.tags)
        set(KEY_CHAPTERS, selection.chapters)
        set(KEY_NOTES, selection.draftNotes)
        set(KEY_SURFACE, selection.surface)
        set(KEY_PRIVACY, selection.privacy)
    }

    /** The steps a restart re-reads: only the job id and the asset it ran on are kept, nothing else. */
    private fun SavedStateHandle.savedSteps(): Map<PipelineStep, StepState> =
        JOB_STEPS.mapNotNull { step ->
            val jobId = get<String>(KEY_JOB + step.name) ?: return@mapNotNull null
            step to StepState(jobId = jobId, assetId = get<String>(KEY_JOB_ASSET + step.name))
        }.toMap()

    private fun SavedStateHandle.saveStep(step: PipelineStep, value: StepState) {
        set(KEY_JOB + step.name, value.jobId)
        set(KEY_JOB_ASSET + step.name, value.jobId?.let { value.assetId })
    }

    companion object {
        private const val NOT_PAIRED = "Pair this device with a gateway first."
        private val JOB_STEPS = PipelineStep.entries - PipelineStep.SETUP
        private const val KEY_JOB = "job."
        private const val KEY_JOB_ASSET = "jobAsset."
        private const val POLL_DELAY_MS = 900L
        private const val DRAFT_TIMEOUT_MS = 90_000L
        private const val PLATFORM_RETRY_MS = 1_500L
        private const val MAX_POLLS = 600
        private val WHITESPACE_RUN = Regex("\\s+")
        private val CHAPTER_TIME = Regex("^(?:\\d{1,2}:)?\\d{1,2}:\\d{2}$")

        private const val KEY_ASSET = "assetId"
        private const val KEY_PLATFORM = "platformId"
        private const val KEY_FRAME = "frame"
        private const val KEY_FIT = "fit"
        private const val KEY_CLIP_ON = "clipEnabled"
        private const val KEY_CLIP_START = "clipStart"
        private const val KEY_CLIP_DURATION = "clipDuration"
        private const val KEY_POSTER_ON = "posterEnabled"
        private const val KEY_POSTER_AT = "posterAt"
        private const val KEY_TITLE = "title"
        private const val KEY_DESCRIPTION = "description"
        private const val KEY_TAGS = "tags"
        private const val KEY_CHAPTERS = "chapters"
        private const val KEY_NOTES = "draftNotes"
        private const val KEY_SURFACE = "surface"
        private const val KEY_PRIVACY = "privacy"

        fun factory(graph: AppGraph): ViewModelProvider.Factory = viewModelFactory {
            initializer { PipelineViewModel(GraphPipelineEnvironment(graph), createSavedStateHandle()) }
        }
    }
}

/** Reads the job's `error.detail` shape the app shows, without pulling JSON into the screen. */
internal fun Job.detailChecks(): List<JsonObject> = error?.detail?.objects("checks").orEmpty()

internal fun Job.detailUpload(): JsonObject? = error?.detail?.obj("upload")

internal fun Job.resultOk(): Boolean? = result?.bool("ok")

internal fun JsonObject.trimmedFields(): List<JsonObject> = array("trimmed")?.mapNotNull { it as? JsonObject }.orEmpty()
