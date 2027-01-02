package com.opdcode.own

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import com.opdcode.CoderApplication
import com.opdcode.run.Notices
import java.io.File

/** Hands a new version to Android, which always asks the person before it installs one. */
internal fun handOver(context: Context, app: File) {
    val installer = context.packageManager.packageInstaller
    val wanted = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(app.length())
        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
    }
    val id = installer.createSession(wanted)
    try {
        installer.openSession(id).use { session ->
            session.openWrite("app", 0, app.length()).use { out ->
                app.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val answer = Intent(context, InstallReceiver::class.java).setAction(InstallReceiver.ANSWER)
            // Android writes its answer into the intent, so it has to be a mutable one. It names its receiver, which is this app's own.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
        }
    } catch (e: Exception) {
        runCatching { installer.abandonSession(id) }
        throw e
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return Notices(context).updated()
        if (intent.action != ANSWER) return
        val own = (context.applicationContext as CoderApplication).graph.own
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (question == null) own.installEnded("Android did not ask for the install.") else context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // By now this process belongs to the old version and is about to end.
            PackageInstaller.STATUS_SUCCESS -> own.installEnded(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> own.installEnded("Not installed. The new version stays ready.")
            else -> own.installEnded("Android did not install it. ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}".trim())
        }
    }

    internal companion object {
        const val ANSWER = "com.opdcode.INSTALL_ANSWER"
    }
}
