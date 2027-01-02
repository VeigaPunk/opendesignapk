package com.opdapk.core.data.connect

import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.DriveFile
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Outcome
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.PushTarget
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.Transfers
import com.opdapk.core.connect.Upload
import com.opdapk.core.connect.publish.Draft
import com.opdapk.core.model.Asset
import com.opdapk.core.network.FileUploadSource
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import com.opdapk.core.network.streamingClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Carries files between the Library and the connected services: posts, copies in Drive and in a
 * repository, and files from Drive. The services see this phone only; a gateway has no part in it.
 */
class AssetCourier(
    private val connections: Connections,
    private val transfers: Transfers,
    private val cache: File,
    /** Puts a file into the Library, wherever that is at the moment. */
    private val store: suspend (UploadSource) -> Result<Asset>,
) {
    private val copying = Mutex()
    private val using = HashMap<String, Int>()

    /** What was typed for an asset, by its id, so that leaving the form loses nothing while the app runs. */
    val drafts = ConcurrentHashMap<String, Draft>()

    /** Where the last file went on GitHub, as a start for the next one. */
    @Volatile
    var lastTarget: PushTarget? = null
        private set

    /**
     * Posts [asset] to [service]. A try after a failure continues where the last one stopped. What a model
     * made goes out with its label, and only after the person has said that they know.
     */
    fun publish(api: GatewayApi, asset: Asset, service: Service, draft: Draft) = transfers.start(publishing(asset.id, service), "Publishing to ${service.label}") { progress ->
        if (asset.requiresDisclosure && !draft.disclosed) throw unacknowledged()
        val words = if (asset.requiresDisclosure) draft.copy(synthetic = true) else draft
        withCopy(api, asset) { file ->
            val sent = connections.publisher.send(service, asset.id, words.post(service, media(asset, file)), progress)
            Outcome(if (sent.draft) "Waiting as a draft on ${service.label}." else "Published on ${service.label}.", sent.link)
        }
    }

    /** A copy only the person can see until they share it, so it needs no more than a download does. */
    fun saveToDrive(api: GatewayApi, asset: Asset) = transfers.start(saving(asset.id, Service.DRIVE), "Saving to Google Drive") { progress ->
        withCopy(api, asset) { file ->
            val saved = connections.drive.save(media(asset, file), connections.drive.folder(connections.appName), progress = progress)
            Outcome("Saved to the folder ${connections.appName} in your Drive.", saved.link)
        }
    }

    /**
     * Commits [asset] as [path]. What is there under that name is replaced only with [overwrite]. Others may
     * see the repository, so what a model made needs [acknowledged], and the commit says it.
     */
    fun saveToGitHub(api: GatewayApi, asset: Asset, repository: String, branch: String, path: String, overwrite: Boolean, acknowledged: Boolean) =
        transfers.start(saving(asset.id, Service.GITHUB), "Saving to GitHub") {
            if (asset.requiresDisclosure && !acknowledged) throw unacknowledged()
            withCopy(api, asset) { file ->
                val github = connections.github
                val there = github.repository(repository)
                if (!there.canPush) throw ServiceException(Problem.FORBIDDEN, "You may look at ${there.name}, but not change it.")
                val target = PushTarget(there.name, branch.ifBlank { there.branch })
                val pushed = github.push(target, there.branch, "Add ${path.substringAfterLast('/')}" + if (asset.requiresDisclosure) "\n\nMade with AI." else "", listOf(Upload(path, file)), overwrite)
                lastTarget = target
                Outcome(if (pushed.changed == 0) "$path was up to date in ${there.name}." else "Saved as $path in ${there.name}.", pushed.link)
            }
        }

    /** Brings a picture, video or sound from Drive into the Library. */
    fun bringIn(from: DriveFile) = transfers.start(BRINGING_IN, "Getting ${from.name}") { progress ->
        withContext(Dispatchers.IO) {
            val folder = File(cache, "connect/${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val file = File(folder, "file")
                val size = from.size ?: 0
                val name = connections.drive.download(from, file, LONGEST) { done -> if (size > 0) progress((done.toDouble() / size).toFloat().coerceIn(0f, 1f)) }
                val asset = store(FileUploadSource(file, name, from.mime)).getOrElse { throw ServiceException(Problem.FAILED, it.message ?: "The Library did not take the file.") }
                Outcome("${asset.name.ifBlank { name }} is in the Library.", opens = asset.id)
            } finally {
                folder.deleteRecursively()
            }
        }
    }

    private fun unacknowledged() = ServiceException(Problem.INVALID, "Confirm first that this was made with AI.")

    /** What is known about [asset] before its file is on this phone. */
    fun media(asset: Asset, file: File = File("")): Media = Media(
        file, sharedFileName(asset), asset.mime.substringBefore(';').trim().lowercase(), asset.width, asset.height, asset.durationSec,
        expected = asset.bytes.takeIf { file.path.isEmpty() },
    )

    /** One copy serves all platforms, and stays for the next try unless everything worked. */
    private suspend fun withCopy(api: GatewayApi, asset: Asset, work: suspend (File) -> Outcome): Outcome {
        val file = copying.withLock {
            withContext(Dispatchers.IO) { copy(api, asset) }.also { using[asset.id] = (using[asset.id] ?: 0) + 1 }
        }
        var worked = false
        try {
            return work(file).also { worked = true }
        } finally {
            withContext(NonCancellable) {
                copying.withLock {
                    val left = (using[asset.id] ?: 1) - 1
                    if (left > 0) using[asset.id] = left else using -= asset.id
                    if (left == 0 && worked) file.parentFile?.deleteRecursively()
                }
            }
        }
    }

    private suspend fun copy(api: GatewayApi, asset: Asset): File {
        val folder = File(cache, "publish")
        val oldest = System.currentTimeMillis() - KEPT_MILLIS
        folder.listFiles().orEmpty().filter { it.lastModified() < oldest && it.name !in using.keys.map { id -> safeName(id, "asset") } }.forEach { it.deleteRecursively() }
        val own = File(folder, safeName(asset.id, "asset"))
        val file = File(own, sharedFileName(asset))
        if (file.isFile && (asset.bytes <= 0 || file.length() == asset.bytes)) return file
        own.mkdirs()
        val part = File(own, "part")
        try {
            val request = Request.Builder().url(api.assetContentUrl(asset.id)).apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }.build()
            api.streamingClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw ServiceException(Problem.FAILED, "The file could not be read from the Library.")
                val buffer = ByteArray(64 * 1024)
                response.body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
        } catch (e: GatewayException) {
            throw ServiceException(Problem.FAILED, e.message)
        }
        if (asset.bytes > 0 && part.length() != asset.bytes) throw IOException("the file did not arrive whole")
        if (!part.renameTo(file)) throw IOException("the copy could not be saved")
        return file
    }

    companion object {
        /** The names of the transfers, by which a screen finds its own. */
        fun publishing(asset: String, service: Service) = "publish $asset ${service.id}"
        fun saving(asset: String, service: Service) = "save $asset ${service.id}"
        const val BRINGING_IN = "from drive"

        private const val KEPT_MILLIS = 24 * 3_600_000L

        /** What the Library takes. */
        private const val LONGEST = 4L shl 30
    }
}

/** The stored name reduced to letters, digits, `.`, `-` and `_`, with the extension of its type. */
fun sharedFileName(asset: Asset): String {
    val extension = asset.mime.substringAfter('/', "").substringBefore(';').trim().ifBlank { "bin" }
    val name = safeName(asset.name, "asset")
    return if ('.' in name) name else "$name.${safeName(extension, "bin")}"
}

/** [text] as a file name that needs no quoting anywhere. */
fun safeName(text: String, fallback: String): String = text
    .map { if (it.isLetterOrDigit() || it in ".-_") it else '_' }
    .joinToString("")
    .takeLast(MAX_NAME_CHARS)
    .trimStart('.')
    .ifEmpty { fallback }

private const val MAX_NAME_CHARS = 80
