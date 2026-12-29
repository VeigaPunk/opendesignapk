package android.content

import android.content.pm.PackageManager
import android.net.Uri
import java.io.File

class ActivityNotFoundException(message: String? = null) : RuntimeException(message)

class ComponentName(val packageName: String, val className: String)

class ClipData private constructor(val uri: Uri) {
    companion object {
        fun newRawUri(@Suppress("UNUSED_PARAMETER") label: String, uri: Uri) = ClipData(uri)
    }
}

/** What an app asks the system to do: show an address, or hand a file to another app. */
class Intent(val action: String? = null, var data: Uri? = null) {
    constructor(other: Intent) : this(other.action, other.data) {
        type = other.type
        extras += other.extras
    }

    var type: String? = null
    var clipData: ClipData? = null
    internal val extras = mutableMapOf<String, Any>()

    fun putExtra(name: String, value: Any) = apply { extras[name] = value }
    fun addFlags(@Suppress("UNUSED_PARAMETER") flags: Int) = this
    fun addCategory(@Suppress("UNUSED_PARAMETER") name: String) = this
    fun setPackage(@Suppress("UNUSED_PARAMETER") name: String?) = this

    companion object {
        const val ACTION_VIEW = "view"
        const val ACTION_SEND = "send"
        private const val ACTION_CHOOSER = "chooser"
        const val CATEGORY_BROWSABLE = "browsable"
        const val EXTRA_STREAM = "stream"
        const val EXTRA_TITLE = "title"
        const val EXTRA_EXCLUDE_COMPONENTS = "exclude"
        const val FLAG_GRANT_READ_URI_PERMISSION = 1
        const val FLAG_ACTIVITY_NEW_TASK = 2

        fun createChooser(target: Intent, title: String) = Intent(ACTION_CHOOSER).putExtra(EXTRA_TITLE, title).putExtra("target", target)
    }

    internal fun start() {
        when (action) {
            ACTION_VIEW -> if (!opd.phone.openUrl(data.toString())) throw ActivityNotFoundException(data.toString())
            ACTION_CHOOSER -> (extras["target"] as Intent).start()
            ACTION_SEND -> {
                val file = File((extras[EXTRA_STREAM] as Uri).path ?: throw ActivityNotFoundException())
                opd.phone.onMain { opd.phone.Pickers.share(file) }
            }
            else -> throw ActivityNotFoundException(action)
        }
    }
}
