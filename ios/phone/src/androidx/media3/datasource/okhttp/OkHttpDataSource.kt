package androidx.media3.datasource.okhttp

import okhttp3.OkHttpClient

object OkHttpDataSource {
    class Factory(internal val client: OkHttpClient) {
        internal var headers = emptyMap<String, String>()
        fun setDefaultRequestProperties(value: Map<String, String>) = apply { headers = value }
    }
}
