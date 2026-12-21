package com.opdapk.core.network

import okhttp3.Response

/** Reads the whole body and fails with [GatewayException.PAYLOAD_TOO_LARGE] beyond [cap] bytes. */
internal fun Response.readCapped(cap: Long): ByteArray {
    val source = body.source()
    if (body.contentLength() > cap || source.request(cap + 1)) {
        throw GatewayException.transport(
            GatewayException.PAYLOAD_TOO_LARGE,
            "The gateway's answer is larger than this app can load.",
            retryable = false,
        )
    }
    return source.readByteArray()
}

/** Reads at most [cap] bytes, for an error body that may be absurdly large. */
internal fun Response.readPrefix(cap: Long): ByteArray {
    val source = body.source()
    source.request(cap)
    return source.buffer.readByteArray(minOf(cap, source.buffer.size))
}
