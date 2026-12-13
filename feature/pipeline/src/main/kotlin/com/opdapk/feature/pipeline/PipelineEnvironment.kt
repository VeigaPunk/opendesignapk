package com.opdapk.feature.pipeline

import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.flow.StateFlow

/** What the pipeline needs from the app graph; an interface so the screen logic runs without a device. */
interface PipelineEnvironment {
    /** The paired gateway's client, or null while no gateway is paired. One instance per gateway. */
    val api: GatewayApi?
    val connection: StateFlow<ConnectionSnapshot>
    val jobs: StateFlow<JobsState>
    suspend fun refreshJobs()
    suspend fun refreshAsset(id: String)
}

/** The production environment: every flow already lives in [AppGraph]. */
internal class GraphPipelineEnvironment(private val graph: AppGraph) : PipelineEnvironment {
    override val api: GatewayApi? get() = graph.gateway.api
    override val connection: StateFlow<ConnectionSnapshot> get() = graph.gateway.state
    override val jobs: StateFlow<JobsState> get() = graph.jobs.state
    override suspend fun refreshJobs() = graph.jobs.refresh()
    override suspend fun refreshAsset(id: String) = graph.jobs.refreshAsset(id)
}
