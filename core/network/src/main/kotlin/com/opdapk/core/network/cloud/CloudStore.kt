package com.opdapk.core.network.cloud

import com.opdapk.core.model.Asset
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Job
import com.opdapk.core.model.OpdJson
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject

/** One reference image of a request, with the role a video model gives it. */
@Serializable
internal data class CloudReference(val assetId: String, val role: String? = null)

/**
 * A job and what is needed to finish it after the app was closed. [body] is complete once the
 * reference images are uploaded; from [sentAt] on it may have reached the service, so it is only ever
 * sent again unchanged and under the same [idempotencyKey].
 */
@Serializable
internal data class CloudJobRecord(
    val job: Job,
    val path: String,
    val body: JsonObject,
    val references: List<CloudReference> = emptyList(),
    val idempotencyKey: String,
    val ready: Boolean = false,
    val sentAt: Long? = null,
    val taskId: String? = null,
    val cancelRequested: Boolean = false,
    /** Which key started this (see [CloudGateway]); an unconfirmed request never moves to another one. */
    val account: String? = null,
    /** File ending to use when the answer does not say what it is (raw PCM has no signature). */
    val fallbackSuffix: String? = null,
)

/**
 * The jobs and files of the cloud mode, in the app's private storage. Two small JSON lists and one
 * file per asset; every write replaces a list in one step, so a crash leaves the old or the new one.
 *
 * One instance per folder: it is the only writer. It never sees the key.
 *
 * Several clients can share it, one for each key that still has work. They report to the same
 * [changes], and [isFor] decides which of them may touch a job.
 */
class CloudStore(private val directory: File) : CloudWork {

    private val lock = Any()
    private val files = File(directory, "files")
    private val incoming = File(directory, "incoming")

    internal val changes = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 256)
    internal val workers = HashMap<String, CloudWorker>()

    private val _unfinished = MutableStateFlow<Map<String, Int>>(emptyMap())
    override val unfinished: StateFlow<Map<String, Int>> = _unfinished.asStateFlow()

    /** Null until somebody said which keys are saved: then a client is alone and every job is its own. */
    @Volatile
    private var accounts: Accounts? = null

    private class Accounts(val saved: Set<String>, val active: String?)

    private val jobs: LinkedHashMap<String, CloudJobRecord> by lazy {
        read(JOBS, CloudJobRecord.serializer()).associateByTo(LinkedHashMap()) { it.job.id }
            .also { count(it.values) }
    }
    private val assets: LinkedHashMap<String, Asset> by lazy {
        incoming.deleteRecursively()
        read(ASSETS, Asset.serializer()).filter { contentFile(it.id) != null }.associateByTo(LinkedHashMap()) { it.id }
    }

    override suspend fun load() {
        withContext(Dispatchers.IO) { jobs() }
    }

    override fun setAccounts(saved: Set<String>, active: String?) {
        accounts = Accounts(saved, active)
    }

    /** True when the key marked [account] may work on [record]. */
    internal fun isFor(record: CloudJobRecord, account: String?): Boolean {
        val known = accounts ?: return true
        val owner = record.account?.takeIf { it in known.saved } ?: known.active
        return owner == account
    }

    private fun count(records: Collection<CloudJobRecord>) {
        _unfinished.value = records.filter { !it.job.isTerminal }.groupingBy { it.account.orEmpty() }.eachCount()
    }

    internal fun jobs(): List<CloudJobRecord> = synchronized(lock) { jobs.values.sortedByDescending { it.job.createdAt } }

    internal fun job(id: String): CloudJobRecord? = synchronized(lock) { jobs[id] }

    internal fun save(record: CloudJobRecord): CloudJobRecord = synchronized(lock) {
        jobs[record.job.id] = record
        write(JOBS, CloudJobRecord.serializer(), jobs.values.toList())
        count(jobs.values)
        record
    }

    /** Changes a stored job in one step, so a cancel cannot be lost to a progress update. */
    internal fun update(id: String, change: (CloudJobRecord) -> CloudJobRecord): CloudJobRecord? = synchronized(lock) {
        jobs[id]?.let { save(change(it)) }
    }

    fun assets(): List<Asset> = synchronized(lock) { assets.values.sortedByDescending { it.createdAt } }

    fun asset(id: String): Asset? = synchronized(lock) { assets[id] }

    /** Moves a finished file into the store and lists it. */
    internal fun add(asset: Asset, content: File, thumbnail: File?): Asset = synchronized(lock) {
        files.mkdirs()
        move(content, File(files, asset.id))
        thumbnail?.let { move(it, File(files, asset.id + THUMBNAIL)) }
        assets[asset.id] = asset
        write(ASSETS, Asset.serializer(), assets.values.toList())
        asset
    }

    internal fun remove(id: String): Boolean = synchronized(lock) {
        if (assets.remove(id) == null) return false
        write(ASSETS, Asset.serializer(), assets.values.toList())
        File(files, id).delete()
        File(files, id + THUMBNAIL).delete()
        true
    }

    /** The bytes of an asset, or null when there are none. Only ids this store made are looked up. */
    internal fun contentFile(id: String): File? = ID.matches(id).let { ok -> File(files, id).takeIf { ok && it.isFile } }

    internal fun thumbnailFile(id: String): File? =
        ID.matches(id).let { ok -> File(files, id + THUMBNAIL).takeIf { ok && it.isFile } }

    /** A new empty file for bytes that are still arriving; leftovers go at the next start. */
    internal fun temporary(): File {
        synchronized(lock) { assets }
        incoming.mkdirs()
        return File.createTempFile("part", null, incoming)
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun <T> read(name: String, serializer: KSerializer<T>): List<T> {
        val file = File(directory, name)
        if (!file.isFile) return emptyList()
        return try {
            OpdJson.decodeFromString(ListSerializer(serializer), file.readText())
        } catch (e: IllegalArgumentException) {
            // Kept beside the new list instead of overwritten, so nothing is silently lost.
            file.renameTo(File(directory, "$name.unreadable"))
            emptyList()
        }
    }

    private fun <T> write(name: String, serializer: KSerializer<T>, items: List<T>) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("The app's storage could not be written.")
        val next = File(directory, "$name.new")
        next.outputStream().use { out ->
            out.write(OpdJson.encodeToString(ListSerializer(serializer), items).toByteArray())
            out.fd.sync()
        }
        Files.move(next.toPath(), File(directory, name).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val JOBS = "jobs.json"
        const val ASSETS = "assets.json"
        const val THUMBNAIL = ".thumb"
        val ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}
