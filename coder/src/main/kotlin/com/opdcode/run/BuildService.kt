package com.opdcode.run

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.opdcode.CoderApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/**
 * Tells Android that a model is still working for the person, so the connection is not cut when they
 * look at another app. The work itself lives in [RunManager]; this service only stands for it.
 *
 * The type is `dataSync`: a transfer over the network that the person started, sees in a notification
 * and can stop there. `shortService` ends after three minutes, which one long answer can take, and
 * `specialUse` is for cases no other type covers. Android 15 and later allow `dataSync` six hours a
 * day in the background; [onTimeout] then pauses the work in a state it can go on from.
 */
class BuildService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val runs get() = (application as CoderApplication).graph.runs

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        val notices = Notices(this)
        // Has to happen for every start, also when the work is already over again.
        try {
            ServiceCompat.startForeground(this, Notices.WORKING_ID, notices.working(runs.active.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: IllegalStateException) {
            // The person left the app before the service was created, and Android no longer allows it.
            stopSelf()
            return
        }
        scope.launch {
            runs.active.collect { if (it.isEmpty()) stopSelf() }
        }
        scope.launch {
            // The system drops updates that come faster than a few a second.
            runs.active.sample(700).distinctUntilChanged().collect {
                if (it.isNotEmpty()) notices.update(it)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) runs.stopAll()
        if (runs.active.value.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        runs.pauseForTimeLimit()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.opdcode.STOP"
    }
}
