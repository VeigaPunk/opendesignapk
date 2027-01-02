package com.opdapk.core.connect.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.opdapk.core.connect.R

/** Stands for transfers the person started, so that a long upload goes on with the screen off or another app in front. */
class TransferService : Service() {
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opd:transfer").apply { setReferenceCounted(false) } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTICE, notice(intent?.getStringExtra(WHAT).orEmpty()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            awake.acquire(LONGEST_MILLIS)
        } catch (_: IllegalStateException) {
            // The person has left the app already, and Android no longer allows it.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    private fun notice(what: String): Notification {
        val channel = NotificationChannel(CHANNEL, "Uploads and downloads", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.connect_notification).setContentTitle(what).setContentText("You can use other apps meanwhile.")
            .setContentIntent(open).setOngoing(true).setSilent(true).build()
    }

    companion object {
        private const val CHANNEL = "transfers"
        private const val NOTICE = 4142
        private const val WHAT = "what"

        /** As long as Android lets a service like this one run in a day. */
        private const val LONGEST_MILLIS = 6 * 3_600_000L

        /** Runs the service while there is something to say about [what]. */
        fun show(context: Context, what: String?) {
            val app = context.applicationContext
            val service = Intent(app, TransferService::class.java)
            try {
                if (what == null) app.stopService(service) else app.startService(service.putExtra(WHAT, what))
            } catch (_: IllegalStateException) {
                // Not allowed from the background; the transfer goes on for as long as Android leaves the app alone.
            }
        }
    }
}
