package com.opdcode.run

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.opdcode.BuildConfig
import com.opdcode.MainActivity
import com.opdcode.R

/** The app's notifications: one quiet one while it works, and one when it needs the person again. */
class Notices(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(WORKING, "Work in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a model works on a project"
                setShowBadge(false)
            },
        )
        system.createNotificationChannel(
            NotificationChannel(RESULTS, "Finished and questions", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a project is ready, has a question or stopped"
            },
        )
    }

    fun working(runs: List<ActiveRun>): Notification {
        val only = runs.singleOrNull()
        val stop = PendingIntent.getService(
            context, 1, Intent(context, BuildService::class.java).setAction(BuildService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, WORKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(only?.name ?: if (runs.isEmpty()) "Finishing" else "${runs.size} projects")
            .setContentText(only?.doing ?: runs.joinToString { it.name })
            .setContentIntent(open(only?.projectId))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** Replaces the progress line. Android shows the service's first notice even without the permission. */
    fun update(runs: List<ActiveRun>) = show(null, WORKING_ID, working(runs))

    fun question(projectId: String, name: String) = result(projectId, name, "Has a question for you")

    fun finished(projectId: String, name: String, pause: Pause?) = result(projectId, name, pause?.title ?: "Ready to look at")

    /** After an update of the app, which closes it. */
    fun updated() = show(
        null, UPDATED_ID,
        NotificationCompat.Builder(context, RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("OPD Code is updated")
            .setContentText("Version ${BuildConfig.VERSION_NAME} is installed")
            .setContentIntent(open(null))
            .setAutoCancel(true)
            .build(),
    )

    fun clear(projectId: String) = manager.cancel(projectId, RESULT_ID)

    private fun result(projectId: String, name: String, text: String) = show(
        projectId, RESULT_ID,
        NotificationCompat.Builder(context, RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setContentText(text)
            .setContentIntent(open(projectId))
            .setAutoCancel(true)
            .build(),
    )

    private fun show(tag: String?, id: Int, notification: Notification) {
        val allowed = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (allowed) manager.notify(tag, id, notification)
    }

    private fun open(projectId: String?): PendingIntent = PendingIntent.getActivity(
        context, projectId.hashCode(),
        Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_PROJECT, projectId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val WORKING_ID = 1
        private const val RESULT_ID = 2
        private const val UPDATED_ID = 3
        private const val WORKING = "working"
        private const val RESULTS = "results"
    }
}
