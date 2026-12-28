package opd.phone

import android.Manifest
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.requestAccessForMediaType
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

internal fun askFor(permission: String, done: (Boolean) -> Unit) = when (permission) {
    Manifest.permission.POST_NOTIFICATIONS ->
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { fine, _ -> onMain { done(fine) } }
    Manifest.permission.CAMERA -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { fine -> onMain { done(fine) } }
    else -> done(false)
}

/** Notifications of the app itself. Without the person's yes iOS drops them. */
object NoticeBoard {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private var delegate: Delegate? = null

    /** [onTap] gets the id of the notice that was tapped. Call before the app has finished starting. */
    fun listen(onTap: (String) -> Unit) {
        delegate = Delegate(onTap).also { center.delegate = it }
    }

    fun show(id: String, title: String, text: String) {
        val content = UNMutableNotificationContent()
        content.setTitle(title)
        content.setBody(text)
        content.setSound(UNNotificationSound.defaultSound)
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, null), null)
    }

    fun clear(id: String) = center.removeDeliveredNotificationsWithIdentifiers(listOf(id))

    private class Delegate(private val onTap: (String) -> Unit) : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse, withCompletionHandler: () -> Unit) {
            onTap(didReceiveNotificationResponse.notification.request.identifier)
            withCompletionHandler()
        }

        override fun userNotificationCenter(center: UNUserNotificationCenter, willPresentNotification: UNNotification, withCompletionHandler: (UNNotificationPresentationOptions) -> Unit) =
            withCompletionHandler(0u)
    }
}

/**
 * Keeps work going: the screen stays on while the app is open, and iOS lets it run for about half a
 * minute after the person has left. [onTimeUp] is the last moment to save.
 */
class Awake(private val onTimeUp: () -> Unit) {
    private var task: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
    private var on = false

    fun start() = onMain {
        if (on) return@onMain
        on = true
        UIApplication.sharedApplication.idleTimerDisabled = true
        task = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler {
            onTimeUp()
            // The work stops at its next step; what it has to write is small.
            opd.jvm.Thread.sleep(500)
            end()
        }
    }

    fun stop() = onMain { end() }

    private fun end() {
        on = false
        UIApplication.sharedApplication.idleTimerDisabled = false
        if (task != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }
}
