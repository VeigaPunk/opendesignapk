package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.CostConfirmation
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.OdAudioKinds
import com.opdapk.core.model.OdMediaGenerateRequest
import com.opdapk.core.model.OdMediaGenerateResponse
import com.opdapk.core.model.OdMediaLimits
import com.opdapk.core.model.OdMediaModel
import com.opdapk.core.model.OdMediaModelList
import com.opdapk.core.model.OdMediaSurfaces
import com.opdapk.core.model.OdMediaTask
import com.opdapk.core.model.OdMediaTaskSnapshot
import com.opdapk.core.model.OdMediaTasks
import com.opdapk.core.model.Status
import com.opdapk.core.model.mediaResult
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The few gateway calls the project-media screen makes, narrowed so the state holder can be tested
 * with a fake instead of the whole [GatewayApi] surface.
 */
internal interface ProjectMediaApi {
    suspend fun models(projectId: String, cloud: Boolean): OdMediaModelList

    suspend fun tasks(projectId: String, includeDone: Boolean): OdMediaTasks

    suspend fun generate(projectId: String, request: OdMediaGenerateRequest): OdMediaGenerateResponse

    /** One daemon long-poll; the caller passes the previous `nextSince` back in. */
    suspend fun waitMediaTask(taskId: String, since: Long): OdMediaTaskSnapshot

    suspend fun cancelJob(id: String): Job

    suspend fun status(): Status
}

/**
 * The production adapter: every call lands on the paired gateway's own route. Two adapters are equal
 * when they wrap the same client, so a cost quote can be tied to the gateway that gave it.
 */
internal fun GatewayApi.asProjectMediaApi(): ProjectMediaApi = GatewayMediaApi(this)

private data class GatewayMediaApi(private val gateway: GatewayApi) : ProjectMediaApi {
    override suspend fun models(projectId: String, cloud: Boolean): OdMediaModelList =
        gateway.odMediaModels(projectId, cloud)

    override suspend fun tasks(projectId: String, includeDone: Boolean): OdMediaTasks =
        gateway.odMediaTasks(projectId, includeDone)

    override suspend fun generate(
        projectId: String,
        request: OdMediaGenerateRequest,
    ): OdMediaGenerateResponse = gateway.odGenerateMedia(projectId, request)

    override suspend fun waitMediaTask(taskId: String, since: Long): OdMediaTaskSnapshot =
        gateway.odWaitMediaTask(taskId, since, WAIT_TIMEOUT_MS)

    override suspend fun cancelJob(id: String): Job = gateway.cancelJob(id)

    override suspend fun status(): Status = gateway.status()
}

/** One daemon wait snapshot as the screen shows it: status, new progress lines and the cursor. */
internal data class MediaWaitState(
    val taskId: String,
    val status: String = "",
    /** Progress lines collected from every snapshot, oldest first. */
    val progress: List<String> = emptyList(),
    /** The cursor to send with the next wait; the daemon's own `nextSince`. */
    val nextSince: Long = 0,
    val watching: Boolean = false,
    val error: String? = null,
    /** The daemon's failure ladder value, shown verbatim next to its readable sentence. */
    val nextStep: String? = null,
    val fileName: String? = null,
) {
    val isTerminal: Boolean
        get() = status == "done" || status == "failed" || status == "interrupted"
}

/** What the person has filled in for one generation. */
internal data class MediaForm(
    val surface: String = OdMediaSurfaces.IMAGE,
    val modelId: String? = null,
    val prompt: String = "",
    val aspect: String? = null,
    /** Free-form for image models: `1K`, `2K`, `1024x1024`. Empty means the model's own default. */
    val resolution: String = "",
    /** Free-form for image models: `high`, `medium`. Empty means the model's own default. */
    val quality: String = "",
    val videoLengthSec: Int? = null,
    val audioKind: String = OdAudioKinds.MUSIC,
    val audioDurationSec: Int? = null,
    /** Project-relative image paths, in the order the daemon should read them. */
    val imageRefs: List<String> = emptyList(),
) {
    val withinReferenceLimit: Boolean get() = imageRefs.size <= OdMediaLimits.MAX_IMAGE_REFERENCES
}

