package com.opdapk

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.util.DebugLogger
import coil3.video.VideoFrameDecoder
import com.opdapk.core.data.AppGraph
import com.opdapk.core.network.GatewayClient
import okhttp3.Call
import okhttp3.OkHttpClient

class OpdApplication : Application() {

    /** One graph for the process: pairing, connection, live cache and settings all live here. */
    val graph: AppGraph by lazy {
        AppGraph(this) { endpoint, token -> GatewayClient(endpoint, token) }
    }

    override fun onCreate() {
        super.onCreate()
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
