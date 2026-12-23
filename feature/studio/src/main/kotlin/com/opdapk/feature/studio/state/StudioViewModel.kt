package com.opdapk.feature.studio.state

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.CostConfirmation
import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.DraftContext
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftTask
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Platform
import com.opdapk.core.model.Status
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.Job as CoroutineJob

/** What the Studio screen is showing right now. */
data class StudioUiState(
    val tab: StudioTab = StudioTab.GENERATE,
    val loading: Boolean = true,
    /** The phone generates with its own Open Design key, so what a gateway adds is not offered. */
    val standalone: Boolean = false,
    val catalogueError: StudioMessage? = null,
    val models: List<AmrModel> = emptyList(),
    val platforms: List<Platform> = emptyList(),
    val templates: List<ComposeTemplate> = emptyList(),
    val status: Status? = null,
    val form: GenerateForm = GenerateForm(),
    val cover: CoverForm = CoverForm(),
    val referencePickerOpen: Boolean = false,
    val backgroundPickerOpen: Boolean = false,
    val drafting: Boolean = false,
    val draftNote: String? = null,
    val submitting: Boolean = false,
    val confirm: CostConfirmation? = null,
    val submitError: StudioMessage? = null,
    val coverSubmitting: Boolean = false,
    val coverError: StudioMessage? = null,
    val selectedJobId: String? = null,
    val historyKind: String? = null,
    val historyStatus: JobStatus? = null,
    val pushing: Boolean = false,
    val pushNote: String? = null,
    val designProjects: List<Pair<String, String>> = emptyList(),
    val designProjectsError: String? = null,
    val jobs: List<Job> = emptyList(),
    val assets: List<Asset> = emptyList(),
    /** True once the person tried to send the form as it is, so empty fields may be called out. */
    val attempted: Boolean = false,
    val coverAttempted: Boolean = false,
) {
    val budget: BudgetStatus? get() = status?.budget

    val model: AmrModel? get() = models.firstOrNull { it.id == form.modelId }

    val platform: Platform? get() = platforms.firstOrNull { it.id == form.platformId }

    val coverPlatform: Platform? get() = platforms.firstOrNull { it.id == cover.platformId }

    val modelOptions: List<ModelOption> get() = StudioModels.options(models, form.kind)

    val issues: FormIssues get() = issuesOf(form, model, platform)

    val coverIssues: CoverIssues
        get() = coverIssues(
            cover,
            templates.map { it.id },
            coverPlatform,
            assets.firstOrNull { it.id == cover.backgroundAssetId },
        )

    /** What the screen may show in red now; [issues] still decides whether anything is sent. */
    val shownIssues: FormIssues get() = if (attempted) issues else issues.withoutMissing(form)

    val shownCoverIssues: CoverIssues
        get() = if (coverAttempted) coverIssues else coverIssues.withoutMissing(cover)

    val canSubmit: Boolean get() = !submitting && issues.isClean && model != null

    val canSubmitCover: Boolean get() = !coverSubmitting && coverIssues.isClean

    /** Assets that can serve as a reference or a cover background: images only. */
    val imageAssets: List<Asset> get() = assets.filter { it.kind == AssetKind.IMAGE }

    val studioJobs: List<Job> get() = jobs.filter { StudioJobs.isStudio(it.kind) }

    val activeJobs: List<Job> get() = studioJobs.filter { it.status.isActive }

    val historyJobs: List<Job>
        get() = studioJobs
            .filter { historyKind == null || it.kind == historyKind }
            .filter { historyStatus == null || it.status == historyStatus }

    /** Filters are worth their row once there are two jobs to tell apart, or one is already set. */
    val historyFilterable: Boolean
        get() = studioJobs.size > 1 || historyKind != null || historyStatus != null

    val selectedJob: Job? get() = studioJobs.firstOrNull { it.id == selectedJobId }

    val selectedAsset: Asset? get() = selectedJob?.let { firstAssetOf(it.assetIds, assets) }

    val selectedProvenance: ProvenanceSummary? get() = provenanceOf(selectedAsset)
}

