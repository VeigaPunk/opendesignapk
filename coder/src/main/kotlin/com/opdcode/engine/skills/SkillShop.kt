package com.opdcode.engine.skills

import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.long
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** A public skill, before it is fetched. */
@Serializable
data class SkillOffer(
    val name: String,
    /** The repository on GitHub, such as anthropics/skills. */
    val source: String,
    val installs: Long? = null,
    /** Where its SKILL.md lies, when it was found in a repository instead of in the directory. */
    val path: String? = null,
    val ref: String = "HEAD",
) {
    /** Whether its repository keeps it in a folder for this app, next to editions for others. */
    val forThisApp: Boolean get() = path?.split('/')?.any { it.lowercase() in OWN_FOLDERS } == true

    val page: String get() = if (path == null) "https://skills.sh/$source/$name" else "https://github.com/$source/blob/$ref/$path"
}

private val OWN_FOLDERS = setOf("opdcode", "opd-code")

/** Where a link leads: one skill of the directory, or a repository with perhaps a folder and a skill's name. */
data class SkillLink(val source: String, val ref: String = "HEAD", val path: String = "", val skill: String? = null, val inDirectory: Boolean = false)

/** A fetched skill. [left] names the files that were not taken, such as pictures. */
class FetchedSkill(val skill: Skill, val left: List<String>)

/** Nothing could be fetched, in words for the person. */
class SkillShopFailed(message: String) : Exception(message)

