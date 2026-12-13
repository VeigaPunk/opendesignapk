package com.opdapk.feature.studio.state

import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.flow.StateFlow

/** What Studio needs from the app graph; an interface so the screen logic runs without a device. */
interface StudioEnvironment {
    /** The paired gateway's client, or null while no gateway is paired. One instance per gateway. */
    val api: GatewayApi?
    val connection: StateFlow<ConnectionSnapshot>
    val jobs: StateFlow<JobsState>

    /** Asks the gateway to stop waiting for a job; throws when the request is not accepted. */
    suspend fun cancelJob(id: String)
}

/** The production environment: every flow already lives in [AppGraph]. */
internal class GraphStudioEnvironment(private val graph: AppGraph) : StudioEnvironment {
    override val api: GatewayApi? get() = graph.gateway.api
    override val connection: StateFlow<ConnectionSnapshot> get() = graph.gateway.state
    override val jobs: StateFlow<JobsState> get() = graph.jobs.state
    override suspend fun cancelJob(id: String) = graph.jobs.cancelJob(id)
}
