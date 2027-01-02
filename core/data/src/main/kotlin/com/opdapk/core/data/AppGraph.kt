package com.opdapk.core.data

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.Sealer
import com.opdapk.core.connect.SignInDesk
import com.opdapk.core.connect.Transfers
import com.opdapk.core.connect.android.GhCli
import com.opdapk.core.connect.android.TransferService
import com.opdapk.core.connect.android.builtInClients
import com.opdapk.core.connect.serviceClient
import com.opdapk.core.data.connect.AssetCourier
import com.opdapk.core.data.chat.ChatDesk
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.jobs.JobsRepository
import com.opdapk.core.data.pairing.DataStorePairingStore
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.data.settings.SettingsRepository
import com.opdapk.core.data.token.KeystoreTokenCipher
import com.opdapk.core.data.token.TokenCipher
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayEndpoint
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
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
    serviceHttp: OkHttpClient = serviceClient(),
    /** Hides the sign-ins of other services on the disk. */
    sealer: Sealer = KeystoreTokenCipher("opdapk.connections").sealer(),
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings: SettingsRepository = SettingsRepository(context)

    val pairing: PairingStore = DataStorePairingStore(context, KeystoreTokenCipher())

    val gateway: GatewayRepository = GatewayRepository(pairing, createApi, scope, cloud = cloud)

    val jobs: JobsRepository = JobsRepository(gateway)

    /** The chats that belong to no project. */
    val chats: ChatDesk = ChatDesk(gateway, File(context.filesDir, "chats.json"), scope)

    /** GitHub, Google Drive and the platforms to publish on, each with the person's own sign-in. */
    val connections: Connections = Connections(
        "OPD Studio", File(context.filesDir, "connections"), sealer, GhCli.find(context), builtInClients(), serviceHttp,
    )
    val signIn: SignInDesk = SignInDesk(connections, scope)
    val transfers: Transfers = Transfers(scope) { what -> TransferService.show(context, what) }
    val courier: AssetCourier = AssetCourier(connections, transfers, context.cacheDir) { source -> jobs.upload(source) }

    /** How many generations this phone is watching itself, under any saved key. */
    val ownWork: Flow<Int> = gateway.ownWork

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

private fun TokenCipher.sealer() = object : Sealer {
    override fun seal(plain: String): String = encrypt(plain)
    override fun open(sealed: String): String? = decrypt(sealed)
}