/** Finds public skills in the directory skills.sh, which understands what a search means, and in any public GitHub repository. */
class SkillShop(
    private val client: ProviderClient, private val directory: String = "https://skills.sh",
    private val api: String = "https://api.github.com", private val raw: String = "https://raw.githubusercontent.com",
    private val archives: String = "https://codeload.github.com",
) {
    /** What a repository holds: its [paths], and its [archive] when that is how they were read. */
    private class Listing(val source: String, val ref: String, val at: Long, val paths: List<String>, val archive: ByteArray?)

    /** Kept for a moment, as reading a skill follows right after finding it. */
    @Volatile
    private var last: Listing? = null

    /** [words] to search for, or the address of a repository, of a folder in it, or of a skill in the directory. */
    suspend fun find(words: String): List<SkillOffer> {
        val typed = words.trim()
        link(typed)?.let { return open(it) }
        val answer = json(url(directory, "api", "search") { addQueryParameter("q", typed).addQueryParameter("limit", "30") }, "skills.sh")
        return answer.at("skills").arr?.mapNotNull { item ->
            val source = item.at("source").text?.takeIf { it.matches(SOURCE) } ?: return@mapNotNull null
            SkillOffer(item.at("skillId").text ?: return@mapNotNull null, source, item.at("installs").long)
        } ?: throw unreadable("skills.sh")
    }

    /** The skills a [link] leads to, the ones made for this app first. */
    suspend fun open(link: SkillLink): List<SkillOffer> {
        if (link.inDirectory) return listOf(SkillOffer(link.skill ?: return emptyList(), link.source))
        val all = inRepository(link)
        val own = link.source.substringAfter('/')
        return all.filter { link.skill == null || it.name.equals(link.skill, ignoreCase = true) }.ifEmpty { all }
            .sortedWith(compareBy({ !it.forThisApp }, { !it.name.equals(own, ignoreCase = true) }))
    }

    suspend fun fetch(offer: SkillOffer): FetchedSkill {
        val files = if (offer.path == null) fromDirectory(offer) else fromRepository(offer, offer.path)
        val main = files.keys.filter { it.equals(SkillTool.MAIN, ignoreCase = true) }.firstOrNull() ?: throw SkillShopFailed("This skill has no SKILL.md, so there is nothing to add.")
        val text = files.getValue(main).orEmpty()
        val read = SkillFile.parse(text) ?: Skill("", "", text.trim())
        val left = mutableListOf<String>()
        val kept = LinkedHashMap<String, String>()
        var room = Skill.MOST_TEXT - read.instructions.length
        (files - main).forEach { (path, content) ->
            val safe = try {
                ProjectPath.normalise(path)
            } catch (e: FileRuleException) {
                null
            }
            if (safe == null || content == null || !ProjectPath.isText(safe) || '\u0000' in content || content.length > room) {
                left += path
            } else {
                kept[safe] = content
                room -= content.length
            }
        }
        val skill = read.copy(name = read.name.ifEmpty { Skill.cleanName(offer.name) }, files = kept, source = offer.source)
        if (skill.instructions.isBlank()) throw SkillShopFailed("This skill is empty, so there is nothing to add.")
        return FetchedSkill(skill, left)
    }

    private suspend fun fromDirectory(offer: SkillOffer): Map<String, String?> {
        val (owner, repository) = offer.source.split('/')
        val answer = json(url(directory, "api", "download", owner, repository, offer.name), "skills.sh")
        val files = answer.at("files").arr ?: throw unreadable("skills.sh")
        return files.mapNotNull { file -> file.at("path").text?.let { it to file.at("contents").text } }.toMap()
    }

    private suspend fun inRepository(link: SkillLink): List<SkillOffer> {
        val (source, ref) = link
        val folder = link.path.trim('/').let { if (it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true)) it.substringBeforeLast('/', "") else it }
        return listing(source, ref).paths.filter { it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true) && (folder.isEmpty() || it.startsWith("$folder/")) }
            .map { SkillOffer(it.substringBeforeLast('/', source).substringAfterLast('/'), source, path = it, ref = ref) }
    }

    private suspend fun fromRepository(offer: SkillOffer, main: String): Map<String, String?> {
        val folder = main.substringBeforeLast('/', "")
        val repository = listing(offer.source, offer.ref)
        val inside = repository.paths.mapNotNull { path ->
            val name = if (folder.isEmpty()) path else path.removePrefix("$folder/").takeIf { it != path } ?: return@mapNotNull null
            // A skill that is the whole repository has only its usual folders taken, not everything around it.
            name.takeIf { folder.isNotEmpty() || it == main || it.substringBefore('/', "") in USUAL }
        }
        // A skill inside this one is a skill of its own.
        val others = inside.filter { it != it.substringAfterLast('/') && it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true) }.map { it.substringBeforeLast('/') + "/" }
        val own = inside.filter { path -> others.none { path.startsWith(it) } }.sortedBy { !it.equals(SkillTool.MAIN, ignoreCase = true) }
        val wanted = own.filter { ProjectPath.isText(it) }.take(MOST_FILES).toSet()
        if (repository.archive != null) {
            val prefix = if (folder.isEmpty()) "" else "$folder/"
            val texts = withContext(Dispatchers.Default) { read(repository.archive, wanted.mapTo(HashSet()) { prefix + it }) }
            return own.associateWith { texts[prefix + it] }
        }
        val (owner, name) = offer.source.split('/')
        return coroutineScope {
            own.map { file ->
                async {
                    val path = (if (folder.isEmpty()) file else "$folder/$file").split('/')
                    file to if (file in wanted) get(url(raw, owner, name, offer.ref, *path.toTypedArray()), "GitHub") else null
                }
            }.awaitAll().toMap()
        }
    }

    private suspend fun listing(source: String, ref: String): Listing {
        last?.let { if (it.source == source && it.ref == ref && System.currentTimeMillis() - it.at in 0..KEPT_MILLIS) return it }
        val (owner, repository) = source.split('/')
        val address = url(api, "repos", owner, repository, "git", "trees", ref) { addQueryParameter("recursive", "1") }
        val now = System.currentTimeMillis()
        val found = try {
            val answer = parseJson(client.text(request(address), "")) ?: throw unreadable("GitHub")
            val paths = answer.at("tree").arr?.filter { it.at("type").text == "blob" }?.mapNotNull { it.at("path").text } ?: throw unreadable("GitHub")
            Listing(source, ref, now, paths, null)
        } catch (e: ApiException) {
            // Sixty questions an hour are free for everybody behind one address, which is few on a phone network. The download has no such limit.
            if (e.error.kind !in ASK_OTHERWISE) throw explained(e, "GitHub")
            val archive = try {
                client.bytes(request(url(archives, owner, repository, "zip", ref)), MOST_ARCHIVE)
            } catch (second: ApiException) {
                throw explained(if (second.error.kind == ErrorKind.NOT_FOUND) second else e, "GitHub")
            } ?: throw explained(e, "GitHub")
            Listing(source, ref, now, withContext(Dispatchers.Default) { names(archive) }, archive)
        }
        last = found
        return found
    }

    private fun names(archive: ByteArray): List<String> = buildList { entries(archive) { path, _ -> add(path) } }

    private fun read(archive: ByteArray, wanted: Set<String>): Map<String, String> = buildMap {
        entries(archive) { path, zip ->
            if (path !in wanted) return@entries
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() <= MOST_BYTES) {
                val count = zip.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
            if (out.size() <= MOST_BYTES) put(path, out.toByteArray().decodeToString())
        }
    }

    /** Goes through the files of a repository's [archive], whose names all start with one folder that GitHub adds. */
    private fun entries(archive: ByteArray, each: (String, ZipInputStream) -> Unit) = try {
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) each(entry.name.substringAfter('/'), zip)
            }
        }
    } catch (e: IOException) {
        throw unreadable("GitHub")
    }

    private fun url(base: String, vararg path: String, query: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        base.toHttpUrl().newBuilder().apply { path.forEach { addPathSegment(it) } }.apply(query).build()

    private suspend fun json(url: HttpUrl, service: String): JsonElement = parseJson(get(url, service)) ?: throw unreadable(service)

    private suspend fun get(url: HttpUrl, service: String): String = try {
        client.text(request(url), "")
    } catch (e: ApiException) {
        throw explained(e, service)
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Accept", "application/json, text/plain, */*").build()

    private fun explained(e: ApiException, service: String) = SkillShopFailed(
        when (e.error.kind) {
            ErrorKind.OFFLINE -> "$service cannot be reached. Check the internet connection."
            ErrorKind.NOT_FOUND -> "$service does not have this. It may have moved, or it is private."
            ErrorKind.RATE_LIMITED -> "$service wants a pause after many requests. Try again in a few minutes."
            // GitHub says the same as "not allowed" once an hour's anonymous requests are used up.
            ErrorKind.FORBIDDEN -> "$service refused. After many requests it wants a pause of up to an hour."
            ErrorKind.TIMEOUT -> "$service took too long. Try again."
            else -> "$service could not answer. Try again in a moment."
        },
    )

    private fun unreadable(service: String) = SkillShopFailed("$service answered in a way this app does not understand.")

    companion object {
        /**
         * The link in [text], whatever stands around it, such as `github.com/owner/repo` or a whole `npx skills add` command.
         * With [short] also `owner/repo`, `owner/repo/skill` and `owner/repo@skill`, which could be plain words elsewhere.
         */
        fun link(text: String, short: Boolean = false): SkillLink? {
            val named = NAMED.find(text)?.groupValues?.get(1)
            IN_DIRECTORY.find(text)?.let { return SkillLink(it.groupValues[1], skill = it.groupValues[2], inDirectory = true) }
            RAW.find(text)?.let { return SkillLink(it.groupValues[1], it.groupValues[2], it.groupValues[3], named) }
            REPOSITORY.find(text)?.let {
                val (source, ref, path) = it.destructured
                return SkillLink(source.removeSuffix(".").removeSuffix(".git"), ref.ifEmpty { "HEAD" }, path, named)
            }
            if (!short) return null
            val (source, path, skill) = SHORT.find(text.trim().removePrefix("npx ").removePrefix("-y ").removePrefix("skills add ").trim())?.destructured ?: return null
            val folder = path.trim('/')
            return SkillLink(source.removeSuffix(".git"), path = if ('/' in folder) folder else "", skill = skill.ifEmpty { named ?: folder.takeIf { it.isNotEmpty() && '/' !in it } })
        }

        private const val MOST_FILES = 40
        private const val KEPT_MILLIS = 120_000L
        private const val MOST_ARCHIVE = 15L * 1024 * 1024
        private const val MOST_BYTES = Skill.MOST_TEXT * 4
        private val ASK_OTHERWISE = setOf(ErrorKind.FORBIDDEN, ErrorKind.RATE_LIMITED, ErrorKind.REDIRECT)
        private val USUAL = setOf("references", "reference", "scripts", "assets", "examples", "templates", "resources")
        private val SOURCE = Regex("""[\w.-]+/[\w.-]+""")
        private val IN_DIRECTORY = Regex("""(?:^|[\s/"'(<])(?:www\.)?skills\.sh/([\w.-]+/[\w.-]+)/([\w.-]*\w)""")
        private val RAW = Regex("""raw\.githubusercontent\.com/([\w.-]+/[\w.-]+)/(?:refs/heads/)?([\w.-]+)/([^\s?#"'<>()]+)""")
        private val REPOSITORY = Regex("""(?:^|[\s/@"'(<])(?:www\.)?github\.com[/:]([\w.-]+/[\w.-]+)(?:/(?:tree|blob)/([^/\s?#"'<>()]+)(/[^\s?#"'<>()]*)?)?""")
        private val SHORT = Regex("""^([A-Za-z0-9][\w-]*/[\w.-]+)((?:/[\w.-]+)*)/?(?:@([\w.-]+))?(?:\s+(?:--skill|-s)\s.*)?$""")
        private val NAMED = Regex("""\s(?:--skill|-s)[\s=]+["']?([\w.-]+)""")
    }
}
