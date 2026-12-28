package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import opd.phone.Pickers

/** Something the person does outside the app. [start] is called, and answers, on the main thread. */
abstract class ActivityResultContract<I, O> {
    internal abstract fun start(input: I, done: (O) -> Unit)
}

object ActivityResultContracts {
    class OpenDocument : ActivityResultContract<Array<String>, Uri?>() {
        override fun start(input: Array<String>, done: (Uri?) -> Unit) = Pickers.file(input.toList(), many = false) { done(it.firstOrNull()) }
    }

    class OpenMultipleDocuments : ActivityResultContract<Array<String>, List<Uri>>() {
        override fun start(input: Array<String>, done: (List<Uri>) -> Unit) = Pickers.file(input.toList(), many = true, done)
    }

    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        override fun start(input: PickVisualMediaRequest, done: (Uri?) -> Unit) = Pickers.photos(input.kind, 1) { done(it.firstOrNull()) }

        enum class VisualMediaType { Images, Videos, Both }

        companion object {
            val ImageOnly = VisualMediaType.Images
            val VideoOnly = VisualMediaType.Videos
            val ImageAndVideo = VisualMediaType.Both
        }
    }

    class PickMultipleVisualMedia(private val most: Int = 20) : ActivityResultContract<PickVisualMediaRequest, List<Uri>>() {
        override fun start(input: PickVisualMediaRequest, done: (List<Uri>) -> Unit) = Pickers.photos(input.kind, most, done)
    }

    class RequestPermission : ActivityResultContract<String, Boolean>() {
        override fun start(input: String, done: (Boolean) -> Unit) = opd.phone.askFor(input, done)
    }
}
