package com.opdapk.nav

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.Asset
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Uploads media shared from another app into the library. The work belongs to the activity's view
 * model, not to the screen, so a rotation mid-share neither aborts the remaining files nor loses the
 * summary: [messages] holds it until the recreated screen collects it.
 *
 * [open] turns a shared uri into a source and throws when it cannot be read (a revoked grant, a
 * provider that went away); [upload] reports the gateway's answer.
 */
internal class SharedMediaViewModel(
    private val open: (Uri) -> UploadSource,
    private val upload: suspend (UploadSource) -> Result<Asset>,
) : ViewModel() {

    private val summaries = Channel<String>(Channel.BUFFERED)

    /** One summary per share, every item reported, including the ones that failed. */
    val messages: Flow<String> = summaries.receiveAsFlow()

    fun share(uris: List<Uri>) {
        viewModelScope.launch { summaries.send(uploadAll(uris)) }
    }

    private suspend fun uploadAll(uris: List<Uri>): String {
        var uploaded = 0
        var failed = 0
        var lastError: String? = null
        for (uri in uris) {
            val source = try {
                open(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (source == null) {
                failed++
                lastError = UNREADABLE
                continue
            }
            upload(source).fold(
                onSuccess = { uploaded++ },
                onFailure = { error ->
                    failed++
                    lastError = error.message
                },
            )
        }
        return when {
            uploaded == 0 && failed == 0 -> "Nothing was shared."
            uploaded == 0 -> lastError ?: "Nothing was uploaded."
            failed == 0 -> if (uploaded == 1) "1 file added to Library" else "$uploaded files added to Library"
            // A mixed share keeps the reason: "1 added · 1 failed" alone never says why one failed.
            else -> buildString {
                append(uploaded).append(" added to Library · ").append(failed).append(" failed")
                lastError?.let { append(": ").append(it) }
            }
        }
    }

    private companion object {
        const val UNREADABLE = "That file could not be read."
    }
}
