package com.opdcode.engine.net

import com.opdcode.engine.provider.HostRule
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** Thrown before any byte of a key is written to an address that is not allowed to have it. */
class BlockedAddressException(message: String) : IOException(message)

/**
 * The client every provider call uses. Redirects are never followed: OkHttp would drop the
 * Authorization header on another host, but not `x-api-key` or `x-goog-api-key`.
 */
fun providerHttpClient(readTimeoutSeconds: Long = 300): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .connectTimeout(20, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    // A reasoning model can be silent for minutes before its first word.
    .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
    .addInterceptor(CleartextGuard)
    .addNetworkInterceptor(PrivateAddressGuard)
    .build()

/** Refuses `http://` to a public name before a connection is opened. */
private object CleartextGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!url.isHttps && !HostRule.isPrivateHost(url.host)) {
            throw BlockedAddressException("Plain http:// works only on your own network. Use https:// for ${url.host}.")
        }
        return chain.proceed(chain.request())
    }
}

/**
 * A local-looking name can still resolve to a public server, for example through a hostile Wi-Fi. This
 * runs once the connection exists and before the request headers are written.
 */
private object PrivateAddressGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.isHttps) {
            val address = chain.connection()?.route()?.socketAddress?.address
            if (address == null || !HostRule.isPrivateAddress(address)) {
                throw BlockedAddressException("${request.url.host} led to an address outside your own network, so the key was not sent.")
            }
        }
        return chain.proceed(request)
    }
}
