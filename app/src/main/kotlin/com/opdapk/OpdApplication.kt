package com.opdapk

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.util.DebugLogger
import coil3.video.VideoFrameDecoder
import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.network.GatewayClient
import com.opdapk.core.network.cloud.AndroidMediaInspector
import com.opdapk.core.network.cloud.CloudEndpoints
import com.opdapk.core.network.cloud.CloudGateway
import com.opdapk.core.network.cloud.CloudStore
import com.opdapk.core.voice.Voice
import com.opdapk.work.GenerationService
import java.io.File
import okhttp3.Call
import okhttp3.OkHttpClient

class OpdApplication : Application() {

    /** One graph for the process: pairing, connection, live cache and settings all live here. */
    val graph: AppGraph by lazy {
        AppGraph(
            context = this,
            createApi = { endpoint, token -> GatewayClient(endpoint, token) },
            cloud = cloudConnection(),
        )
    }

    val voice: Voice? by lazy { Voice.on(this) }

    /**
     * Open Design Cloud without a gateway. The store is one per process, because a generation that
     * is still running keeps writing to it while another key is in use.
     */
    private fun cloudConnection(): CloudConnection {
        val endpoints = cloudEndpoints()
        val store = CloudStore(File(filesDir, "cloud"))
        val inspector = AndroidMediaInspector()
        return CloudConnection(endpoints.endpoint, store) { key, onKeyRejected ->
            CloudGateway(endpoints, store, key, inspector, onKeyRejected)
        }
    }

    /**
     * The real service, always, in a release build: `CLOUD_URL` is a constant empty string there. A
     * debug build made with `-PopdCloudUrl=` may use a pretend cloud, on loopback only.
     */
    private fun cloudEndpoints(): CloudEndpoints =
        if (BuildConfig.DEBUG && BuildConfig.CLOUD_URL.isNotEmpty()) {
            CloudEndpoints.loopback(BuildConfig.CLOUD_URL)
        } else {
            CloudEndpoints.Production
        }

    override fun onCreate() {
        super.onCreate()
        GenerationService.startWhileWorking(this, graph.ownWork)
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components {
                    // Thumbnails travel the same pinned, redirect-free client as every API call. Coil
                    // asks for its call factory once, so the client is looked up per call: a new
                    // pairing brings a new pin.
                    val unpaired by lazy { OkHttpClient() }
                    val calls = Call.Factory { request -> (graph.currentClient ?: unpaired).newCall(request) }
                    add(OkHttpNetworkFetcherFactory(callFactory = { calls }))
                    add(VideoFrameDecoder.Factory())
                }
                .crossfade(true)
                // Debug builds log every image fetch and its failure reason; release builds stay silent.
                .apply { if (BuildConfig.DEBUG) logger(DebugLogger()) }
                .build()
        }
    }
}