/**
 * One paid submission, from its first unconfirmed send to the confirmed one. It is compared by
 * identity: a gateway response only changes the screen while its own submission is still pending,
 * and a confirmation only goes to the gateway that quoted it.
 */
private class PendingSubmit(
    val submission: GenerateSubmission,
    val model: AmrModel,
    val api: GatewayApi,
)

/**
 * Studio's state holder. Selections live in [SavedStateHandle], so a half-filled form survives
 * process death; server state comes from the shared job cache and the gateway's own lists.
 */
class StudioViewModel(
    private val env: StudioEnvironment,
    private val handle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(
        StudioUiState(
            tab = handle.get<String>(KEY_TAB)?.let { name -> StudioTab.entries.firstOrNull { it.name == name } }
                ?: StudioTab.GENERATE,
            form = GenerateForm(
                kind = handle.get<String>(KEY_KIND)?.let(GenerationKind::of) ?: GenerationKind.IMAGE,
                modelId = handle.get<String>(KEY_MODEL),
                platformId = handle.get<String>(KEY_PLATFORM),
                prompt = handle.get<String>(KEY_PROMPT).orEmpty(),
                params = handle.get<String>(KEY_PARAMS)?.let(::decodeParams) ?: JsonObject(emptyMap()),
                referenceIds = handle.get<ArrayList<String>>(KEY_REFS)?.toList().orEmpty(),
                seedText = handle.get<String>(KEY_SEED).orEmpty(),
                durationSec = handle.get<Int>(KEY_DURATION),
                voice = handle.get<String>(KEY_VOICE),
            ),
            cover = CoverForm(
                templateId = handle.get<String>(KEY_COVER_TEMPLATE),
                platformId = handle.get<String>(KEY_COVER_PLATFORM),
                backgroundAssetId = handle.get<String>(KEY_COVER_BACKGROUND),
                title = handle.get<String>(KEY_COVER_TITLE).orEmpty(),
                subtitle = handle.get<String>(KEY_COVER_SUBTITLE).orEmpty(),
            ),
            selectedJobId = handle.get<String>(KEY_JOB),
            historyKind = handle.get<String>(KEY_HISTORY_KIND),
            historyStatus = handle.get<String>(KEY_HISTORY_STATUS)
                ?.let { name -> JobStatus.entries.firstOrNull { it.name == name } },
        ),
    )

    val state: StateFlow<StudioUiState> = _state.asStateFlow()

    private var pending: PendingSubmit? = null
    private var loadedFor: GatewayApi? = null
    private var loadJob: CoroutineJob? = null

    init {
        viewModelScope.launch {
            env.jobs.collect { jobs -> _state.update { it.withJobs(jobs) } }
        }
        viewModelScope.launch {
            var online = false
            env.connection.collect { snapshot ->
                val api = env.api
                _state.update { it.copy(standalone = snapshot.isCloud) }
                val cameBack = !online && snapshot.state == ConnectionState.ONLINE
                online = snapshot.state == ConnectionState.ONLINE
                // A quote from one gateway never confirms a submission on another.
                if (pending != null && pending?.api !== api) dropPending()
                if (api == null) return@collect
                // A catalogue that failed while the gateway was away loads itself once it is back.
                if (api !== loadedFor || (cameBack && _state.value.catalogueError != null)) load(api)
            }
        }
        env.api?.let { load(it) }
    }

    /** Loads the catalogue, platforms, templates and status in one pass. */
    fun refresh() {
        val api = env.api ?: return
        load(api)
    }

    private fun load(api: GatewayApi) {
        loadedFor = api
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, catalogueError = null) }
            // A failed list keeps what the screen already has, so one dropped call does not wipe
            // the catalogue or the chosen model.
            var failure: Throwable? = null
            var fetchedModels: List<AmrModel>? = null
            var fetchedPlatforms: List<Platform>? = null
            var fetchedTemplates: List<ComposeTemplate>? = null
            var status: Status? = null
            runCatching { api.amrModels() }
                .onSuccess { fetchedModels = it.items.distinctBy(AmrModel::id) }
                .onFailure { failure = it }
            // Without a gateway there are none, which is an answer and not a failure.
            runCatching { api.platforms().also { fetchedPlatforms = it } }
                .recoverCatching { if (it.isNeedsGateway) fetchedPlatforms = emptyList() else throw it }
                .onFailure { failure = failure ?: it }
            runCatching { api.composeTemplates().also { fetchedTemplates = it } }
                .recoverCatching { if (it.isNeedsGateway) fetchedTemplates = emptyList() else throw it }
                .onFailure { failure = failure ?: it }
            runCatching { api.status() }.onSuccess { status = it }.onFailure { failure = failure ?: it }
            if (failure is CancellationException) throw failure
            val modelBefore = _state.value.form.modelId
            _state.update { current ->
                val models = fetchedModels ?: current.models
                val platforms = fetchedPlatforms ?: current.platforms
                val templates = fetchedTemplates ?: current.templates
                val form = current.form
                val options = StudioModels.options(models, form.kind)
                val keepModel = options.firstOrNull { it.model.id == form.modelId }
                val nextModel = when {
                    keepModel?.available == true -> keepModel.model.id
                    else -> options.firstOrNull { it.available }?.model?.id
                }
                val cover = current.cover
                current.copy(
                    loading = false,
                    models = models,
                    platforms = platforms,
                    templates = templates,
                    status = status ?: current.status,
                    catalogueError = failure?.let { describe(it) },
                    // A platform chosen while a gateway was paired means nothing to the service itself.
                    form = form.copy(
                        modelId = nextModel,
                        platformId = form.platformId.takeUnless { current.standalone },
                    ),
                    cover = cover.copy(
                        templateId = cover.templateId ?: templates.firstOrNull()?.id,
                    ),
                ).withCoverPlatform()
            }
            if (_state.value.form.modelId != modelBefore) dropQuote(MODEL_CHANGED)
        }
    }

    // --- tabs and selection ----------------------------------------------------------------------

    fun selectTab(tab: StudioTab) {
        val keepJob = tab == StudioTab.JOBS
        _state.update {
            val next = it.copy(tab = tab, selectedJobId = if (keepJob) it.selectedJobId else null, pushNote = null)
            if (tab == StudioTab.COVER) next.withCoverPlatform() else next
        }
        handle[KEY_TAB] = tab.name
        if (!keepJob) handle[KEY_JOB] = null
    }

    fun openJob(jobId: String?) {
        _state.update { it.copy(selectedJobId = jobId, pushNote = null) }
        handle[KEY_JOB] = jobId
    }

    fun setHistoryKind(kind: String?) {
        _state.update { it.copy(historyKind = kind) }
        handle[KEY_HISTORY_KIND] = kind
    }

    fun setHistoryStatus(status: JobStatus?) {
        _state.update { it.copy(historyStatus = status) }
        handle[KEY_HISTORY_STATUS] = status?.name
    }

    // --- generate form ---------------------------------------------------------------------------

    fun setKind(kind: GenerationKind) {
        dropQuote()
        _state.update { it.copy(attempted = false) }
        updateForm { form ->
            val options = StudioModels.options(_state.value.models, kind)
            val available = options.firstOrNull { it.available }?.model
            form.copy(
                kind = kind,
                modelId = available?.id,
                params = JsonObject(emptyMap()),
                durationSec = available?.let(StudioModels::defaultDuration),
                voice = null,
                seedText = "",
                gatewayUnsupported = emptyMap(),
                promptLimitOverride = null,
                referenceIds = if (kind == GenerationKind.AUDIO) emptyList() else form.referenceIds,
            )
        }
        handle[KEY_KIND] = kind.wire
        handle[KEY_MODEL] = _state.value.form.modelId
        handle[KEY_DURATION] = _state.value.form.durationSec
        handle[KEY_VOICE] = null
        handle[KEY_SEED] = ""
        handle[KEY_PARAMS] = encodeParams(_state.value.form.params)
    }

    fun setModel(modelId: String) {
        dropQuote()
        _state.update { it.copy(attempted = false) }
        val model = _state.value.models.firstOrNull { it.id == modelId }
        updateForm { form ->
            form.copy(
                modelId = modelId,
                params = JsonObject(emptyMap()),
                durationSec = model?.let(StudioModels::defaultDuration)
                    ?: form.durationSec.takeIf { form.kind != GenerationKind.VIDEO },
                voice = null,
                seedText = "",
                gatewayUnsupported = emptyMap(),
                promptLimitOverride = null,
            )
        }
        handle[KEY_MODEL] = modelId
        handle[KEY_DURATION] = _state.value.form.durationSec
        handle[KEY_VOICE] = null
        handle[KEY_SEED] = ""
        handle[KEY_PARAMS] = encodeParams(_state.value.form.params)
    }

    fun setPlatform(platformId: String?) {
        updateForm { it.copy(platformId = platformId) }
        handle[KEY_PLATFORM] = platformId
    }

    fun setPrompt(prompt: String) {
        updateForm { it.copy(prompt = prompt) }
        _state.update { it.copy(draftNote = null) }
        handle[KEY_PROMPT] = prompt
    }

    fun setParams(params: JsonObject) {
        updateForm { it.copy(params = params) }
        handle[KEY_PARAMS] = encodeParams(params)
    }

    fun setSeed(text: String) {
        updateForm { it.copy(seedText = text) }
        handle[KEY_SEED] = text
    }

    fun setDuration(seconds: Int?) {
        updateForm { it.copy(durationSec = seconds) }
        handle[KEY_DURATION] = seconds
    }

    fun setVoice(voice: String?) {
        updateForm { it.copy(voice = voice) }
        handle[KEY_VOICE] = voice
    }

    fun toggleReference(assetId: String) {
        updateForm { form ->
            val next = if (assetId in form.referenceIds) {
                form.referenceIds - assetId
            } else {
                form.referenceIds + assetId
            }
            form.copy(referenceIds = next)
        }
        handle[KEY_REFS] = ArrayList(_state.value.form.referenceIds)
    }

    fun clearReferences() {
        updateForm { it.copy(referenceIds = emptyList()) }
        handle[KEY_REFS] = ArrayList<String>()
    }

    fun setReferencePicker(open: Boolean) {
        _state.update { it.copy(referencePickerOpen = open, pushNote = null) }
    }

    /**
     * Uses a Library image as a reference and opens the Generate tab. The gateway accepts PNG, JPEG
     * and WebP references only, so a video or audio pick is refused here instead of failing inside a
     * paid submit. An asset the job cache does not hold yet (a Library pick that opens Studio before
     * the cache loads, or an older asset) is looked up on the gateway before it is added.
     */
    fun useAsReference(assetId: String) {
        _state.update {
            it.copy(tab = StudioTab.GENERATE, selectedJobId = null, referencePickerOpen = false, pushNote = null)
        }
        handle[KEY_TAB] = StudioTab.GENERATE.name
        handle[KEY_JOB] = null
        val known = _state.value.assets.firstOrNull { it.id == assetId }
        if (known != null) {
            addReference(known)
            return
        }
        val api = env.api
        if (api == null) {
            refuseReference("No gateway is paired, so the asset could not be checked.")
            return
        }
        viewModelScope.launch {
            val asset = try {
                api.asset(assetId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refuseReference(describe(e).body)
                return@launch
            }
            addReference(asset)
        }
    }

    private fun addReference(asset: Asset) {
        if (asset.kind != AssetKind.IMAGE) {
            refuseReference(
                "Only images can be used as a reference; this asset is a ${asset.kind.name.lowercase()}.",
            )
            return
        }
        if (_state.value.form.kind != GenerationKind.IMAGE) setKind(GenerationKind.IMAGE)
        updateForm { form ->
            form.copy(referenceIds = (form.referenceIds + asset.id).distinct())
        }
        handle[KEY_REFS] = ArrayList(_state.value.form.referenceIds)
    }

    private fun describe(error: Throwable, kind: GenerationKind? = null): StudioMessage =
        StudioErrors.from(error, kind, standalone = _state.value.standalone)

    private fun refuseReference(reason: String) {
        _state.update { it.copy(submitError = StudioMessage(title = "Reference not added", body = reason)) }
    }

    /** Whether [reuseJob] can fill the form from this job. */
    fun canReuse(job: Job): Boolean = formOf(job) != null

    /**
     * Fills the Generate form with the settings of an earlier generation. It never submits: a paid
     * run still goes through the form's own checks and the cost gate.
     */
    fun reuseJob(job: Job) {
        val form = formOf(job) ?: return
        dropQuote()
        _state.update {
            it.copy(
                tab = StudioTab.GENERATE,
                selectedJobId = null,
                form = form,
                attempted = false,
                draftNote = null,
                submitError = null,
                pushNote = null,
            )
        }
        handle[KEY_TAB] = StudioTab.GENERATE.name
        handle[KEY_JOB] = null
        handle[KEY_KIND] = form.kind.wire
        handle[KEY_MODEL] = form.modelId
        handle[KEY_PLATFORM] = form.platformId
        handle[KEY_PROMPT] = form.prompt
        handle[KEY_PARAMS] = encodeParams(form.params)
        handle[KEY_REFS] = ArrayList(form.referenceIds)
        handle[KEY_SEED] = form.seedText
        handle[KEY_DURATION] = form.durationSec
        handle[KEY_VOICE] = form.voice
    }

    fun dismissDraftNote() = _state.update { it.copy(draftNote = null) }

    fun dismissSubmitError() = _state.update { it.copy(submitError = null) }

    /**
     * Drafts a prompt with a text model. The result replaces the prompt only when it is usable and
     * the person has not edited the prompt while the draft was being written.
     */
    fun improvePrompt() {
        val api = env.api ?: return
        val current = _state.value
        if (current.drafting) return
        val draftedFrom = current.form.prompt
        val notes = draftedFrom.trim()
        val assetId = current.form.referenceIds.firstOrNull()
        _state.update { it.copy(drafting = true, draftNote = null, submitError = null) }
        viewModelScope.launch {
            runCatching {
                api.draft(
                    DraftRequest(
                        task = DraftTask.PROMPT,
                        platform = current.form.platformId,
                        context = DraftContext(
                            notes = notes.takeIf { it.isNotEmpty() },
                            assetId = assetId,
                        ),
                    ),
                )
            }.onSuccess { response ->
                val text = response.text.trim()
                val limit = promptLimitOf(_state.value.form, _state.value.model)
                val edited = _state.value.form.prompt != draftedFrom
                _state.update { state ->
                    state.copy(
                        drafting = false,
                        draftNote = if (text.isEmpty()) {
                            "The text model returned nothing; the prompt is unchanged."
                        } else if (edited) {
                            "The prompt was edited while the draft was being written, so your text was kept."
                        } else if (text.length > limit) {
                            "The draft is ${text.length} characters, over the $limit limit, so the " +
                                "prompt was left unchanged."
                        } else {
                            "Prompt drafted by ${response.model}."
                        },
                    )
                }
                if (text.isNotEmpty() && !edited && text.length <= limit) {
                    updateForm { it.copy(prompt = text) }
                    handle[KEY_PROMPT] = text
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                // Said under the prompt, where the button was pressed, not by the send button.
                val message = describe(error)
                _state.update { it.copy(drafting = false, draftNote = "${message.title}. ${message.body}") }
            }
        }
    }

    // --- submit ----------------------------------------------------------------------------------

    /** Sends the form without confirmation first, so the gateway states its own estimate. */
    fun submit() {
        val current = _state.value
        if (current.submitting) return
        val model = current.model
        if (model == null || !current.issues.isClean) {
            _state.update { it.copy(attempted = true) }
            return
        }
        val api = env.api
        if (api == null) {
            dropPending(NO_GATEWAY)
            return
        }
        val submission = buildSubmission(current.form, model)
        val waiting = PendingSubmit(submission, model, api)
        pending = waiting
        send(waiting, confirm = false)
    }

    /** Confirms the quote on screen; there is nothing to confirm unless the cost sheet is showing. */
    fun confirmSubmit() {
        val waiting = pending ?: return
        if (_state.value.confirm == null) return
        val api = env.api
        when {
            api == null -> dropPending(NO_GATEWAY)
            api !== waiting.api -> dropPending(GATEWAY_CHANGED)
            else -> send(waiting, confirm = true)
        }
    }

    fun dismissConfirm() = dropPending()

    /** Closes the cost sheet once the form no longer matches the quote on it. */
    private fun dropQuote(message: StudioMessage? = null) {
        if (_state.value.confirm != null) dropPending(message)
    }

    /** Forgets the pending submission and its cost sheet; a late response for it changes nothing. */
    private fun dropPending(message: StudioMessage? = null) {
        pending = null
        _state.update {
            it.copy(submitting = false, confirm = null, submitError = message ?: it.submitError)
        }
    }

    private fun send(waiting: PendingSubmit, confirm: Boolean) {
        val api = waiting.api
        _state.update { it.copy(submitting = true, submitError = null, confirm = null) }
        viewModelScope.launch {
            val s = waiting.submission
            try {
                val job = when (s.kind) {
                    GenerationKind.IMAGE -> api.amrImage(
                        AmrImageRequest(
                            model = s.model,
                            prompt = s.prompt.orEmpty(),
                            platform = s.platform,
                            refAssetIds = s.refAssetIds,
                            seed = s.seed,
                            params = s.params.takeIf { it.isNotEmpty() },
                            confirm = confirm,
                        ),
                    )

                    GenerationKind.VIDEO -> api.amrVideo(
                        AmrVideoRequest(
                            model = s.model,
                            prompt = s.prompt.orEmpty(),
                            platform = s.platform,
                            durationSec = s.durationSec?.toDouble(),
                            refAssetIds = s.refAssetIds,
                            params = s.params.takeIf { it.isNotEmpty() },
                            confirm = confirm,
                        ),
                    )

                    GenerationKind.AUDIO -> api.amrAudio(
                        AmrAudioRequest(
                            model = s.model,
                            params = s.params.takeIf { it.isNotEmpty() },
                            voice = s.voice,
                            confirm = confirm,
                        ),
                    )
                }
                if (pending !== waiting) return@launch
                pending = null
                _state.update {
                    it.copy(
                        submitting = false,
                        tab = StudioTab.JOBS,
                        selectedJobId = job.id,
                        attempted = false,
                        form = it.form.copy(gatewayUnsupported = emptyMap()),
                    )
                }
                handle[KEY_TAB] = StudioTab.JOBS.name
                handle[KEY_JOB] = job.id
                refreshStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                if (pending !== waiting) return@launch
                val confirmation = e.confirmation
                if (confirmation != null && !confirm) {
                    val fromGateway = confirmation.estimate?.takeIf { it.isKnown }
                    val estimate = fromGateway
                        ?: waiting.model.estimate?.takeIf { it.isKnown }
                        ?: confirmation.estimate
                        ?: waiting.model.estimate
                        ?: CostEstimate()
                    _state.update {
                        it.copy(
                            submitting = false,
                            confirm = confirmation.copy(
                                model = confirmation.model ?: waiting.model.id,
                                kind = confirmation.kind ?: s.kind.wire,
                                estimate = estimate,
                            ),
                        )
                    }
                } else {
                    pending = null
                    val message = describe(e, s.kind)
                    _state.update {
                        it.copy(
                            submitting = false,
                            submitError = message,
                            form = it.form.copy(
                                gatewayUnsupported = it.form.gatewayUnsupported +
                                    message.unsupported.associateWith { key ->
                                        "The gateway has no request path for this field."
                                    },
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                if (pending !== waiting) return@launch
                pending = null
                _state.update { it.copy(submitting = false, submitError = describe(e, s.kind)) }
            }
        }
    }

    /** Asks the gateway to stop waiting for a job; a refused request is said, not swallowed. */
    fun cancelJob(jobId: String) {
        viewModelScope.launch {
            try {
                env.cancelJob(jobId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        pushNote = "The stop request did not go through, so this app is still waiting for " +
                            "the job. ${describe(e).body}",
                    )
                }
            }
        }
    }

    // --- cover -----------------------------------------------------------------------------------

    fun setCoverTemplate(id: String?) {
        updateCover { it.copy(templateId = id) }
        handle[KEY_COVER_TEMPLATE] = id
    }

    fun setCoverPlatform(id: String?) {
        updateCover { it.copy(platformId = id) }
        handle[KEY_COVER_PLATFORM] = id
    }

    fun setCoverBackground(assetId: String?) {
        updateCover { it.copy(backgroundAssetId = assetId) }
        handle[KEY_COVER_BACKGROUND] = assetId
        _state.update { it.copy(backgroundPickerOpen = false) }
    }

    fun setCoverTitle(title: String) {
        updateCover { it.copy(title = title) }
        handle[KEY_COVER_TITLE] = title
    }

    fun setCoverSubtitle(subtitle: String) {
        updateCover { it.copy(subtitle = subtitle) }
        handle[KEY_COVER_SUBTITLE] = subtitle
    }

    fun setBackgroundPicker(open: Boolean) {
        _state.update { it.copy(backgroundPickerOpen = open) }
    }

    /** Prefills the cover form from a generated image and switches to the Cover tab. */
    fun useAsCoverBackground(assetId: String) {
        updateCover { it.copy(backgroundAssetId = assetId) }
        handle[KEY_COVER_BACKGROUND] = assetId
        _state.update { it.copy(tab = StudioTab.COVER, selectedJobId = null).withCoverPlatform() }
        handle[KEY_TAB] = StudioTab.COVER.name
        handle[KEY_JOB] = null
    }

    fun dismissCoverError() = _state.update { it.copy(coverError = null) }

    fun submitCover() {
        val current = _state.value
        if (current.coverSubmitting) return
        if (!current.coverIssues.isClean) {
            _state.update { it.copy(coverAttempted = true) }
            return
        }
        val api = env.api
        if (api == null) {
            _state.update {
                it.copy(
                    coverError = StudioMessage(
                        title = "No gateway",
                        body = "Pair this phone with a gateway before composing a cover.",
                    ),
                )
            }
            return
        }
        val submission = buildCoverSubmission(current.cover)
        _state.update { it.copy(coverSubmitting = true, coverError = null) }
        viewModelScope.launch {
            try {
                val job = api.composeCover(
                    CoverRequest(
                        backgroundAssetId = submission.backgroundAssetId,
                        title = submission.title,
                        subtitle = submission.subtitle,
                        template = submission.template,
                        platform = submission.platform,
                    ),
                )
                _state.update {
                    it.copy(
                        coverSubmitting = false,
                        coverAttempted = false,
                        tab = StudioTab.JOBS,
                        selectedJobId = job.id,
                    )
                }
                handle[KEY_TAB] = StudioTab.JOBS.name
                handle[KEY_JOB] = job.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(coverSubmitting = false, coverError = describe(e)) }
            }
        }
    }

    // --- design push -----------------------------------------------------------------------------

    fun loadDesignProjects() {
        val api = env.api ?: return
        viewModelScope.launch {
            runCatching { api.odProjects() }
                .onSuccess { projects ->
                    _state.update {
                        it.copy(
                            designProjects = projects.projects.map { project -> project.id to project.name },
                            designProjectsError = null,
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.update { it.copy(designProjectsError = describe(error).body) }
                }
        }
    }

    fun pushToProject(projectId: String, assetId: String) {
        val api = env.api ?: return
        _state.update { it.copy(pushing = true, pushNote = null) }
        viewModelScope.launch {
            runCatching { api.odPush(projectId, assetId) }
                .onSuccess { job ->
                    _state.update { it.copy(pushing = false, pushNote = "Sent to the project.") }
                    // The gateway records the push as a job; wait for its terminal state to report honestly.
                    awaitJob(job.id)
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.update {
                        it.copy(pushing = false, pushNote = describe(error).body)
                    }
                }
        }
    }

    private suspend fun awaitJob(jobId: String) {
        val api = env.api ?: return
        repeat(PUSH_POLLS) {
            val job = runCatching { api.job(jobId) }.getOrNull() ?: return
            if (job.status.isTerminal) {
                _state.update {
                    it.copy(
                        pushing = false,
                        pushNote = when (job.status) {
                            JobStatus.SUCCEEDED -> "Sent to the project."
                            else -> job.error?.message ?: "The project did not accept the file."
                        },
                    )
                }
                return
            }
            kotlinx.coroutines.delay(PUSH_POLL_MILLIS)
        }
        _state.update { it.copy(pushing = false, pushNote = "Still uploading; check Jobs for the result.") }
    }

    fun dismissPushNote() = _state.update { it.copy(pushNote = null) }

    private fun refreshStatus() {
        val api = env.api ?: return
        viewModelScope.launch {
            runCatching { api.status() }.onSuccess { status -> _state.update { it.copy(status = status) } }
        }
    }

    private fun updateForm(block: (GenerateForm) -> GenerateForm) {
        _state.update { it.copy(form = block(it.form), submitError = null) }
    }

    private fun updateCover(block: (CoverForm) -> CoverForm) {
        _state.update { it.copy(cover = block(it.cover), coverError = null) }
    }

    private fun StudioUiState.withJobs(jobs: JobsState): StudioUiState =
        copy(jobs = jobs.jobs, assets = jobs.assets)

    /**
     * Fills in the platform of the last cover, or the one chosen in Generate. With neither, the
     * choice stays open: the first name in the alphabet is not something anyone picked.
     */
    private fun StudioUiState.withCoverPlatform(): StudioUiState {
        if (cover.platformId != null) return this
        val platformId = StudioJobs.lastCoverPlatform(jobs, platforms) ?: form.platformId
        return if (platformId == null) this else copy(cover = cover.copy(platformId = platformId))
    }

    private val Throwable.isNeedsGateway: Boolean get() = this is GatewayException && isNeedsGateway

    private companion object {
        const val KEY_TAB = "studio.tab"
        const val KEY_KIND = "studio.kind"
        const val KEY_MODEL = "studio.model"
        const val KEY_PLATFORM = "studio.platform"
        const val KEY_PROMPT = "studio.prompt"
        const val KEY_PARAMS = "studio.params"
        const val KEY_REFS = "studio.refs"
        const val KEY_SEED = "studio.seed"
        const val KEY_DURATION = "studio.duration"
        const val KEY_VOICE = "studio.voice"
        const val KEY_COVER_TEMPLATE = "studio.cover.template"
        const val KEY_COVER_PLATFORM = "studio.cover.platform"
        const val KEY_COVER_BACKGROUND = "studio.cover.background"
        const val KEY_COVER_TITLE = "studio.cover.title"
        const val KEY_COVER_SUBTITLE = "studio.cover.subtitle"
        const val KEY_JOB = "studio.job"
        const val KEY_HISTORY_KIND = "studio.history.kind"
        const val KEY_HISTORY_STATUS = "studio.history.status"
        const val PUSH_POLLS = 20
        const val PUSH_POLL_MILLIS = 1_500L

        val NO_GATEWAY = StudioMessage(
            title = "No gateway",
            body = "Pair this phone with a gateway before generating.",
        )

        val MODEL_CHANGED = StudioMessage(
            title = "Model changed",
            body = "The model list changed while the cost was on screen. Generate again to see the new estimate.",
        )

        val GATEWAY_CHANGED = StudioMessage(
            title = "Gateway changed",
            body = "The cost was quoted by another gateway. Generate again to see this one's estimate.",
        )

        fun encodeParams(params: JsonObject): String? =
            if (params.isEmpty()) null else com.opdapk.core.model.OpdJson.encodeToString(JsonObject.serializer(), params)

        fun decodeParams(text: String): JsonObject = runCatching {
            com.opdapk.core.model.OpdJson.decodeFromString(JsonObject.serializer(), text)
        }.getOrDefault(JsonObject(emptyMap()))
    }
}
