package com.opdapk.core.voice

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** What the person chose. [mine] are the codes of the added languages; [spoken] is null while the language is found out by listening. */
@Serializable
data class VoiceChoice(val mine: List<String> = emptyList(), val spoken: String? = null, val last: String? = null)

/** [loading] goes from 0 to 1 by [Language.base], and [problems] say why a download ended. */
data class VoiceState(
    val choice: VoiceChoice = VoiceChoice(),
    val packs: Set<String> = emptySet(),
    val loading: Map<String, Float> = emptyMap(),
    val problems: Map<String, String> = emptyMap(),
) {
    val ready get() = choice.mine.isNotEmpty()
    val automatic get() = choice.spoken == null && choice.mine.size > 1
}

/** The languages on this phone: which are wanted, and their files under [folder]. */
class LanguageStore(
    private val folder: File, private val client: OkHttpClient, private val scope: CoroutineScope,
    private val address: String = Packs.ADDRESS, private val helpers: List<Pack> = listOf(Packs.speech, Packs.detector),
) {
    private val saved = File(folder, "choice.json")
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<VoiceState> = mutable.asStateFlow()

    private val jobs = mutableMapOf<String, Job>()

    /** One file at a time, so that two languages never fetch the same one twice. */
    private val turn = Mutex()

    fun file(pack: Pack) = File(folder, pack.name)

    /** Adds the language, and downloads it first when its file is not here yet. */
    @Synchronized
    fun add(language: Language) {
        if (language.base in state.value.loading || state.value.choice.mine.any { Languages.of(it) == language }) return
        mutable.update { it.copy(loading = it.loading + (language.base to 0f), problems = it.problems - language.base) }
        jobs[language.base] = scope.launch(Dispatchers.IO) {
            var problem: String? = null
            try {
                turn.withLock {
                    val missing = (helpers + language.pack).filter { !file(it).isFile }
                    val total = missing.sumOf { it.size }.toFloat()
                    var before = 0L
                    for (pack in missing) {
                        fetch(pack) { got -> mutable.update { it.copy(loading = it.loading + (language.base to (before + got) / total)) } }
                        before += pack.size
                    }
                    ensureActive()
                    // A second language means the app has to listen for which one is spoken.
                    choose { it.copy(mine = it.mine + language.codes.first(), spoken = if (it.mine.isEmpty()) language.codes.first() else null) }
                }
            } catch (e: CancellationException) {
                part(language.pack).delete()
                throw e
            } catch (e: Damaged) {
                problem = "The file arrived damaged. Try again."
            } catch (e: Busy) {
                problem = "The server is busy. Try again in a few minutes."
            } catch (e: IOException) {
                problem = if (folder.usableSpace < 2 * language.pack.size) "There is not enough free space on the phone." else "The download stopped. Check the connection and try again."
            } finally {
                mutable.update { now ->
                    now.copy(loading = now.loading - language.base, packs = packs(), problems = problem?.let { now.problems + (language.base to it) } ?: now.problems)
                }
            }
        }
    }

    @Synchronized
    fun cancel(language: Language) {
        jobs.remove(language.base)?.cancel()
    }

    /** Takes the language off the list, and its file off the phone when no other language needs it. */
    fun remove(language: Language) {
        choose { old ->
            val mine = old.mine.filter { Languages.of(it) != language }
            VoiceChoice(mine, if (mine.size == 1) mine.single() else old.spoken?.takeIf { it in mine }, old.last?.takeIf { it in mine })
        }
        if (state.value.choice.mine.none { Languages.of(it)?.pack == language.pack } && state.value.loading.keys.none { Languages.of(it)?.pack == language.pack }) discard(language.pack)
    }

    /** Deletes a file that cannot be read, so that it can be downloaded again. */
    internal fun discard(pack: Pack) {
        file(pack).delete()
        part(pack).delete()
        mutable.update { it.copy(packs = packs()) }
    }

    /** Listens in [code] from now on, or finds out by itself when it is null. */
    fun speak(code: String?) = choose { it.copy(spoken = code) }

    /** Another way of writing, or another dialect, of a language that is already added. */
    fun write(code: String) = choose { old ->
        val language = Languages.of(code)
        fun swap(one: String) = if (Languages.of(one) == language) code else one
        VoiceChoice(old.mine.map(::swap), old.spoken?.let(::swap), old.last?.let(::swap))
    }

    internal fun heard(code: String) = choose { if (code in it.mine) it.copy(last = code) else it }

    @Synchronized
    private fun choose(change: (VoiceChoice) -> VoiceChoice) {
        val next = change(state.value.choice)
        mutable.update { it.copy(choice = next) }
        try {
            folder.mkdirs()
            val fresh = File(folder, "choice.json.new")
            fresh.writeText(Json.encodeToString(next))
            fresh.renameTo(saved)
        } catch (_: IOException) {
            // The choice holds until the app is closed.
        }
    }

    private fun read(): VoiceState {
        val choice = try {
            Json { ignoreUnknownKeys = true }.decodeFromString<VoiceChoice>(saved.readText())
        } catch (_: IOException) {
            VoiceChoice()
        } catch (_: SerializationException) {
            VoiceChoice()
        }
        // A language whose file is gone has to be added again.
        val whole = helpers.all { file(it).isFile }
        val mine = choice.mine.filter { code -> whole && Languages.of(code)?.let { code in it.codes && file(it.pack).isFile } == true }
        return VoiceState(VoiceChoice(mine, choice.spoken?.takeIf { it in mine } ?: mine.singleOrNull(), choice.last?.takeIf { it in mine }), packs())
    }

    private fun packs(): Set<String> = folder.list().orEmpty().filterTo(mutableSetOf()) { it.endsWith(".tzf") }

    private fun part(pack: Pack) = File(folder, "${pack.name}.gz.part")

    /** Goes on where an interrupted download ended, checks the file, and only then unpacks it. */
    private suspend fun fetch(pack: Pack, onBytes: (Long) -> Unit) {
        folder.mkdirs()
        val part = part(pack)
        if (part.length() > pack.size) part.delete()
        if (part.length() < pack.size) download(pack, part, onBytes)
        val sum = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input -> input.each { bytes, count -> sum.update(bytes, 0, count) } }
        if (sum.digest().joinToString("") { "%02x".format(it) } != pack.sha256) {
            part.delete()
            throw Damaged()
        }
        val fresh = File(folder, "${pack.name}.new")
        try {
            GZIPInputStream(part.inputStream()).use { input -> fresh.outputStream().use { out -> input.each { bytes, count -> out.write(bytes, 0, count) } } }
            if (!fresh.renameTo(file(pack))) throw IOException("The file could not be put in place.")
            part.delete()
        } finally {
            fresh.delete()
        }
    }

    private suspend fun download(pack: Pack, part: File, onBytes: (Long) -> Unit) {
        val had = part.length()
        val request = Request.Builder().url("$address${pack.name}.gz").apply { if (had > 0) header("Range", "bytes=$had-") }.build()
        client.newCall(request).execute().use { answer ->
            if (answer.code == 429 || answer.code == 503) throw Busy()
            if (!answer.isSuccessful) throw IOException("The server answered ${answer.code}")
            val goesOn = answer.code == 206
            var got = if (goesOn) had else 0L
            FileOutputStream(part, goesOn).use { out ->
                answer.body.byteStream().each { bytes, count ->
                    out.write(bytes, 0, count)
                    got += count
                    if (got > pack.size) throw Damaged()
                    onBytes(got)
                }
            }
            if (got != pack.size) throw EOFException("The download ended early")
        }
    }

    private suspend fun java.io.InputStream.each(use: (ByteArray, Int) -> Unit) {
        val bytes = ByteArray(64 * 1024)
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val count = read(bytes)
            if (count < 0) return
            use(bytes, count)
        }
    }

    private class Busy : IOException("The server asked to come back later")

    private class Damaged : IOException("The file is not the expected one")
}
