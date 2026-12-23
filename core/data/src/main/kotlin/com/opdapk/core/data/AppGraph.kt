package com.opdapk.core.data

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.jobs.JobsRepository
import com.opdapk.core.data.pairing.DataStorePairingStore
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.data.settings.SettingsRepository
import com.opdapk.core.data.token.KeystoreTokenCipher
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Process-wide composition root for the data layer.
 *
 * The API factory is a constructor parameter because `:core:data` compiles against [GatewayApi]
 * only; `:app` passes the pinned production client. Construction is cheap and safe to repeat (the
 * DataStore files are singletons per process), but the app keeps one instance for the process and
 * calls [close] when the UI tree goes away for good (for example, in a test).
 */
class AppGraph(
    context: Context,
    createApi: (GatewayEndpoint, () -> String?) -> GatewayApi,
    cloud: CloudConnection? = null,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings: SettingsRepository = SettingsRepository(context)

    val pairing: PairingStore = DataStorePairingStore(context, KeystoreTokenCipher())

    val gateway: GatewayRepository = GatewayRepository(pairing, createApi, scope, cloud = cloud)

    val jobs: JobsRepository = JobsRepository(gateway)

    /**
     * How many generations this phone is watching itself. Always 0 with a gateway, which finishes
     * its work whether or not the phone is there, and while the key is refused, when nothing moves.
     */
    val ownWork: Flow<Int> = combine(gateway.state, jobs.state) { connection, live ->
        val watching = connection.isCloud && connection.state != ConnectionState.UNAUTHORIZED
        if (watching) live.jobs.count { it.status.isActive } else 0
    }.distinctUntilChanged()

    init {
        jobs.start(scope)
        // The pairing watch owns the first check: an unpaired store is already UNPAIRED, and a
        // stored pairing triggers one refresh as soon as its token is readable.
    }

    /**
     * The pinned client of the current pairing, for streaming consumers (thumbnails, video) that
     * must not open a second, unpinned connection. Null until a gateway is paired.
     */
    val currentClient: OkHttpClient?
        get() = gateway.api?.httpClient()

    /** Stops the event stream and the startup refresh, then cancels the process scope. */
    fun close() {
        jobs.stop()
        gateway.close()
        scope.cancel()
    }
}

/**
 * The graph for the composable tree. Provided once in `:app`; every feature reads it instead of
 * wiring its own client, so pairing, events and settings are shared.
 */
val LocalAppGraph = staticCompositionLocalOf<AppGraph> {
    error("AppGraph is not provided above this composable")
}
