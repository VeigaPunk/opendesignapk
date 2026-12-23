package com.opdapk.core.data.jobs

import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.Asset
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Job
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Live job and asset cache used by Studio, Design, Pipeline and Library. */
data class JobsState(
    val jobs: List<Job> = emptyList(),
    val assets: List<Asset> = emptyList(),
    val loaded: Boolean = false,
    val error: String? = null,
)

/**
 * Keeps the last known job and asset lists in memory, updated from the gateway's event stream.
 *
 * The stream is only collected while the device is paired. Every Connected frame (the first one
 * included) refetches both lists, single-flight, so reconnect storms cannot pile up requests; a
 * disconnect leaves the last lists on screen. Events are merged by id and the newest createdAt
 * stays first, matching the lists the gateway returns.
 */
class JobsRepository(private val gateway: GatewayRepository) {

    private val _state = MutableStateFlow(JobsState())

    val state: StateFlow<JobsState> = _state.asStateFlow()

    private val lock = Any()
    private val refreshMutex = Mutex()

    private var controller: CoroutineJob? = null
    private var listener: CoroutineJob? = null
    private var subscribedApi: GatewayApi? = null
    private var listedMode: ConnectionMode? = null

    @Volatile
    private var hostScope: CoroutineScope? = null

    /** Subscribes to connection changes and the event stream. Safe to call repeatedly. */
    fun start(scope: CoroutineScope) {
        synchronized(lock) {
            hostScope = scope
            if (controller?.isActive == true) return
            controller = scope.launch {
                gateway.state.collect { snapshot ->
                    val api = gateway.api
                    synchronized(lock) {
                        snapshot.pairing?.mode?.let { mode ->
                            // The other mode keeps its jobs and files elsewhere; none of them open here.
                            if (listedMode != null && listedMode != mode) _state.value = JobsState()
                            listedMode = mode
                        }
                        when {
                            snapshot.pairing == null || api == null -> unsubscribe()
                            api !== subscribedApi -> {
                                unsubscribe()
                                subscribedApi = api
                                listener = launch { listen(api) }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Stops the stream; the cached lists stay in [state]. */
    fun stop() {
        synchronized(lock) {
            controller?.cancel()
            controller = null
            unsubscribe()
            hostScope = null
        }
    }

    /** Refetches both lists, unless another refetch is already running. */
    suspend fun refresh() {
        if (!refreshMutex.tryLock()) return
        try {
            val api = gateway.api ?: return
            try {
                val (jobs, assets) = coroutineScope {
                    val jobs = async { api.jobs(limit = PAGE_SIZE) }
                    val assets = async { api.assets(limit = PAGE_SIZE) }
                    jobs.await() to assets.await()
                }
                _state.update {
                    it.copy(
                        jobs = jobs.items.newestFirst { job -> job.createdAt },
                        assets = assets.items.newestFirst { asset -> asset.createdAt },
                        loaded = true,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                onFailure(e)
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "The library could not be loaded.") }
            }
        } finally {
            refreshMutex.unlock()
        }
    }

    /** Streams one file to the gateway and puts the resulting asset on top of the cache. */
    suspend fun upload(
        source: UploadSource,
        name: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Result<Asset> {
        val api = gateway.api ?: return Result.failure(unpaired())
        return try {
            val asset = api.uploadAsset(source, name, onProgress)
            upsertAsset(asset)
            Result.success(asset)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            onFailure(e)
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Asks the gateway to stop a job and puts the returned row in the cache. A refusal is recorded
     * like any other failure and then rethrown, so the caller can say the job was not stopped.
     */
    suspend fun cancelJob(id: String) {
        val api = gateway.api ?: throw unpaired()
        try {
            upsertJob(api.cancelJob(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            onFailure(e)
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "The gateway request failed.") }
            throw e
        }
    }

    /**
     * Deletes an asset on the gateway and drops it from the cache. Like [cancelJob], a failure is
     * recorded and rethrown, and the asset stays listed, so the caller cannot report a deletion
     * that did not happen.
     */
    suspend fun deleteAsset(id: String) {
        val api = gateway.api ?: throw unpaired()
        try {
            api.deleteAsset(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            onFailure(e)
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "The gateway request failed.") }
            throw e
        }
        _state.update { it.copy(assets = it.assets.filterNot { asset -> asset.id == id }) }
    }

    /**
     * Re-reads one asset into the cache. Fire-and-forget: a failure only lands in [state], because
     * the callers launch it without waiting and have nothing to report on.
     */
    suspend fun refreshAsset(id: String) {
        val api = gateway.api ?: return
        run { upsertAsset(api.asset(id)) }
    }

    private suspend fun listen(api: GatewayApi) {
        try {
            api.events().collect { event ->
                when (event) {
                    is GatewayEvent.JobChanged -> upsertJob(event.job)
                    is GatewayEvent.AssetChanged -> upsertAsset(event.asset)
                    GatewayEvent.Connected -> hostScope?.launch { refresh() }
                    // The client reconnects on its own; keep what is on screen meanwhile.
                    is GatewayEvent.Disconnected -> Unit
                    GatewayEvent.Ping -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            onFailure(e)
        } catch (e: Exception) {
            // A dead stream is not a lost cache; the next Connected refetches.
        }
    }

    private suspend fun run(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            onFailure(e)
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "The gateway request failed.") }
        }
    }

    private fun onFailure(e: GatewayException) {
        if (e.isUnauthorized) {
            gateway.noteUnauthorized()
            return
        }
        _state.update { it.copy(error = e.message) }
        // A transport failure on a real call is evidence about the link; a local read failure is not.
        if (e.isTransport && e.code != GatewayException.SOURCE_UNREADABLE) gateway.noteUnreachable(e.message)
    }

    private fun upsertJob(job: Job) {
        _state.update { snapshot ->
            snapshot.copy(jobs = snapshot.jobs.upsert(job, { it.id }, { it.createdAt }))
        }
    }

    private fun upsertAsset(asset: Asset) {
        _state.update { snapshot ->
            snapshot.copy(assets = snapshot.assets.upsert(asset, { it.id }, { it.createdAt }))
        }
    }

    /** Must be called with [lock] held. */
    private fun unsubscribe() {
        listener?.cancel()
        listener = null
        subscribedApi = null
    }

    private fun unpaired(): GatewayException = GatewayException(
        code = UNPAIRED,
        message = "Pair a gateway or add an Open Design key first.",
        retryable = false,
        httpStatus = 409,
    )

    private fun <T> List<T>.upsert(item: T, id: (T) -> String, createdAt: (T) -> String?): List<T> {
        val key = id(item)
        val existingIndex = indexOfFirst { id(it) == key }
        if (existingIndex >= 0) {
            return toMutableList().also { it[existingIndex] = item }
        }
        val stamp = createdAt(item)
        val insertAt = when {
            isEmpty() -> 0
            stamp == null -> 0
            else -> {
                val older = indexOfFirst { existing -> createdAt(existing)?.let { it < stamp } == true }
                if (older >= 0) older else size
            }
        }
        val result = ArrayList<T>(size + 1)
        result.addAll(subList(0, insertAt))
        result.add(item)
        result.addAll(subList(insertAt, size))
        return result
    }

    /** ISO-8601 timestamps compare correctly as strings; entries without one keep their order last. */
    private fun <T> List<T>.newestFirst(createdAt: (T) -> String?): List<T> =
        sortedByDescending { createdAt(it).orEmpty() }

    private companion object {
        const val PAGE_SIZE = 100
        const val UNPAIRED = "not_paired"
    }
}
