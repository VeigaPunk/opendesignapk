package android.content.pm

import android.content.Intent
import android.net.Uri
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo

class ActivityInfo(val packageName: String, val name: String)
class ResolveInfo(val activityInfo: ActivityInfo?)

/** iOS tells an app nothing about the others, except whether one answers to a scheme it asked for beforehand. */
class PackageManager internal constructor() {
    fun hasSystemFeature(name: String): Boolean = name == FEATURE_CAMERA_ANY && AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) != null

    /** The share sheet takes every file; what is in it only the person sees. */
    fun queryIntentActivities(@Suppress("UNUSED_PARAMETER") intent: Intent, @Suppress("UNUSED_PARAMETER") flags: Int): List<ResolveInfo> = listOf(ResolveInfo(ActivityInfo("the share sheet", "")))

    fun getLaunchIntentForPackage(name: String): Intent? {
        val address = "${name.substringAfterLast('.')}://"
        return if (opd.phone.canOpen(address)) Intent(Intent.ACTION_VIEW, Uri.parse(address)) else null
    }

    companion object {
        const val FEATURE_CAMERA_ANY = "camera"
        const val MATCH_DEFAULT_ONLY = 0
    }
}
