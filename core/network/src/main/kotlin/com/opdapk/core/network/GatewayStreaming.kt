package com.opdapk.core.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The gateway's pinned, redirect-free client without a whole-call deadline.
 *
 * The ordinary client gives a call 120 seconds, which is right for a JSON answer and wrong for a
 * live run, a long video stream or a multi-gigabyte download. The read timeout stays: it applies
 * to one socket read, so a stream that keeps delivering never trips it while a stalled one still
 * fails.
 */
fun GatewayApi.streamingClient(): OkHttpClient = httpClient().newBuilder()
    .callTimeout(0, TimeUnit.MILLISECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()
