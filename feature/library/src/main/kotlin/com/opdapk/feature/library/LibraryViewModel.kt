package com.opdapk.feature.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.connection.ConnectionSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Page
import com.opdapk.core.model.Platform
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UriUploadSource
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Page size for both lists: large enough to fill a grid, small enough for one request. */
private const val PAGE_SIZE = 60

private const val MAX_UPLOAD_BYTES = 4L * 1024 * 1024 * 1024

/**
 * State for the whole Library: the two paged lists, the open asset or job, uploads and actions.
 *
 * The lists come from the gateway, paged by [Pager]; the live cache in the app graph supplies the
 * rows the event stream pushes and the rows that are still worth showing while the gateway cannot
 * be reached. Nothing here invents server state.
 *
 * Every user selection (tab, filters, search, order, layout) lives in [SavedStateHandle], so it
 * survives rotation and process death; a filter change re-reads the first page.
 */
internal class LibraryViewModel(
    private val env: LibraryEnvironment,
    private val saved: SavedStateHandle,
) : ViewModel() {

    /** The paired gateway client, or null while no gateway is paired. Read after [connection] changes. */
    val api: GatewayApi? get() = env.api

    private val _query = MutableStateFlow(
        AssetQuery(
            kind = saved.get<String>(KEY_KIND)?.let { name -> kindFromName(name) },
            origin = saved.get<String>(KEY_ORIGIN)?.let { name -> originFromName(name) },
            synthetic = SyntheticFilter.from(saved.get<String>(KEY_SYNTHETIC)),
            search = saved.get<String>(KEY_SEARCH).orEmpty(),
            sort = AssetSort.from(saved.get<String>(KEY_SORT)),
        ),
    )
    val query: StateFlow<AssetQuery> = _query.asStateFlow()

    private val _jobQuery = MutableStateFlow(
        JobQuery(
            kind = saved.get<String>(KEY_JOB_KIND)?.takeIf { it.isNotBlank() },
            status = saved.get<String>(KEY_JOB_STATUS)?.let { name -> statusFromName(name) },
        ),
    )
    val jobQuery: StateFlow<JobQuery> = _jobQuery.asStateFlow()

    private val _tab = MutableStateFlow(LibraryTab.from(saved.get<String>(KEY_TAB)))
    val tab: StateFlow<LibraryTab> = _tab.asStateFlow()

    private val _layout = MutableStateFlow(AssetLayout.from(saved.get<String>(KEY_LAYOUT)))
    val layout: StateFlow<AssetLayout> = _layout.asStateFlow()

    private val assetPager = Pager<Asset>(key = Asset::id) { cursor -> fetchAssets(cursor) }
    private val jobPager = Pager<Job>(key = Job::id) { cursor -> fetchJobs(cursor) }

    val assetPage: StateFlow<PageState<Asset>> = assetPager.state
    val jobPage: StateFlow<PageState<Job>> = jobPager.state

    private val _uploads = MutableStateFlow<List<UploadItem>>(emptyList())
    val uploads: StateFlow<List<UploadItem>> = _uploads.asStateFlow()

    private val _openAssetId = MutableStateFlow(saved.get<String>(KEY_OPEN_ASSET)?.takeIf { it.isNotBlank() })
    val openAssetId: StateFlow<String?> = _openAssetId.asStateFlow()

    private val _openJobId = MutableStateFlow(saved.get<String>(KEY_OPEN_JOB)?.takeIf { it.isNotBlank() })
    val openJobId: StateFlow<String?> = _openJobId.asStateFlow()

    private val _assetDetail = MutableStateFlow(AssetDetailState())
    val assetDetail: StateFlow<AssetDetailState> = _assetDetail.asStateFlow()

    private val _jobDetail = MutableStateFlow(JobDetailState())
    val jobDetail: StateFlow<JobDetailState> = _jobDetail.asStateFlow()

    private val _platforms = MutableStateFlow<List<Platform>>(emptyList())
    val platforms: StateFlow<List<Platform>> = _platforms.asStateFlow()

    private val _templates = MutableStateFlow<List<ComposeTemplate>>(emptyList())
    val templates: StateFlow<List<ComposeTemplate>> = _templates.asStateFlow()

    private val _catalogError = MutableStateFlow<String?>(null)
    val catalogError: StateFlow<String?> = _catalogError.asStateFlow()

    private val _catalogLoading = MutableStateFlow(false)
    val catalogLoading: StateFlow<Boolean> = _catalogLoading.asStateFlow()

    private val _projects = MutableStateFlow<List<ProjectChoice>>(emptyList())
    val projects: StateFlow<List<ProjectChoice>> = _projects.asStateFlow()

    private val _projectsError = MutableStateFlow<String?>(null)
    val projectsError: StateFlow<String?> = _projectsError.asStateFlow()

    private val _projectsLoading = MutableStateFlow(false)
    val projectsLoading: StateFlow<Boolean> = _projectsLoading.asStateFlow()

    private val noticeQueue = Channel<Notice>(Channel.BUFFERED)

    /** One notice per action, in the order they finished; none replaces one still on screen. */
    val notice: Flow<Notice> = noticeQueue.receiveAsFlow()

    private val _actionBusy = MutableStateFlow(false)
    val actionBusy: StateFlow<Boolean> = _actionBusy.asStateFlow()

    private val uploadJobs = HashMap<Long, CoroutineJob>()
    private val deletedAssetIds = HashSet<String>()
    private val downloadingAssetIds = HashSet<String>()
    private var noticeCounter = 0L
    private var uploadCounter = 0L
    private var openedAssetId: String? = null
    private var openedJobId: String? = null

    val connection: StateFlow<ConnectionSnapshot> = env.connection

    private val liveAssets: StateFlow<List<Asset>> = env.liveAssets
    private val liveJobs: StateFlow<List<Job>> = env.liveJobs

    /**
     * The assets on screen: the loaded pages with the live cache merged in (a row the stream pushed
     * replaces the paged copy; a cached row that matches the filters appears before the first page
     * arrives and while the gateway is unreachable). The filters and the order are applied last.
     */
    val assets: StateFlow<List<Asset>> = combine(
        assetPage,
        liveAssets,
        query,
    ) { page, live, current ->
        page.items.mergedWith(
            live.filter { it.id !in deletedAssetIds && it.matchesServerFilters(current) },
            Asset::id,
        ).applyQuery(current)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The jobs on screen, with the same merge as [assets]. */
    val jobs: StateFlow<List<Job>> = combine(
        jobPage,
        liveJobs,
        jobQuery,
    ) { page, live, current ->
        page.items.mergedWith(live.filter { it.matchesFilters(current) }, Job::id).newestFirst()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        reloadAssets()
        reloadJobs()
        watchConnection()
    }

    /**
     * The gateway contract's "(re)connect" rule: once the link is back, re-read both lists, so a
     * screen that failed while the gateway was unreachable repairs itself instead of waiting for a
     * manual retry. A transition into ONLINE is the only trigger; nothing reloads while offline.
     */
    private fun watchConnection() {
        viewModelScope.launch {
            var previous = connection.value.state
            var gateway = api
            connection.collect { snapshot ->
                val state = snapshot.state
                val current = api
                if (current !== gateway) {
                    // Another gateway, or none: what is on screen came from the old one.
                    gateway = current
                    reloadAssets()
                    reloadJobs()
                    reopenDetails()
                } else if (state == ConnectionState.ONLINE && previous != ConnectionState.ONLINE) {
                    reloadAssets()
                    reloadJobs()
                }
                previous = state
            }
        }
    }

    /** Reads the open asset and job again from the gateway now paired, dropping the old copies. */
    private fun reopenDetails() {
        openedAssetId?.let { id -> loadAsset(id, seed = null) }
        openedJobId?.let { id -> loadJob(id, seed = null) }
    }

    // --- selections ---------------------------------------------------------------------------------

    fun selectTab(value: LibraryTab) {
        saved[KEY_TAB] = value.name
        _tab.value = value
    }

    fun setLayout(value: AssetLayout) {
        saved[KEY_LAYOUT] = value.name
        _layout.value = value
    }

    fun setKind(value: AssetKind?) {
        saved[KEY_KIND] = value?.name
        _query.update { it.copy(kind = value) }
        reloadAssets()
    }

    fun setOrigin(value: AssetOrigin?) {
        saved[KEY_ORIGIN] = value?.name
        _query.update { it.copy(origin = value) }
        reloadAssets()
    }

    fun setSynthetic(value: SyntheticFilter) {
        saved[KEY_SYNTHETIC] = value.name
        _query.update { it.copy(synthetic = value) }
        reloadAssets()
    }

    fun setSearch(value: String) {
        saved[KEY_SEARCH] = value
        _query.update { it.copy(search = value) }
    }

    fun setSort(value: AssetSort) {
        saved[KEY_SORT] = value.name
        _query.update { it.copy(sort = value) }
    }

    /** Turns the three filters off and leaves the search and the order as they are. */
    fun clearFilterChoices() {
        saved[KEY_KIND] = null
        saved[KEY_ORIGIN] = null
        saved[KEY_SYNTHETIC] = SyntheticFilter.ANY.name
        _query.update { it.copy(kind = null, origin = null, synthetic = SyntheticFilter.ANY) }
        reloadAssets()
    }

    fun clearAssetFilters() {
        saved[KEY_KIND] = null
        saved[KEY_ORIGIN] = null
        saved[KEY_SYNTHETIC] = SyntheticFilter.ANY.name
        saved[KEY_SEARCH] = ""
        saved[KEY_SORT] = AssetSort.NEWEST.name
        _query.value = AssetQuery()
        reloadAssets()
    }

    fun setJobKind(value: String?) {
        saved[KEY_JOB_KIND] = value
        _jobQuery.update { it.copy(kind = value) }
        reloadJobs()
    }

    fun setJobStatus(value: JobStatus?) {
        saved[KEY_JOB_STATUS] = value?.name
        _jobQuery.update { it.copy(status = value) }
        reloadJobs()
    }

    fun clearJobFilters() {
        saved[KEY_JOB_KIND] = null
        saved[KEY_JOB_STATUS] = null
        _jobQuery.value = JobQuery()
        reloadJobs()
    }

    // --- lists --------------------------------------------------------------------------------------

    fun reloadAssets() {
        viewModelScope.launch { assetPager.reload() }
    }

    fun refreshAssets() {
        viewModelScope.launch { assetPager.refresh() }
    }

    fun loadMoreAssets() {
        viewModelScope.launch { assetPager.loadMore() }
    }

    fun reloadJobs() {
        viewModelScope.launch { jobPager.reload() }
    }

    fun refreshJobs() {
        viewModelScope.launch { jobPager.refresh() }
    }

    fun loadMoreJobs() {
        viewModelScope.launch { jobPager.loadMore() }
    }

    fun refreshAll() {
        refreshAssets()
        refreshJobs()
    }

    private suspend fun fetchAssets(cursor: String?): Page<Asset> {
        val client = api ?: throw unpaired()
        val current = _query.value
        return client.assets(
            kind = current.kind,
            origin = current.origin,
            synthetic = current.synthetic.wire,
            limit = PAGE_SIZE,
            cursor = cursor,
        )
    }

    private suspend fun fetchJobs(cursor: String?): Page<Job> {
        val client = api ?: throw unpaired()
        val current = _jobQuery.value
        return client.jobs(
            kind = current.kind,
            status = current.status?.wire,
            limit = PAGE_SIZE,
            cursor = cursor,
        )
    }

    // --- asset detail -------------------------------------------------------------------------------

    fun openAsset(id: String) {
        if (openedAssetId == id && _assetDetail.value.asset?.id == id) return
        openedAssetId = id
        saved[KEY_OPEN_ASSET] = id
        _openAssetId.value = id
        loadAsset(id, seed = assetPage.value.items.firstOrNull { it.id == id })
    }

    /** Shows [seed] while the gateway's copy of asset [id] is read. */
    private fun loadAsset(id: String, seed: Asset?) {
        _assetDetail.value = AssetDetailState(
            asset = seed,
            loading = true,
            downloading = id in downloadingAssetIds,
        )
        viewModelScope.launch {
            val client = api
            if (client == null) {
                _assetDetail.update { it.copy(loading = false) }
                return@launch
            }
            try {
                val asset = client.asset(id)
                if (isStale(client)) return@launch
                assetPager.upsert(asset)
                updateAssetDetail(id) { it.copy(asset = asset, loading = false, missing = false, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                if (isStale(client)) return@launch
                if (e.httpStatus == 404 || e.code == "not_found") {
                    assetPager.remove(id)
                    deletedAssetIds += id
                    updateAssetDetail(id) { it.copy(loading = false, asset = null, missing = true, error = null) }
                } else {
                    updateAssetDetail(id) { it.copy(loading = false, error = e.message) }
                }
            } catch (e: Exception) {
                updateAssetDetail(id) { it.copy(loading = false, error = e.message) }
            }
        }
    }

    /** Applies [block] to the asset viewer only while [id] is still the asset open in it. */
    private fun updateAssetDetail(id: String, block: (AssetDetailState) -> AssetDetailState) {
        if (openedAssetId == id) _assetDetail.update(block)
    }

    /** Applies [block] to the job viewer only while [id] is still the job open in it. */
    private fun updateJobDetail(id: String, block: (JobDetailState) -> JobDetailState) {
        if (openedJobId == id) _jobDetail.update(block)
    }

    /** True when [client] is no longer the paired gateway, so its answer belongs to the old one. */
    private fun isStale(client: GatewayApi): Boolean = api !== client

    fun closeAsset() {
        openedAssetId = null
        saved[KEY_OPEN_ASSET] = null
        _openAssetId.value = null
        _assetDetail.value = AssetDetailState()
    }

    /** Re-reads the open asset; used by pull-to-refresh and after an action changed it. */
    /** Re-reads the open asset. A 404 marks it missing, which is how a deleted asset shows. */
    fun refreshOpenAsset() {
        val id = openedAssetId ?: return
        if (_assetDetail.value.loading) return
        openedAssetId = null
        _assetDetail.update { it.copy(loading = true, error = null) }
        openAsset(id)
    }

    /** Deletes the open asset once, however often the confirmation is tapped, and closes its viewer. */
    fun deleteOpenAsset() {
        val detail = _assetDetail.value
        val id = detail.asset?.id ?: return
        if (detail.deleting) return
        _assetDetail.update { it.copy(deleting = true, error = null) }
        viewModelScope.launch {
            try {
                env.deleteAsset(id)
                assetPager.remove(id)
                deletedAssetIds += id
                if (openedAssetId == id) closeAsset()
                notify(if (connection.value.isCloud) "Deleted from this phone." else "Deleted from the gateway.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateAssetDetail(id) { it.copy(deleting = false, error = e.message) }
            }
        }
    }

    /**
     * Saves the open asset to this phone through [save], once per asset at a time. The download
     * outlives its viewer: progress shows only while that asset is open, and the outcome is
     * announced wherever the user is by then.
     */
    fun downloadOpenAsset(save: suspend (GatewayApi, Asset, (Float?) -> Unit) -> Result<String>) {
        val asset = _assetDetail.value.asset ?: return
        val client = api
        if (client == null) {
            notify("Pair this phone with a gateway first.")
            return
        }
        if (!downloadingAssetIds.add(asset.id)) return
        _assetDetail.update { it.copy(downloading = true, downloadFraction = null) }
        viewModelScope.launch {
            try {
                save(client, asset) { fraction ->
                    updateAssetDetail(asset.id) { it.copy(downloadFraction = fraction) }
                }.fold(
                    onSuccess = { saved -> notify("Saved to Downloads as ${saved.ifBlank { asset.name }}") },
                    onFailure = { error ->
                        notify(error.message?.takeIf { it.isNotBlank() } ?: "The download did not finish. Try again.")
                    },
                )
            } finally {
                downloadingAssetIds.remove(asset.id)
                updateAssetDetail(asset.id) { it.copy(downloading = false, downloadFraction = null) }
            }
        }
    }

    /**
     * Hands the open asset to another app through [hand], which copies the file and opens Android's
     * share sheet. It returns what went wrong, or null.
     */
    fun shareOpenAsset(hand: suspend (GatewayApi, Asset) -> String?) {
        val asset = _assetDetail.value.asset ?: return
        val client = api
        if (client == null) {
            notify("Pair this phone with a gateway first.")
            return
        }
        if (_assetDetail.value.sharing) return
        _assetDetail.update { it.copy(sharing = true) }
        viewModelScope.launch {
            try {
                hand(client, asset)?.let { problem -> notify(problem) }
            } finally {
                updateAssetDetail(asset.id) { it.copy(sharing = false) }
            }
        }
    }

    // --- job detail ---------------------------------------------------------------------------------

    fun openJob(id: String) {
        if (openedJobId == id && _jobDetail.value.job?.id == id) return
        openedJobId = id
        saved[KEY_OPEN_JOB] = id
        _openJobId.value = id
        loadJob(id, seed = jobPage.value.items.firstOrNull { it.id == id })
    }

    /** Shows [seed] while the gateway's copy of job [id] is read. */
    private fun loadJob(id: String, seed: Job?) {
        _jobDetail.value = JobDetailState(job = seed, loading = true)
        viewModelScope.launch { fetchJob(id) }
    }

    /**
     * Re-reads the open job. What is on screen stays (a cancelled job's outcome is not thrown away
     * by a refresh), and a job the gateway no longer has is reported as missing.
     */
    fun refreshOpenJob() {
        val id = openedJobId ?: return
        if (_jobDetail.value.loading || _jobDetail.value.acting) return
        _jobDetail.update { it.copy(loading = it.job == null, error = null) }
        viewModelScope.launch { fetchJob(id) }
    }

    private suspend fun fetchJob(id: String) {
        val client = api
        if (client == null) {
            updateJobDetail(id) { it.copy(loading = false) }
            return
        }
        try {
            val job = client.job(id)
            if (isStale(client)) return
            jobPager.upsert(job)
            updateJobDetail(id) { it.copy(job = job, loading = false, missing = false, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            if (isStale(client)) return
            if (e.httpStatus == 404 || e.code == "not_found") {
                updateJobDetail(id) { it.copy(loading = false, job = null, missing = true, error = null) }
            } else {
                updateJobDetail(id) { it.copy(loading = false, error = e.message) }
            }
        } catch (e: Exception) {
            updateJobDetail(id) { it.copy(loading = false, error = e.message) }
        }
    }

    fun closeJob() {
        openedJobId = null
        saved[KEY_OPEN_JOB] = null
        _openJobId.value = null
        _jobDetail.value = JobDetailState()
    }

    /** Cancels the open job once, however often the confirmation is tapped. */
    fun cancelOpenJob() {
        val detail = _jobDetail.value
        val job = detail.job ?: return
        if (!job.status.isActive || detail.acting) return
        _jobDetail.update { it.copy(acting = true, outcome = null, error = null) }
        viewModelScope.launch {
            try {
                val client = api ?: throw unpaired()
                val updated = client.cancelJob(job.id)
                jobPager.upsert(updated)
                updateJobDetail(job.id) {
                    it.copy(job = updated, acting = false, outcome = if (connection.value.isCloud) "Cancelled." else "Stopped waiting for this job.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateJobDetail(job.id) { it.copy(acting = false, error = e.message) }
            }
        }
    }

    /** Sends a failed or cancelled job again when [retryPlan] allows it, once per confirmation. */
    fun retryOpenJob() {
        val detail = _jobDetail.value
        val job = detail.job ?: return
        if (detail.acting) return
        val plan = retryPlan(job)
        if (plan !is RetryPlan.Available) return
        _jobDetail.update { it.copy(acting = true, outcome = null, error = null) }
        viewModelScope.launch {
            try {
                val client = api ?: throw unpaired()
                val created = when (val request = plan.request) {
                    is RetryRequest.Probe -> client.mediaProbe(com.opdapk.core.model.ProbeRequest(request.assetId))
                    is RetryRequest.Plan -> client.mediaPlan(request.body)
                    is RetryRequest.Render -> client.mediaRender(request.body)
                    is RetryRequest.Verify -> client.mediaVerify(
                        com.opdapk.core.model.VerifyRequest(request.assetId, request.platform),
                    )
                    is RetryRequest.Loudness -> client.mediaLoudness(
                        com.opdapk.core.model.LoudnessRequest(request.assetId),
                    )
                    is RetryRequest.Metadata -> client.mediaMetadata(request.body)
                    is RetryRequest.Cover -> client.composeCover(request.body)
                    is RetryRequest.DesignExport -> client.odExport(
                        request.projectId,
                        com.opdapk.core.model.OdExportRequest(request.format),
                    )
                    is RetryRequest.DesignPush -> client.odPush(request.projectId, request.assetId, request.name)
                }
                jobPager.upsert(created)
                updateJobDetail(job.id) {
                    it.copy(
                        acting = false,
                        outcome = "Sent again as a new job. It is listed under Jobs.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateJobDetail(job.id) { it.copy(acting = false, error = e.message) }
            }
        }
    }

    // --- uploads ------------------------------------------------------------------------------------

    /**
     * Queues picked files. Each file is checked before anything is sent: an empty file or one over
     * the gateway's 4 GiB limit is refused with a reason instead of failing halfway through.
     */
    fun enqueueUploads(context: Context, uris: List<Uri>) {
        uris.forEach { uri ->
            val source = runCatching { UriUploadSource.from(context, uri) }.getOrNull()
            if (source == null) {
                notify("That file could not be read.")
                return@forEach
            }
            enqueueUpload(source)
        }
    }

    fun enqueueUpload(source: UploadSource) {
        val id = ++uploadCounter
        val refusal = refuseUpload(source)
        if (refusal != null) {
            _uploads.update {
                it + UploadItem(
                    id = id,
                    fileName = source.fileName,
                    mimeType = source.mimeType,
                    totalBytes = source.sizeBytes,
                    status = UploadStatus.FAILED,
                    message = refusal,
                )
            }
            return
        }
        _uploads.update {
            it + UploadItem(
                id = id,
                fileName = source.fileName,
                mimeType = source.mimeType,
                totalBytes = source.sizeBytes,
            )
        }
        val job = viewModelScope.launch { runUpload(id, source) }
        uploadJobs[id] = job
    }

    fun cancelUpload(id: Long) {
        uploadJobs.remove(id)?.cancel()
        _uploads.update { list ->
            list.map { item ->
                if (item.id == id && !item.status.isFinished) {
                    item.copy(status = UploadStatus.CANCELED, message = "Cancelled. Nothing was stored.")
                } else {
                    item
                }
            }
        }
    }

    fun clearFinishedUploads() {
        _uploads.update { list -> list.filterNot { it.status.isFinished } }
    }

    private suspend fun runUpload(id: Long, source: UploadSource) {
        updateUpload(id) { it.copy(status = UploadStatus.RUNNING, message = null) }
        try {
            val client = api ?: throw unpaired()
            val asset = client.uploadAsset(source) { sent, total ->
                updateUpload(id) { it.copy(bytesSent = sent, totalBytes = if (total > 0) total else it.totalBytes) }
            }
            assetPager.upsert(asset)
            updateUpload(id) { it.copy(status = UploadStatus.DONE, assetId = asset.id, message = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateUpload(id) { it.copy(status = UploadStatus.FAILED, message = e.message) }
        } finally {
            uploadJobs.remove(id)
        }
    }

    private fun updateUpload(id: Long, block: (UploadItem) -> UploadItem) {
        _uploads.update { list -> list.map { if (it.id == id) block(it) else it } }
    }

    // --- actions ------------------------------------------------------------------------------------

    /** Platform profiles for the cover dialog; the gateway owns the list. */
    fun loadPlatforms() {
        if (_catalogLoading.value) return
        _catalogLoading.value = true
        _catalogError.value = null
        viewModelScope.launch {
            try {
                val client = api ?: throw unpaired()
                _platforms.value = client.platforms()
                _templates.value = runCatching { client.composeTemplates() }.getOrDefault(emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _platforms.value = emptyList()
                _catalogError.value = e.message
            } finally {
                _catalogLoading.value = false
            }
        }
    }

    fun loadProjects() {
        if (_projectsLoading.value) return
        _projectsLoading.value = true
        _projectsError.value = null
        viewModelScope.launch {
            try {
                val client = api ?: throw unpaired()
                val list = client.odProjects().projects
                    .filter { it.id.isNotBlank() }
                    .map { ProjectChoice(id = it.id, name = it.name.ifBlank { it.id }) }
                    .sortedBy { it.name.lowercase() }
                _projects.value = list
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _projects.value = emptyList()
                _projectsError.value = e.message
            } finally {
                _projectsLoading.value = false
            }
        }
    }

    /** Pushes the open asset into a Design project; the gateway records an `od.push` job. */
    fun pushOpenAsset(projectId: String) {
        val asset = _assetDetail.value.asset ?: return
        runAction {
            val client = api ?: throw unpaired()
            val job = client.odPush(projectId, asset.id)
            jobPager.upsert(job)
            "Sent to the project. The job is listed under Jobs."
        }
    }

    /** Starts a cover from the open image; the gateway records a `compose.cover` job. */
    fun composeCover(platformId: String, title: String, subtitle: String?, templateId: String?) {
        val asset = _assetDetail.value.asset ?: return
        runAction {
            val client = api ?: throw unpaired()
            val job = client.composeCover(
                com.opdapk.core.model.CoverRequest(
                    backgroundAssetId = asset.id,
                    title = title,
                    subtitle = subtitle?.takeIf { it.isNotBlank() },
                    template = templateId?.takeIf { it.isNotBlank() },
                    platform = platformId,
                ),
            )
            jobPager.upsert(job)
            "Cover job started. It is listed under Jobs."
        }
    }

    fun notify(text: String) {
        noticeQueue.trySend(Notice(id = ++noticeCounter, text = text))
    }

    private fun runAction(block: suspend () -> String) {
        if (_actionBusy.value) return
        _actionBusy.value = true
        viewModelScope.launch {
            try {
                notify(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "That did not work.")
            } finally {
                _actionBusy.value = false
            }
        }
    }

    private fun unpaired(): GatewayException = GatewayException(
        code = "not_paired",
        message = "Pair this device with a gateway first.",
        retryable = false,
        httpStatus = 409,
    )

    private fun <T> List<T>.mergedWith(live: List<T>, key: (T) -> String): List<T> {
        if (live.isEmpty()) return this
        val fresh = live.associateBy(key)
        val seen = HashSet<String>(size + live.size)
        val out = ArrayList<T>(size + live.size)
        for (item in this) {
            val newest = fresh[key(item)] ?: item
            if (seen.add(key(newest))) out.add(newest)
        }
        for (item in live) {
            if (seen.add(key(item))) out.add(item)
        }
        return out
    }

    companion object {
        private const val KEY_TAB = "library.tab"
        private const val KEY_LAYOUT = "library.layout"
        private const val KEY_KIND = "library.kind"
        private const val KEY_ORIGIN = "library.origin"
        private const val KEY_SYNTHETIC = "library.synthetic"
        private const val KEY_SEARCH = "library.search"
        private const val KEY_SORT = "library.sort"
        private const val KEY_JOB_KIND = "library.jobKind"
        private const val KEY_JOB_STATUS = "library.jobStatus"
        private const val KEY_OPEN_ASSET = "library.openAsset"
        private const val KEY_OPEN_JOB = "library.openJob"

        fun factory(graph: AppGraph): ViewModelProvider.Factory = viewModelFactory {
            initializer { LibraryViewModel(GraphEnvironment(graph), createSavedStateHandle()) }
        }
    }
}

/**
 * What the view model needs from the app: the paired client, the link state and the live rows the
 * event stream pushes. An interface so the screen's logic can be tested without a device.
 */
internal interface LibraryEnvironment {
    /** Null while no gateway is paired. */
    val api: GatewayApi?
    val connection: StateFlow<ConnectionSnapshot>
    val liveAssets: StateFlow<List<Asset>>
    val liveJobs: StateFlow<List<Job>>

    /**
     * Deletes asset [id] on the gateway and drops it from the live rows every screen reads; throws
     * when the gateway refuses or no gateway is paired.
     */
    suspend fun deleteAsset(id: String)
}

/** The app graph as a [LibraryEnvironment]: the client, the connection snapshot and the live cache. */
internal class GraphEnvironment(private val graph: AppGraph) : LibraryEnvironment {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val api: GatewayApi? get() = graph.gateway.api

    override val connection: StateFlow<ConnectionSnapshot> = graph.gateway.state

    private val cache = graph.jobs.state

    override val liveAssets: StateFlow<List<Asset>> =
        cache.map { it.assets }.stateIn(scope, SharingStarted.Eagerly, cache.value.assets)

    override val liveJobs: StateFlow<List<Job>> =
        cache.map { it.jobs }.stateIn(scope, SharingStarted.Eagerly, cache.value.jobs)

    override suspend fun deleteAsset(id: String) = graph.jobs.deleteAsset(id)
}

private fun kindFromName(name: String): AssetKind? = AssetKind.entries.firstOrNull { it.name == name }

private fun originFromName(name: String): AssetOrigin? = AssetOrigin.entries.firstOrNull { it.name == name }

private fun statusFromName(name: String): JobStatus? = JobStatus.entries.firstOrNull { it.name == name }

/** Why a file must not be sent, or null when it may be. */
internal fun refuseUpload(source: UploadSource): String? = when {
    source.sizeBytes == 0L -> "That file is empty, so there is nothing to upload."
    source.sizeBytes > MAX_UPLOAD_BYTES ->
        "That file is larger than the 4 GB this app accepts."
    else -> null
}