/** The media screen's state: the catalogues, the form, the confirmation gate and this project's jobs. */
internal data class ProjectMediaUiState(
    val loading: Boolean = true,
    /** Models the design service's account confirms it can place, when that catalogue was readable. */
    val accountCatalogue: OdMediaModelList? = null,
    /** Every model the daemon's own registry lists, including ones that need a provider key. */
    val fullCatalogue: OdMediaModelList? = null,
    val catalogueNote: String? = null,
    val catalogueError: String? = null,
    val status: Status? = null,
    val tasks: List<OdMediaTask> = emptyList(),
    val tasksLoading: Boolean = false,
    val tasksError: String? = null,
    val form: MediaForm = MediaForm(),
    val jobs: List<Job> = emptyList(),
    val acceptedJob: Job? = null,
    val submitting: Boolean = false,
    val confirm: CostConfirmation? = null,
    val submitError: String? = null,
    val notice: String? = null,
    val cancelJobId: String? = null,
    val cancelling: Boolean = false,
    /** The daemon-side task this screen is long-polling, if any. */
    val wait: MediaWaitState? = null,
) {
    val hasCatalogue: Boolean get() = accountCatalogue != null || fullCatalogue != null

    /** True when the account catalogue answered but names no model at all. */
    val accountCatalogueEmpty: Boolean get() = accountCatalogue?.isEmpty() != false

    /** Models the account itself confirms for the chosen surface (and audio kind). */
    val accountModelsForSurface: List<OdMediaModel>
        get() = accountCatalogue.modelsFor(form.surface, form.audioKind)

    private val fullModelsForSurface: List<OdMediaModel>
        get() = fullCatalogue.modelsFor(form.surface, form.audioKind)

    /**
     * The models of the chosen surface. A surface the account does not list falls back to the
     * service's full list, per surface, so an account with video entitlement can still use the
     * operator's own image keys without pretending the account confirmed them.
     */
    val models: List<OdMediaModel>
        get() = accountModelsForSurface.ifEmpty { fullModelsForSurface }

    /** True when this surface's models come from the full list because the account lists none. */
    val usingFullForSurface: Boolean
        get() = accountModelsForSurface.isEmpty() && fullModelsForSurface.isNotEmpty()

    /** True when the models on screen are the ones the account itself confirms. */
    val surfaceSourceIsAccount: Boolean get() = accountModelsForSurface.isNotEmpty()

    /** The catalogue whose published parameters belong to the models on screen. */
    val activeCatalogue: OdMediaModelList?
        get() = if (surfaceSourceIsAccount) accountCatalogue else fullCatalogue

    val aspects: List<String> get() = activeCatalogue?.aspects.orEmpty()

    val videoLengths: List<Int> get() = activeCatalogue?.videoLengthsSec.orEmpty()

    val audioDurations: List<Int> get() = activeCatalogue?.audioDurationsSec.orEmpty()

    /**
     * The honest note for a per-surface fallback. Null when the account has no catalogue at all
     * (the screen-wide `catalogueNote` already explains that) or when the account confirms this
     * surface.
     */
    val surfaceFallbackNote: String?
        get() = if (usingFullForSurface && !accountCatalogueEmpty) {
            "The account catalogue has no ${surfaceWord(form.surface, form.audioKind)} model, so this " +
                "list comes from the service's full catalogue. A model here may need a provider key on " +
                "the design service."
        } else {
            null
        }

    val model: OdMediaModel? get() = models.firstOrNull { it.id == form.modelId }

    val budget: BudgetStatus? get() = status?.budget

    /** The chosen model takes an input image, so references are offered and sent. */
    val referenceModels: Boolean get() = model?.acceptsImageReference == true

    /**
     * This project's jobs, newest first. The shared cache's row wins over the 202 receipt once it
     * arrives: the receipt is only a fallback for the moment before the event stream catches up, and
     * keeping it first would hide the terminal status and the failure's `nextStep`.
     */
    val projectJobs: List<Job>
        get() {
            val known = jobs.mapTo(HashSet()) { it.id }
            val receipt = acceptedJob?.takeIf { it.id !in known }
            return (jobs + listOfNotNull(receipt)).sortedByDescending { it.createdAt.orEmpty() }
        }

    val activeJobs: List<Job> get() = projectJobs.filter { it.status.isActive }

    val canSubmit: Boolean
        get() = !submitting &&
            form.modelId != null &&
            form.prompt.isNotBlank() &&
            form.withinReferenceLimit
}

