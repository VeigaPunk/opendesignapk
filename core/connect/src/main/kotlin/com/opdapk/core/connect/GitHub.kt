package com.opdapk.core.connect

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.bool
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

/** A repository, as far as the apps show one. */
class Repository(val name: String, val private: Boolean, val branch: String, val about: String, val canPush: Boolean) {
    val link: String get() = "https://github.com/$name"
}

/** Where a project goes on GitHub, and what was there after the last push. */
@Serializable
data class PushTarget(
    val repository: String,
    val branch: String,
    /** Path to git blob id of every file the last push put there. */
    val files: Map<String, String> = emptyMap(),
    val commit: String? = null,
)

/** A file to push. [read] is only called for a file that changed. */
class Upload(val path: String, val file: File)

/** One run of a workflow. [result] is null until it is over, and then GitHub's word for how it went. */
class WorkflowRun(val id: Long, val result: String?, val link: String) {
    val worked: Boolean get() = result == "success"
}

class Pushed(val target: PushTarget, val link: String, val changed: Int)

/** GitHub's REST interface, for what a phone without git needs. */
class GitHub(http: OkHttpClient, private val token: suspend () -> String) {
    private var current = ""
    private val api = Caller(http, "GitHub") { listOf(current) }

    private suspend fun auth(): Map<String, String> {
        current = token()
        return bearer(current) + mapOf("Accept" to "application/vnd.github+json", "X-GitHub-Api-Version" to "2022-11-28", "User-Agent" to "opd")
    }

    /** The name of the signed-in person. */
    suspend fun login(): String = api.json("GET", "$API/user", "the look at your account", auth()).string("login") ?: throw ServiceException(Problem.FAILED, "GitHub answered without your user name.")

    /** The person's repositories, the ones they touched last first. */
    suspend fun repositories(page: Int = 1): List<Repository> =
        many("$API/user/repos?per_page=100&sort=pushed&page=$page", "the list of your repositories").map(::repository)

    suspend fun repository(name: String): Repository = repository(api.json("GET", "$API/repos/${checked(name)}", "the look at $name", auth()))

    private fun repository(row: JsonObject) = Repository(
        row.string("full_name").orEmpty(), row.bool("private") == true, row.string("default_branch") ?: "main", row.string("description").orEmpty(),
        row.obj("permissions")?.bool("push") ?: true,
    )

    suspend fun branches(name: String): List<String> =
        many("$API/repos/${checked(name)}/branches?per_page=100", "the list of branches").mapNotNull { it.string("name") }

    /** Makes a repository of the person's own, with a first commit so that it can be pushed to. */
    suspend fun create(name: String, private: Boolean, about: String = ""): Repository =
        repository(api.json("POST", "$API/user/repos", "the new repository", auth(), buildJsonObject {
            put("name", name)
            put("private", private)
            if (about.isNotBlank()) put("description", about.take(350))
            put("auto_init", true)
        }))

    /**
     * Commits [files] on top of [target]'s branch, which is made from [base] when it does not exist yet.
     * Only what changed is sent. A file that this phone pushed before and no longer has is removed; any
     * other file in the repository stays. A file that somebody else changed since the last push, or that was
     * there before the first one, stops the push unless [overwrite] is set.
     */
    suspend fun push(target: PushTarget, base: String, message: String, files: List<Upload>, overwrite: Boolean = false): Pushed {
        val repo = "$API/repos/${checked(target.repository)}"
        val link = "https://github.com/${target.repository}"
        files.firstOrNull { it.file.length() > FILE_LIMIT }?.let { throw invalid("${it.path} is larger than ${sizeText(FILE_LIMIT)}, which is as much as GitHub takes.") }
        val ids = withContext(Dispatchers.IO) { files.associate { it.path to blobId(it.file) } }
        var head = head(repo, target.branch)
        val isNew = head == null
        if (head == null) head = head(repo, base) ?: throw ServiceException(Problem.NOT_FOUND, "There is no branch called $base in ${target.repository}.")
        val before = tree(repo, head)
        if (!overwrite) {
            val changed = (ids.keys + target.files.keys).filter { path ->
                val there = before[path]?.id
                there != target.files[path] && there != ids[path] && (there != null || path in target.files)
            }.sorted()
            if (changed.isNotEmpty()) {
                val named = changed.take(3).joinToString(", ") + if (changed.size > 3) " and ${changed.size - 3} more" else ""
                val why = when {
                    target.files.isNotEmpty() -> "changed on GitHub since your last push."
                    changed.size == 1 -> "is already in ${target.repository} with other content."
                    else -> "are already in ${target.repository} with other content."
                }
                throw ServiceException(Problem.CONFLICT, "$named $why")
            }
        }
        val gone = target.files.keys.filter { it !in ids && it in before }
        val send = files.filter { before[it.path]?.id != ids[it.path] }
        val state = PushTarget(target.repository, target.branch, ids, head)
        if (send.isEmpty() && gone.isEmpty()) {
            if (isNew) setHead(repo, target.branch, head, new = true)
            return Pushed(state, "$link/tree/${target.branch}", 0)
        }
        var inline = 0L
        val entries = send.map { upload ->
            val text = if (inline + upload.file.length() <= INLINE_LIMIT) withContext(Dispatchers.IO) { textOf(upload.file) } else null
            inline += text?.length ?: 0
            buildJsonObject {
                put("path", upload.path)
                put("mode", before[upload.path]?.mode ?: "100644")
                put("type", "blob")
                if (text != null) put("content", text) else put("sha", blob(repo, upload))
            }
        }
        val tree = api.json("POST", "$repo/git/trees", "the push", auth(), buildJsonObject {
            put("base_tree", head)
            put("tree", buildJsonArray {
                entries.forEach { add(it) }
                gone.forEach { path -> add(buildJsonObject { put("path", path); put("mode", "100644"); put("type", "blob"); put("sha", JsonNull) }) }
            })
        }).string("sha")
        val commit = api.json("POST", "$repo/git/commits", "the push", auth(), buildJsonObject {
            put("message", message.ifBlank { "Update from OPD" })
            put("tree", tree)
            putJsonArray("parents") { add(JsonPrimitive(head)) }
        }).string("sha") ?: throw ServiceException(Problem.FAILED, "GitHub answered without the commit.")
        setHead(repo, target.branch, commit, isNew)
        return Pushed(PushTarget(target.repository, target.branch, ids, commit), "$link/commit/$commit", send.size + gone.size)
    }

