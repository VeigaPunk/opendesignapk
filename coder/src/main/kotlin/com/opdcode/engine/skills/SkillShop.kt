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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    val page: String get() = if (path == null) "https://skills.sh/$source/$name" else "https://github.com/$source/blob/$ref/$path"
}

/** A fetched skill. [left] names the files that were not taken, such as pictures. */
class FetchedSkill(val skill: Skill, val left: List<String>)

/** Nothing could be fetched, in words for the person. */
class SkillShopFailed(message: String) : Exception(message)

/** Finds public skills in the directory skills.sh, which understands what a search means, and in any public GitHub repository. */
class SkillShop(
    private val client: ProviderClient, private val directory: String = "https://skills.sh",
    private val api: String = "https://api.github.com", private val raw: String = "https://raw.githubusercontent.com",
) {
    /** [words] to search for, or the address of a repository, of a folder in it, or of a skill in the directory. */
    suspend fun find(words: String): List<SkillOffer> {
        val typed = words.trim()
        IN_DIRECTORY.find(typed)?.let { return listOf(SkillOffer(it.groupValues[2], it.groupValues[1])) }
        REPOSITORY.find(typed)?.let { found ->
            val (source, ref, path) = found.destructured
            return inRepository(source, ref.ifEmpty { "HEAD" }, path)
        }
        val answer = json(url(directory, "api", "search") { addQueryParameter("q", typed).addQueryParameter("limit", "30") }, "skills.sh")
        return answer.at("skills").arr?.mapNotNull { item ->
            val source = item.at("source").text?.takeIf { it.matches(SOURCE) } ?: return@mapNotNull null
            SkillOffer(item.at("skillId").text ?: return@mapNotNull null, source, item.at("installs").long)
        } ?: throw unreadable("skills.sh")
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

    private suspend fun inRepository(source: String, ref: String, path: String): List<SkillOffer> {
        val folder = path.trim('/').let { if (it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true)) it.substringBeforeLast('/', "") else it }
        return paths(source, ref).filter { it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true) && (folder.isEmpty() || it.startsWith("$folder/")) }
            .map { SkillOffer(it.substringBeforeLast('/', source).substringAfterLast('/'), source, path = it, ref = ref) }
    }

    private suspend fun fromRepository(offer: SkillOffer, main: String): Map<String, String?> {
        val folder = main.substringBeforeLast('/', "")
        val inside = paths(offer.source, offer.ref).mapNotNull { path ->
            val name = if (folder.isEmpty()) path else path.removePrefix("$folder/").takeIf { it != path } ?: return@mapNotNull null
            // A skill that is the whole repository has only its usual folders taken, not everything around it.
            name.takeIf { folder.isNotEmpty() || it == main || it.substringBefore('/', "") in USUAL }
        }
        // A skill inside this one is a skill of its own.
        val others = inside.filter { it != it.substringAfterLast('/') && it.substringAfterLast('/').equals(SkillTool.MAIN, ignoreCase = true) }.map { it.substringBeforeLast('/') + "/" }
        val own = inside.filter { path -> others.none { path.startsWith(it) } }.sortedBy { !it.equals(SkillTool.MAIN, ignoreCase = true) }
        val wanted = own.filter { ProjectPath.isText(it) }.take(MOST_FILES).toSet()
        val (owner, repository) = offer.source.split('/')
        return coroutineScope {
            own.map { name ->
                async {
                    val path = (if (folder.isEmpty()) name else "$folder/$name").split('/')
                    name to if (name in wanted) get(url(raw, owner, repository, offer.ref, *path.toTypedArray()), "GitHub") else null
                }
            }.awaitAll().toMap()
        }
    }

    private suspend fun paths(source: String, ref: String): List<String> {
        val (owner, repository) = source.split('/')
        val answer = json(url(api, "repos", owner, repository, "git", "trees", ref) { addQueryParameter("recursive", "1") }, "GitHub")
        return answer.at("tree").arr?.filter { it.at("type").text == "blob" }?.mapNotNull { it.at("path").text } ?: throw unreadable("GitHub")
    }

    private fun url(base: String, vararg path: String, query: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        base.toHttpUrl().newBuilder().apply { path.forEach { addPathSegment(it) } }.apply(query).build()

    private suspend fun json(url: HttpUrl, service: String): JsonElement = parseJson(get(url, service)) ?: throw unreadable(service)

    private suspend fun get(url: HttpUrl, service: String): String = try {
        client.text(Request.Builder().url(url).header("Accept", "application/json, text/plain, */*").build(), "")
    } catch (e: ApiException) {
        throw SkillShopFailed(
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
    }

    private fun unreadable(service: String) = SkillShopFailed("$service answered in a way this app does not understand.")

    private companion object {
        const val MOST_FILES = 40
        val USUAL = setOf("references", "reference", "scripts", "assets", "examples", "templates", "resources")
        val SOURCE = Regex("""[\w.-]+/[\w.-]+""")
        val IN_DIRECTORY = Regex("""^(?:https?://)?(?:www\.)?skills\.sh/([\w.-]+/[\w.-]+)/([^/\s?#]+)/?$""")
        val REPOSITORY = Regex("""^(?:https?://)?(?:www\.)?github\.com/([\w.-]+/[\w.-]+?)(?:\.git)?(?:/(?:tree|blob)/([^/\s]+)(/[^\s?#]*)?)?/?$""")
    }
}
