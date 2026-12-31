package com.opdapk.core.connect.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.opdapk.core.connect.Phone
import com.opdapk.core.connect.R

/**
 * Stands for a sign-in that waits for the browser. Without it Android may stop the app in the
 * background, and with it the address the browser has to come back to. After about three minutes the
 * system ends a service like this one; the sign-in then goes on when the person returns to the app.
 */
class SignInService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
            ServiceCompat.startForeground(this, NOTICE, notice(), type)
        } catch (_: IllegalStateException) {
            // The person has left the app already, and Android no longer allows it.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()

    private fun notice(): Notification {
        val channel = NotificationChannel(CHANNEL, "Sign-in", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.connect_notification).setContentTitle("Waiting for your sign-in")
            .setContentText("Finish signing in in the browser").setContentIntent(open).setOngoing(true).setSilent(true).build()
    }

    companion object {
        private const val CHANNEL = "sign-in"
        private const val NOTICE = 4141
    }
}

/** The phone, seen from the screen [context] belongs to. */
class AndroidPhone(private val context: Context) : Phone {
    private val app = context.applicationContext

    /** A tab in the app's own task, so that coming back closes it. Nothing but https leaves the app this way. */
    override fun open(page: String): Boolean {
        val address = Uri.parse(page)
        if (address.scheme != "https" || address.host.isNullOrBlank() || address.userInfo != null) return false
        val intent = CustomTabsIntent.Builder().setShowTitle(true).build().intent.setData(address).addCategory(Intent.CATEGORY_BROWSABLE)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    override fun copy(text: String) =
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))

    override fun comeBack() {
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: RuntimeException) {
            // Some phones forbid it; the page in the browser says to go back.
        }
    }

    override fun stayAwake(on: Boolean) {
        val service = Intent(app, SignInService::class.java)
        try {
            // Allowed from a visible app, and it sets no deadline that ends the app when a sign-in is over at once.
            if (on) app.startService(service) else app.stopService(service)
        } catch (_: IllegalStateException) {
            // Android refuses it when the app is no longer in front; the sign-in goes on without it.
        }
    }
}
