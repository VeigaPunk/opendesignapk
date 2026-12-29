package androidx.media3.exoplayer.source

import android.content.Context
import androidx.media3.datasource.okhttp.OkHttpDataSource

interface MediaSource {
    abstract class Factory {
        internal abstract val from: OkHttpDataSource.Factory
    }
}

object ProgressiveMediaSource {
    class Factory(override val from: OkHttpDataSource.Factory) : MediaSource.Factory()
}

class DefaultMediaSourceFactory(@Suppress("UNUSED_PARAMETER") context: Context) : MediaSource.Factory() {
    private var source: OkHttpDataSource.Factory? = null
    override val from get() = checkNotNull(source) { "no data source" }
    fun setDataSourceFactory(value: OkHttpDataSource.Factory) = apply { source = value }
}
