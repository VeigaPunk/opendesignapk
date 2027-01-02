package com.opdapk.core.voice

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient

/** [FINISHING]: the microphone is off and the last words are being worked out. */
enum class Stage { LISTENING, FINISHING, DONE, FAILED }

/** One dictation: who asked for it, what was understood so far, and how loud it is right now, from 0 to 1. */
data class Hearing(val owner: Any, val code: String, val stage: Stage = Stage.LISTENING, val text: String = "", val level: Float = 0f, val problem: String? = null)

/**
 * Voice typing. What is said is turned into text on this phone: the sound is never stored and never sent.
 * One dictation runs at a time.
 */
class Voice(
    val languages: LanguageStore, private val speech: Speech, private val microphone: () -> Microphone,
    private val scope: CoroutineScope, private val worker: CoroutineDispatcher, private val keepFor: Long = 60_000,
) {
    private val mutable = MutableStateFlow<Hearing?>(null)
    val hearing: StateFlow<Hearing?> = mutable.asStateFlow()

    private class Run(val owner: Any) {
        @Volatile var stopped = false
        @Volatile var dropped = false
    }

    @Volatile private var run: Run? = null

    // Only touched on the worker.
    private var opened: Pair<Pack, Recognizer>? = null
    private var detector: Detector? = null
    private var tidy: Job? = null

    /** Starts to listen for [owner], in the place of anyone else. Needs a language and the permission to record. */
    @Synchronized
    fun start(owner: Any) {
        val choice = languages.state.value.choice
        val first = choice.spoken ?: choice.last ?: choice.mine.firstOrNull() ?: return
        run?.drop()
        val next = Run(owner)
        run = next
        mutable.value = Hearing(owner, first)
        scope.launch(worker) {
            tidy?.cancel()
            try {
                if (!next.dropped) Dictation(next, first, choice).listen()
            } catch (e: IOException) {
                show(next) { it.copy(stage = Stage.FAILED, problem = e.message) }
            } catch (e: SerializationException) {
                show(next) { it.copy(stage = Stage.FAILED, problem = "The speech recognition gave an answer that cannot be read.") }
            } finally {
                next.stopped = true
                tidy = scope.launch(worker) {
                    delay(keepFor)
                    release()
                }
            }
        }
    }

    /** Ends the recording of [owner]. The last words still arrive. */
    fun stop(owner: Any) {
        run?.takeIf { it.owner === owner && !it.stopped }?.let { mine ->
            mine.stopped = true
            show(mine) { if (it.stage == Stage.LISTENING) it.copy(stage = Stage.FINISHING, level = 0f) else it }
        }
    }

    /** Ends the dictation of [owner], if there is one, and forgets what is still to come. */
    @Synchronized
    fun drop(owner: Any) {
        run?.takeIf { it.owner === owner }?.let {
            it.drop()
            run = null
            mutable.value = null
        }
    }

    private fun Run.drop() {
        dropped = true
        stopped = true
    }

    /** Changes what is shown, unless [mine] is not the current dictation any more. */
    @Synchronized
    private fun show(mine: Run, change: (Hearing) -> Hearing) {
        if (run === mine && !mine.dropped) mutable.update { it?.let(change) }
    }

    /** A language takes about 120 MB of memory while it is open. */
    private fun release() {
        opened?.second?.close()
        opened = null
        detector?.close()
        detector = null
    }

    private fun recognizer(code: String): Recognizer {
        val pack = Languages.of(code)?.pack ?: throw IOException("This language is not available.")
        opened?.let { (open, recognizer) -> if (open == pack) return recognizer else recognizer.close() }
        opened = null
        return try {
            speech.open(languages.file(pack), languages.file(Packs.speech))
        } catch (e: IOException) {
            Languages.of(code)?.let(languages::remove)
            languages.discard(pack)
            throw IOException("The file for ${Languages.label(code)} cannot be read. Add the language again.", e)
        }.also { opened = pack to it }
    }

    private inner class Dictation(private val run: Run, private var code: String, private val choice: VoiceChoice) {
        private val sound = LinkedBlockingQueue<ShortArray>(WAITING_SECONDS * 10)
        @Volatile private var broken: IOException? = null
        private var transcript = Transcript()
        private var listening: Listening? = null

        /** Everything said so far, for as long as the language can still change. */
        private val kept = Samples()

        fun listen() {
            // The microphone opens first, so nothing is lost while the language is being read from the disk.
            val recorder = record()
            try {
                val guess = if (choice.spoken == null && choice.mine.size > 1) {
                    val open = detector ?: speech.detector(languages.file(Packs.detector), languages.file(Packs.speech)).also { detector = it }
                    LanguageGuess(open, choice.mine, code)
                } else {
                    null
                }
                listening = recognizer(code).listen(code)
                var nextCheck = SAMPLE_RATE
                var quiet = 0
                while (true) {
                    val samples = next() ?: break
                    if (run.dropped) return
                    if (guess != null && guess.open) {
                        kept += samples
                        if (kept.count >= nextCheck) {
                            nextCheck = kept.count + SAMPLE_RATE
                            if (guess.hear(kept.samples, kept.count)) switchTo(guess.code) else push(samples)
                            // So long a recording with so little speech will not get clearer.
                            if (kept.count > KEPT_SECONDS * SAMPLE_RATE) guess.close()
                            if (!guess.open) kept.clear()
                        } else {
                            push(samples)
                        }
                    } else {
                        push(samples)
                    }
                    val text = transcript.text
                    quiet = if (text != mutable.value?.text) 0 else quiet + samples.size
                    // Forgotten, or nobody there.
                    if (quiet > QUIET_SECONDS * SAMPLE_RATE) run.stopped = true
                    show(run) { it.copy(text = text, code = code) }
                }
                broken?.let { throw it }
                if (run.dropped) return
                show(run) { it.copy(stage = Stage.FINISHING, level = 0f) }
                if (guess != null && guess.end(kept.samples, kept.count)) switchTo(guess.code)
                transcript.take(listening!!.finish())
                if (guess == null || guess.sure) languages.heard(code)
                show(run) { it.copy(stage = Stage.DONE, text = transcript.text, code = code) }
            } finally {
                run.stopped = true
                listening?.close()
                // The recorder may be waiting for room.
                sound.clear()
                recorder.join()
            }
        }

        private fun push(samples: ShortArray) = transcript.take(listening!!.push(samples, samples.size))

        /** Reads everything again in the other language. */
        private fun switchTo(other: String) {
            listening?.close()
            listening = null
            code = other
            transcript = Transcript()
            listening = recognizer(other).listen(other)
            transcript.take(listening!!.push(kept.samples, kept.count))
        }

        /** The sound that came in since the last call, or null after the end. */
        private fun next(): ShortArray? {
            val waiting = mutableListOf(sound.take())
            // Behind, as after opening a language: take it in larger pieces.
            while (waiting.last().isNotEmpty() && waiting.size < 10) waiting += sound.poll() ?: break
            if (waiting.last().isEmpty()) {
                if (waiting.size == 1) return null
                sound.put(waiting.removeAt(waiting.lastIndex))
            }
            return waiting.singleOrNull() ?: ShortArray(waiting.sumOf { it.size }).also { all ->
                var at = 0
                waiting.forEach { piece -> piece.copyInto(all, at); at += piece.size }
            }
        }

        private fun record(): Thread = thread(name = "voice-recorder") {
            try {
                microphone().use { open ->
                    val piece = ShortArray(SAMPLE_RATE / 10)
                    while (!run.stopped) {
                        val count = open.read(piece)
                        if (count == 0) continue
                        sound.put(piece.copyOf(count))
                        val level = loudness(piece, count)
                        show(run) { if (it.stage == Stage.LISTENING) it.copy(level = level) else it }
                    }
                }
            } catch (e: IOException) {
                broken = e
            } finally {
                sound.put(ShortArray(0))
            }
        }
    }

    companion object {
        private const val QUIET_SECONDS = 30
        private const val KEPT_SECONDS = 120

        /** How far a slow phone may fall behind before sound is lost. */
        private const val WAITING_SECONDS = 300

        /** Null in a build without the recognition, or on a processor it was not built for. */
        fun on(context: Context): Voice? {
            if (!Native.available) return null
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val worker = Executors.newSingleThreadExecutor { Thread(it, "voice") }.asCoroutineDispatcher()
            return Voice(LanguageStore(File(context.noBackupFilesDir, "voice"), OkHttpClient(), scope), TinyAsr(), ::PhoneMicrophone, scope, worker)
        }
    }
}

/** The voice typing of this app; null where there is none, and then nothing of it is shown. */
val LocalVoice = staticCompositionLocalOf<Voice?> { null }

/** Speech at arm's length is around 0.5. */
private fun loudness(samples: ShortArray, count: Int): Float {
    var sum = 0.0
    for (i in 0 until count) sum += samples[i].toDouble() * samples[i]
    return (sqrt(sum / count) / 4_000).toFloat().coerceIn(0f, 1f)
}

/** A recording that grows. */
internal class Samples {
    var samples = ShortArray(SAMPLE_RATE * 8)
        private set
    var count = 0
        private set

    operator fun plusAssign(more: ShortArray) {
        if (count + more.size > samples.size) samples = samples.copyOf(maxOf(samples.size * 2, count + more.size))
        more.copyInto(samples, count)
        count += more.size
    }

    fun clear() {
        samples = ShortArray(0)
        count = 0
    }
}
