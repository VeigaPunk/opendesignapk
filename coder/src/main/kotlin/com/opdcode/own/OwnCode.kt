package com.opdcode.own

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdcode.AppGraph
import com.opdcode.BuildConfig
import com.opdcode.data.JsonFile
import com.opdcode.data.Project
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ExtraTools
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable

/** A new version of this app that is signed and waits for the person. */
@Serializable
data class ReadyUpdate(val version: String, val what: String, val link: String)

/** How the app changes itself: its source as a project, a build on GitHub, a signature made here, and Android's installer. */
class OwnCode(private val context: Context, private val graph: AppGraph) {
    private val folder = File(context.filesDir, "own")
    private val app = File(folder, "update.apk")
    private val note = JsonFile(File(folder, "update.json"), ReadyUpdate.serializer().nullable) { null }
    private val waiting = MutableStateFlow<ReadyUpdate?>(null)
    private val installing = MutableStateFlow(false)
    private val one = Mutex()

    val key = SigningKey(context)
    val build = OwnBuild(graph.connections.github, graph.cloud, graph.projects, graph.cache)

    /** The version that can be installed now. */
    val ready: StateFlow<ReadyUpdate?> = waiting.asStateFlow()
    val busy: StateFlow<Boolean> = installing.asStateFlow()

    /** Where the last install ended, for the screen to say once. */
    val message = MutableStateFlow<String?>(null)

    init {
        graph.scope.launch(Dispatchers.IO) {
            val stored = note.read()
            if (stored != null && stored.version != BuildConfig.VERSION_NAME && app.isFile) waiting.value = stored else folder.deleteRecursively()
        }
    }

    suspend fun connected(): Boolean = graph.connections.load().account(Service.GITHUB) != null

    /** The tools for a chat in [project]: to build the app in its own source, and to get there from anywhere else. */
    fun tools(project: Project, asker: Asker): ExtraTools = OwnTools(project, graph, this, asker)

    /** Signs the finished [built] app and keeps it until the person installs it. Returns its version. */
    internal suspend fun keep(built: File, what: String, link: String): String = one.withLock {
        withContext(Dispatchers.IO) {
            val pair = key.load() ?: throw UpdateRefused(NO_KEY)
            val signed = File(folder, "signed.apk").apply { parentFile?.mkdirs() }
            try {
                try {
                    Signing.sign(built, signed, pair)
                } catch (e: GeneralSecurityException) {
                    throw UpdateRefused("The app could not be signed: ${e.message}")
                }
                val version = check(signed)
                waiting.value = null
                if (!signed.renameTo(app)) throw IOException("The new version could not be kept.")
                ReadyUpdate(version, what, link).also {
                    note.write(it)
                    waiting.value = it
                }.version
            } finally {
                signed.delete()
            }
        }
    }

    /** What Android would only say after the person has agreed. Returns the version. */
    private fun check(file: File): String {
        val manager = context.packageManager
        val new = manager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: throw UpdateRefused("Android cannot read the app that was built.")
        val now = manager.getPackageInfo(context.packageName, 0)
        if (new.packageName != context.packageName) throw UpdateRefused("The app that was built is called ${new.packageName}, so it would not update this one. Put the application ID back to ${context.packageName}.")
        if (new.longVersionCode < now.longVersionCode) throw UpdateRefused("The installed app is newer than this source. Start again from the newest source in Settings, Change this app.")
        if ((new.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE != 0) throw UpdateRefused("The app that was built is debuggable, which would open its keys to others.")
        if (new.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()?.let(::fingerprint) != key.installed) throw UpdateRefused("The signature does not match the installed app.")
        return new.versionName.orEmpty()
    }

    /** Opens Android's own question whether to install. */
    fun install() {
        if (graph.runs.active.value.isNotEmpty()) {
            message.value = "A model is still working. Install when it is done, because that restarts the app."
            return
        }
        if (waiting.value == null || !installing.compareAndSet(expect = false, update = true)) return
        graph.scope.launch(Dispatchers.IO) {
            try {
                one.withLock { handOver(context, app) }
            } catch (e: IOException) {
                installEnded("The new version could not be handed to Android: ${e.message}")
            } catch (e: RuntimeException) {
                Log.w("OwnCode", "Install failed", e)
                installEnded("Android did not take the new version: ${e.message}")
            }
        }
    }

    internal fun installEnded(problem: String?) {
        installing.value = false
        message.value = problem
    }

    /** The person came back without an answer, for instance from the page that allows installs. */
    fun lookAgain() {
        installing.value = false
    }

    fun discard() {
        waiting.value = null
        graph.scope.launch(Dispatchers.IO) { one.withLock { folder.deleteRecursively() } }
    }

    companion object {
        const val NO_KEY = "This phone has no signing key for the app yet. The person adds it once under Settings, Change this app."
    }
}

/** Why a version that was built cannot become an update. */
class UpdateRefused(override val message: String) : Exception(message)
