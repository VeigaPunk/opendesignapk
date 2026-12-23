package com.opdapk.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.opdapk.MainActivity
import com.opdapk.OpdApplication
import com.opdapk.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Tells Android that this phone is waiting for a generation it started itself, so the connection is
 * not cut when the person looks at another app. The work lives in the cloud client; this service
 * only stands for it. With a gateway it never runs: the gateway finishes the work on its own.
 *
 * When Android ends it (six hours a day at most from Android 15 on) nothing is lost. The task runs at
 * the provider, and the app goes on watching it the next time it is opened.
 */
class GenerationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Has to happen for every start, also when the work is already over again.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        scope.launch {
            (application as OpdApplication).graph.ownWork.collect { count -> if (count == 0) stopSelf() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, "Generations in progress", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_open_design_mark)
            .setContentTitle("Waiting for Open Design")
            .setContentText("Your result is saved as soon as it is ready.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL = "generations"
        private const val TAG = "GenerationService"
        private val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /** Runs the service whenever [work], the number of generations the phone waits for, is above zero. */
        fun startWhileWorking(context: Context, work: Flow<Int>) {
            val app = context.applicationContext
            watcher.launch {
                work.map { it > 0 }.distinctUntilChanged().collect { working -> if (working) start(app) }
            }
        }

        private fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, GenerationService::class.java))
            } catch (e: IllegalStateException) {
                // Android does not allow a start from the background. The work goes on while the app
                // is open, and what is unfinished is picked up again at the next start.
                Log.w(TAG, "The generation service could not start: ${e.javaClass.simpleName}")
            }
        }
    }
}