/**
 * The project-media screen's state holder.
 *
 * Server state comes from the gateway: the catalogue, the daemon's task rows, and the shared job
 * cache fed by `/v1/events`. A paid submit stops at the gateway's `409 confirmation_required`; the
 * request is kept only in memory, so leaving the screen cannot resubmit it, and the confirmation
 * is sent exactly once from [confirmSubmit].
 */
internal class ProjectMediaViewModel(
    private val projectId: String,
    private val api: () -> ProjectMediaApi?,
    jobsState: StateFlow<JobsState>,
) : ViewModel() {

    private val _state = MutableStateFlow(ProjectMediaUiState())
    val state: StateFlow<ProjectMediaUiState> = _state.asStateFlow()

    /** The refused request waiting for a cost confirmation, with the gateway that quoted it; never persisted. */
    private var pending: Pair<OdMediaGenerateRequest, ProjectMediaApi>? = null

    private var watchJob: CoroutineJob? = null

    init {
        viewModelScope.launch {
            jobsState.collect { snapshot ->
                val mine = snapshot.jobs
                    .filter { it.kind == JobKinds.OD_MEDIA && belongsToProject(it) }
                    .sortedByDescending { it.createdAt.orEmpty() }
                _state.update { it.copy(jobs = mine) }
            }
        }
        refresh()
    }

    /** Reads the catalogue (account first, then the daemon's full list), status and task rows. */
    fun refresh() {
        val client = api()
        if (client == null) {
            _state.update { it.copy(loading = false, catalogueError = null) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(loading = !it.hasCatalogue, catalogueError = null) }
            val cloud = runCatching { client.models(projectId, cloud = true) }
            val full = runCatching { client.models(projectId, cloud = false) }
            val account = cloud.getOrNull()?.takeIf { !it.isEmpty() }
            val fullList = full.getOrNull()?.takeIf { !it.isEmpty() }
            val note = when {
                cloud.isFailure -> "The account catalogue could not be verified; each kind without an " +
                    "account model uses the service's full list, and those models may need a provider key."
                account == null -> "The account catalogue lists no media model; each kind uses the " +
                    "service's full list, and those models may need a provider key."
                full.isFailure -> "The service's full catalogue could not be loaded; only models the " +
                    "account confirms are shown."
                else -> null
            }
            val failure = if (account == null && fullList == null) {
                cloud.exceptionOrNull() ?: full.exceptionOrNull()
            } else {
                null
            }
            val status = runCatching { client.status() }.getOrNull()
            _state.update { current ->
                val nextAccount = account ?: current.accountCatalogue
                val nextFull = fullList ?: current.fullCatalogue
                current.copy(
                    loading = false,
                    accountCatalogue = nextAccount,
                    fullCatalogue = nextFull,
                    catalogueNote = if (nextAccount != null || nextFull != null) note else null,
                    catalogueError = if (nextAccount == null && nextFull == null) {
                        failure?.let(::describe) ?: "The media catalogue did not load."
                    } else {
                        null
                    },
                    status = status ?: current.status,
                    form = current.form.withCatalogues(nextAccount, nextFull),
                )
            }
            refreshTasks(client)
        }
    }

    /** Re-reads the daemon's task rows, including finished ones. */
    fun refreshTasks(client: ProjectMediaApi? = api()) {
        if (client == null) return
        viewModelScope.launch {
            _state.update { it.copy(tasksLoading = true, tasksError = null) }
            try {
                val answer = client.tasks(projectId, includeDone = true)
                _state.update { it.copy(tasksLoading = false, tasks = answer.tasks) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(tasksLoading = false, tasksError = describe(e)) }
            }
        }
    }

    // --- form ------------------------------------------------------------------------------------

    fun setSurface(surface: String) {
        if (surface !in OdMediaSurfaces.all) return
        _state.update { state ->
            val next = state.form.copy(
                surface = surface,
                modelId = null,
                aspect = if (surface == OdMediaSurfaces.AUDIO) null else state.form.aspect,
                videoLengthSec = if (surface == OdMediaSurfaces.VIDEO) state.form.videoLengthSec else null,
                audioDurationSec = if (surface == OdMediaSurfaces.AUDIO) state.form.audioDurationSec else null,
                imageRefs = if (surface == OdMediaSurfaces.AUDIO) emptyList() else state.form.imageRefs,
            )
            state.copy(
                form = next.withCatalogues(state.accountCatalogue, state.fullCatalogue),
                submitError = null,
                notice = null,
            )
        }
    }

    fun setModel(modelId: String) {
        _state.update { it.copy(form = it.form.copy(modelId = modelId)) }
    }

    fun setPrompt(prompt: String) {
        _state.update { it.copy(form = it.form.copy(prompt = prompt), submitError = null) }
    }

    fun setAspect(aspect: String?) {
        _state.update { it.copy(form = it.form.copy(aspect = aspect)) }
    }

    fun setResolution(resolution: String) {
        _state.update { it.copy(form = it.form.copy(resolution = resolution.take(32))) }
    }

    fun setQuality(quality: String) {
        _state.update { it.copy(form = it.form.copy(quality = quality.take(32))) }
    }

    fun setVideoLength(seconds: Int?) {
        _state.update { it.copy(form = it.form.copy(videoLengthSec = seconds)) }
    }

    fun setAudioKind(kind: String) {
        if (kind !in OdAudioKinds.all) return
        _state.update { state ->
            val next = state.form.copy(audioKind = kind, modelId = null)
            state.copy(form = next.withCatalogues(state.accountCatalogue, state.fullCatalogue))
        }
    }

    fun setAudioDuration(seconds: Int?) {
        _state.update { it.copy(form = it.form.copy(audioDurationSec = seconds)) }
    }

    /** Adds or removes one project image; the oldest choice is kept when the limit is reached. */
    fun toggleImageRef(name: String) {
        if (name.isBlank()) return
        _state.update { state ->
            val refs = state.form.imageRefs
            val next = when {
                name in refs -> refs - name
                refs.size >= OdMediaLimits.MAX_IMAGE_REFERENCES -> refs
                else -> refs + name
            }
            state.copy(form = state.form.copy(imageRefs = next))
        }
    }

    fun clearImageRefs() {
        _state.update { it.copy(form = it.form.copy(imageRefs = emptyList())) }
    }

    // --- submit and the cost gate ----------------------------------------------------------------

    fun submit() {
        val current = _state.value
        if (!current.canSubmit) return
        stopWatching()
        _state.update { it.copy(wait = null) }
        send(api(), requestFor(current, confirm = null))
    }

    /**
     * The person accepted the provider charge; the kept request goes out once, with `confirm:true`,
     * and only to the gateway that quoted it.
     */
    fun confirmSubmit() {
        val (request, quotedBy) = pending ?: return
        pending = null
        _state.update { it.copy(confirm = null) }
        val client = api()
        if (client != null && client != quotedBy) {
            _state.update {
                it.copy(
                    submitError = "The gateway changed after this cost was quoted, so nothing was sent. " +
                        "Generate again to see this gateway's estimate.",
                )
            }
            return
        }
        send(client, request.copy(confirm = true))
    }

    fun dismissConfirm() {
        pending = null
        _state.update { it.copy(confirm = null) }
    }

    fun dismissError() {
        _state.update { it.copy(submitError = null) }
    }


    private fun send(client: ProjectMediaApi?, request: OdMediaGenerateRequest) {
        if (client == null) {
            _state.update { it.copy(submitError = "No gateway is paired, so nothing was sent.") }
            return
        }
        _state.update { it.copy(submitting = true, submitError = null, notice = null) }
        viewModelScope.launch {
            try {
                val answer = client.generate(projectId, request)
                val job = answer.job
                val taskId = answer.taskId ?: job?.providerTaskId
                if (taskId != null) startWatching(client, taskId)
                _state.update {
                    it.copy(
                        submitting = false,
                        acceptedJob = job ?: it.acceptedJob,
                        submitError = if (job == null) {
                            "The gateway accepted the request but returned no job to follow."
                        } else {
                            null
                        },
                        notice = if (job == null) {
                            null
                        } else {
                            "Generation accepted. The gateway keeps working on it even if you leave this screen."
                        },
                    )
                }
                refreshTasks(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                if (e.isConfirmationRequired) {
                    pending = request to client
                    _state.update {
                        it.copy(
                            submitting = false,
                            confirm = e.confirmation
                                ?: CostConfirmation(model = request.model, kind = request.surface),
                        )
                    }
                } else {
                    _state.update { it.copy(submitting = false, submitError = submitFailure(e)) }
                }
            } catch (e: Exception) {
                _state.update { it.copy(submitting = false, submitError = describe(e)) }
            }
        }
    }

    private fun submitFailure(error: GatewayException): String {
        val base = describe(error)
        val hint = mediaNextStepHint(error.detail?.string("nextStep")) ?: return base
        return "$base $hint"
    }

    // --- daemon wait polling ---------------------------------------------------------------------

    /**
     * Long-polls the daemon's task with the `nextSince` cursor, so the screen shows the daemon's own
     * progress lines rather than only the gateway's phase. One failed wait stops the loop and is
     * shown; nothing is retried, and stopping only stops this screen's polling — the daemon task
     * keeps running.
     */
    fun startWatching(client: ProjectMediaApi, taskId: String, since: Long = 0) {
        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    wait = MediaWaitState(
                        taskId = taskId,
                        progress = it.wait?.progress.orEmpty(),
                        nextSince = since,
                        watching = true,
                    ),
                )
            }
            var cursor = since
            while (true) {
                val snapshot = try {
                    client.waitMediaTask(taskId, cursor)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { current ->
                        current.copy(
                            wait = current.wait?.copy(
                                watching = false,
                                error = describe(e),
                                nextStep = (e as? GatewayException)?.detail?.string("nextStep"),
                            ),
                        )
                    }
                    return@launch
                }
                cursor = snapshot.nextSince
                _state.update { current ->
                    val collected = current.wait?.progress.orEmpty() + snapshot.progress
                    current.copy(
                        wait = MediaWaitState(
                            taskId = taskId,
                            status = snapshot.status,
                            progress = collected.takeLast(MAX_WAIT_LINES),
                            nextSince = snapshot.nextSince,
                            watching = !snapshot.isTerminal,
                            error = snapshot.error?.message?.takeIf { it.isNotBlank() },
                            nextStep = snapshot.error?.nextStep,
                            fileName = snapshot.file?.name ?: current.wait?.fileName,
                        ),
                    )
                }
                if (snapshot.isTerminal) return@launch
            }
        }
    }

    /** Stops this screen's wait loop; the daemon task is not cancelled by it. */
    fun stopWatching() {
        watchJob?.cancel()
        watchJob = null
        _state.update { current -> current.copy(wait = current.wait?.copy(watching = false)) }
    }

    // --- cancel ----------------------------------------------------------------------------------

    /** Asks for the cancel confirmation; nothing is stopped until [confirmCancel]. */
    fun requestCancel(jobId: String) {
        _state.update { it.copy(cancelJobId = jobId, submitError = null) }
    }

    fun dismissCancel() {
        _state.update { it.copy(cancelJobId = null) }
    }

    fun confirmCancel() {
        val jobId = _state.value.cancelJobId ?: return
        val client = api()
        if (client == null) {
            _state.update { it.copy(cancelJobId = null) }
            return
        }
        stopWatching()
        _state.update { it.copy(cancelJobId = null, cancelling = true, submitError = null) }
        viewModelScope.launch {
            try {
                val job = client.cancelJob(jobId)
                _state.update {
                    it.copy(
                        cancelling = false,
                        acceptedJob = it.acceptedJob?.let { accepted ->
                            if (accepted.id == jobId) job else accepted
                        },
                        notice = "The gateway stopped tracking this generation. The provider may still " +
                            "finish it and charge for it.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(cancelling = false, submitError = describe(e)) }
            }
        }
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun belongsToProject(job: Job): Boolean {
        val inputProject = job.input?.string("projectId")
        val resultProject = job.mediaResult()?.projectId
        return inputProject == projectId || resultProject == projectId
    }

    private fun requestFor(state: ProjectMediaUiState, confirm: Boolean?): OdMediaGenerateRequest {
        val form = state.form
        val references = when {
            form.surface == OdMediaSurfaces.AUDIO -> emptyList()
            !state.referenceModels -> emptyList()
            else -> form.imageRefs.take(OdMediaLimits.MAX_IMAGE_REFERENCES)
        }
        return OdMediaGenerateRequest(
            surface = form.surface,
            model = form.modelId.orEmpty(),
            prompt = form.prompt.trim().takeIf { it.isNotEmpty() },
            aspect = if (form.surface == OdMediaSurfaces.AUDIO) {
                null
            } else {
                form.aspect?.takeIf { it.isNotBlank() }
            },
            resolution = form.resolution.trim()
                .takeIf { it.isNotEmpty() && form.surface == OdMediaSurfaces.IMAGE },
            quality = form.quality.trim()
                .takeIf { it.isNotEmpty() && form.surface == OdMediaSurfaces.IMAGE },
            length = form.videoLengthSec.takeIf { form.surface == OdMediaSurfaces.VIDEO },
            duration = form.audioDurationSec.takeIf { form.surface == OdMediaSurfaces.AUDIO },
            audioKind = form.audioKind.takeIf { form.surface == OdMediaSurfaces.AUDIO },
            image = references.firstOrNull(),
            images = references.drop(1).takeIf { it.isNotEmpty() },
            confirm = confirm,
        )
    }
}

/** Models for one surface, split by audio kind for audio. A missing catalogue lists none. */
private fun OdMediaModelList?.modelsFor(surface: String, audioKind: String): List<OdMediaModel> =
    this?.let { catalogue ->
        when (surface) {
            OdMediaSurfaces.AUDIO -> catalogue.audioModels(audioKind)
            else -> catalogue.models(surface)
        }
    }.orEmpty()

/** `image`, `video`, or the audio kind's own word, for a note that names the surface it explains. */
private fun surfaceWord(surface: String, audioKind: String): String = when (surface) {
    OdMediaSurfaces.IMAGE -> "image"
    OdMediaSurfaces.VIDEO -> "video"
    OdMediaSurfaces.AUDIO -> when (audioKind) {
        OdAudioKinds.MUSIC -> "music"
        OdAudioKinds.SPEECH -> "speech"
        OdAudioKinds.SFX -> "sound-effect"
        else -> "audio"
    }

    else -> surface
}

/**
 * Applies freshly read catalogues to the form: the surface's own source decides the models and the
 * parameters that belong to them, so a fallback list never borrows another surface's aspects.
 */
private fun MediaForm.withCatalogues(
    account: OdMediaModelList?,
    full: OdMediaModelList?,
): MediaForm {
    val source = if (account.modelsFor(surface, audioKind).isNotEmpty()) account else full
    val models = source.modelsFor(surface, audioKind)
    val chosen = models.firstOrNull { it.id == modelId }
        ?: models.firstOrNull { it.isDefault }
        ?: models.firstOrNull()
    val aspects = source?.aspects.orEmpty()
    val lengths = source?.videoLengthsSec.orEmpty()
    val durations = source?.audioDurationsSec.orEmpty()
    return copy(
        modelId = chosen?.id,
        // A parameter is sent only when the person chose one the daemon publishes; its absence
        // means "the model's own default", which is the only safe ask for a model whose catalogue
        // this app could not read.
        aspect = when {
            surface == OdMediaSurfaces.AUDIO -> null
            aspect != null && aspect in aspects -> aspect
            else -> null
        },
        videoLengthSec = if (surface == OdMediaSurfaces.VIDEO) {
            videoLengthSec?.takeIf { it in lengths }
        } else {
            null
        },
        audioDurationSec = if (surface == OdMediaSurfaces.AUDIO) {
            audioDurationSec?.takeIf { it in durations }
        } else {
            null
        },
    )
}

/**
 * The one sentence a person can act on, from the daemon's media failure ladder. An unknown step
 * stays silent instead of inventing advice.
 */
internal fun mediaNextStepHint(nextStep: String?): String? = when (nextStep) {
    "revise-request" -> "Revise the prompt or the reference images, then try again."
    "switch-model" -> "Another model may accept this request."
    "open-settings" -> "Add the provider's credential in the design service's own settings."
    "sign-in" -> "Sign in to the design service again, then retry."
    "add-credit" -> "The provider's balance is empty. Add credit before trying again."
    "confirm-paid-resubmission" -> "A new paid request needs a fresh confirmation."
    "retry-later" -> "This looks transient. Try again in a moment."
    "update-app" -> "The design service is too old for this request; update it first."
    "unsupported" -> "This project cannot generate this kind of media."
    "contact-support" -> "The service could not name a cause; report this one."
    else -> null
}

/** The `nextStep` a failed `od.media` job carries in its error detail, when the gateway recorded one. */
internal fun Job.mediaNextStep(): String? = error?.detail?.string("nextStep")

/**
 * The daemon's own ladder value, written exactly as it arrived. A screen shows this next to the
 * readable sentence so a support report can quote the value the service chose.
 */
internal fun nextStepLabel(nextStep: String?): String? =
    nextStep?.takeIf { it.isNotBlank() }?.let { "Next step: $it" }

private const val WAIT_TIMEOUT_MS = 25_000
private const val MAX_WAIT_LINES = 40