    private suspend fun setHead(repo: String, branch: String, commit: String, new: Boolean) {
        if (new) {
            api.json("POST", "$repo/git/refs", "the new branch", auth(), buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", commit) })
        } else {
            // Never forced: a commit that arrived in between stops this one.
            api.json("PATCH", "$repo/git/refs/heads/${path(branch)}", "the push", auth(), buildJsonObject { put("sha", commit); put("force", false) })
        }
    }

    /** The newest commit of [branch], or null when there is none. */
    private suspend fun head(repo: String, branch: String): String? {
        val reply = api.call("GET", "$repo/git/ref/heads/${path(branch)}", "the look at the branch", auth(), ok = { it in 200..299 || it == 404 || it == 409 })
        if (reply.status == 409) throw ServiceException(Problem.CONFLICT, "This repository is empty. Add a first file on GitHub, such as a README, and push again.")
        return if (reply.status == 404) null else reply.json().obj("object")?.string("sha")
    }

    /** A file as the repository has it. The mode keeps a script executable and a link a link. */
    private class There(val id: String, val mode: String)

    private suspend fun tree(repo: String, commit: String): Map<String, There> {
        val tree = api.json("GET", "$repo/git/trees/$commit?recursive=1", "the look at the files", auth())
        if (tree.bool("truncated") == true) throw invalid("This repository has more files than the app can compare. Push to a smaller one.")
        return tree.objects("tree").filter { it.string("type") == "blob" }.associate { it.string("path").orEmpty() to There(it.string("sha").orEmpty(), it.string("mode") ?: "100644") }
    }

    private suspend fun blob(repo: String, upload: Upload): String =
        api.call("POST", "$repo/git/blobs", "the upload of ${upload.path}", auth(), EncodedFile(upload.file)).json().string("sha")
            ?: throw ServiceException(Problem.FAILED, "GitHub answered without the file's ID.")

    /** Opens a pull request, or finds the one that is open for the same branch. Gives its address. */
    suspend fun pullRequest(repository: String, branch: String, base: String, title: String, text: String): String {
        val url = "$API/repos/${checked(repository)}/pulls"
        val open = many(address(url, "head" to "${repository.substringBefore('/')}:$branch", "base" to base, "state" to "open"), "the look for a pull request").firstOrNull()
        val request = open ?: api.json("POST", url, "the pull request", auth(), buildJsonObject {
            put("title", title)
            put("head", branch)
            put("base", base)
            put("body", text)
        })
        return request.string("html_url") ?: throw ServiceException(Problem.FAILED, "GitHub answered without the pull request's address.")
    }

    /** Saves a branch as a zip file, whose files lie in one folder GitHub names. */
    suspend fun zip(repository: String, branch: String, target: File, limit: Long, progress: (Long) -> Unit = {}) =
        api.download("$API/repos/${checked(repository)}/zipball/${path(branch)}", "the download of $repository", auth(), target, limit, progress)

    /** Makes [branch] from the newest commit of [base]. */
    suspend fun makeBranch(repository: String, branch: String, base: String) {
        val repo = "$API/repos/${checked(repository)}"
        val head = head(repo, base) ?: throw ServiceException(Problem.NOT_FOUND, "There is no branch called $base in $repository.")
        setHead(repo, branch, head, new = true)
    }

    /** Starts [workflow], the name of its file, on a branch. */
    suspend fun startWorkflow(repository: String, workflow: String, branch: String) {
        api.call(
            "POST", "$API/repos/${checked(repository)}/actions/workflows/${segment(workflow)}/dispatches", "the start of the build", auth(),
            buildJsonObject { put("ref", branch) }.toString().toRequestBody("application/json; charset=utf-8".toMediaType()),
        )
    }

    /** The newest run of [workflow] on exactly this [commit] of [branch], or null when there is none. */
    suspend fun workflowRun(repository: String, workflow: String, branch: String, commit: String): WorkflowRun? {
        val url = address("$API/repos/${checked(repository)}/actions/workflows/${segment(workflow)}/runs", "branch" to branch, "head_sha" to commit, "per_page" to "5")
        val row = api.json("GET", url, "the look at the build", auth()).objects("workflow_runs").maxByOrNull { it.long("id") ?: 0 } ?: return null
        return WorkflowRun(row.long("id") ?: return null, if (row.string("status") == "completed") row.string("conclusion") ?: "failure" else null, row.string("html_url").orEmpty())
    }

    /** Saves the zip of the file called [name] that a run made. False when it made none or GitHub has deleted it since. */
    suspend fun artifact(repository: String, run: Long, name: String, target: File, limit: Long): Boolean {
        val repo = "$API/repos/${checked(repository)}"
        val row = api.json("GET", "$repo/actions/runs/$run/artifacts?per_page=100", "the look for the finished app", auth()).objects("artifacts")
            .firstOrNull { it.string("name") == name && it.bool("expired") != true } ?: return false
        api.download("$repo/actions/artifacts/${row.long("id")}/zip", "the download of the finished app", auth(), target, limit)
        return true
    }

    /** Saves what the first failed job of a run printed. False when no job failed. */
    suspend fun failedLog(repository: String, run: Long, target: File, limit: Long): Boolean {
        val repo = "$API/repos/${checked(repository)}"
        val job = api.json("GET", "$repo/actions/runs/$run/jobs?per_page=100", "the look at the build", auth()).objects("jobs")
            .firstOrNull { it.string("conclusion") == "failure" } ?: return false
        api.download("$repo/actions/jobs/${job.long("id")}/logs", "the download of the build's messages", auth(), target, limit)
        return true
    }

    private suspend fun many(url: String, what: String): List<JsonObject> {
        val reply = api.call("GET", url, what, auth())
        return (runCatching { OpdJson.parseToJsonElement(reply.text) }.getOrNull() as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    }

    companion object {
        private const val API = "https://api.github.com"
        const val FILE_LIMIT = 100_000_000L

        /** Texts up to this many bytes in all travel inside one request. */
        private const val INLINE_LIMIT = 4_000_000L

        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9._-]+")

        fun isRepository(name: String): Boolean = NAME.matches(name) && !name.endsWith("/.") && !name.endsWith("/..")

        private fun checked(name: String): String = if (isRepository(name)) name else throw invalid("“$name” is not a repository. Write it as owner/name.")

        private fun path(branch: String): String = branch.split('/').joinToString("/") { segment(it) }

        /** What git calls a file with this content. */
        fun blobId(file: File): String {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update("blob ${file.length()}\u0000".encodeToByteArray())
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return hexOf(digest.digest())
        }

        /** The text of a file that is valid UTF-8 without a NUL; null for anything else. */
        internal fun textOf(file: File): String? {
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) return null
            val text = bytes.decodeToString()
            return text.takeIf { it.encodeToByteArray().contentEquals(bytes) }
        }

        /** A name GitHub takes for a repository, made from a project's. */
        fun repositoryName(title: String): String =
            title.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-") it else '-' }.joinToString("")
                .replace(Regex("-{2,}"), "-").trim('-', '.').take(80).ifEmpty { "opd-project" }
    }
}

/** A file inside a JSON body in Base64, streamed, so that a large one does not have to fit into the memory. */
private class EncodedFile(private val file: File) : RequestBody() {
    private val length = START.length + (file.length() + 2) / 3 * 4 + END.length

    override fun contentType(): MediaType = "application/json; charset=utf-8".toMediaType()

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(START)
        val encoder = Base64.getEncoder()
        FileInputStream(file).use { input ->
            // A multiple of three keeps the padding for the very end.
            val buffer = ByteArray(48 * 1024)
            while (true) {
                var filled = 0
                while (filled < buffer.size) {
                    val count = input.read(buffer, filled, buffer.size - filled)
                    if (count < 0) break
                    filled += count
                }
                if (filled > 0) sink.writeUtf8(encoder.encodeToString(buffer.copyOf(filled)))
                if (filled < buffer.size) break
            }
        }
        sink.writeUtf8(END)
    }

    private companion object {
        const val START = "{\"encoding\":\"base64\",\"content\":\""
        const val END = "\"}"
    }
}
