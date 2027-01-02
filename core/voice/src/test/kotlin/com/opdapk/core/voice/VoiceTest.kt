package com.opdapk.core.voice

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val microphone = FakeMicrophone()
    private val field = Any()

    @After fun close() {
        scope.cancel()
        worker.close()
    }

    private fun voice(speech: Speech, choice: VoiceChoice, keepFor: Long = 60_000, open: () -> Microphone = { microphone }): Voice {
        (choice.mine.map { Languages.of(it)!!.pack } + Packs.speech + Packs.detector).forEach { File(folder.root, it.name).writeText("x") }
        File(folder.root, "choice.json").writeText(Json.encodeToString(choice))
        return Voice(LanguageStore(folder.root, OkHttpClient(), scope), speech, open, scope, worker, keepFor)
    }

    private fun FakeSpeech.wait(entry: String) = runBlocking { withTimeout(10_000) { while (entry !in log) delay(10) } }

    private fun Voice.wait(until: (Hearing) -> Boolean) = runBlocking { withTimeout(10_000) { hearing.filterNotNull().first(until) } }

    @Test fun `words appear while speaking, and the last ones after stopping`() {
        val speech = FakeSpeech()
        val voice = voice(speech, VoiceChoice(listOf("pt"), "pt"))
        voice.start(field)
        microphone.speak(2)
        assertEquals(Stage.LISTENING, voice.wait { it.text == "pt1 pt2" && it.level > 0 }.stage)
        voice.stop(Any())
        assertEquals("someone else cannot stop it", Stage.LISTENING, voice.hearing.value!!.stage)
        voice.stop(field)
        assertEquals("pt done.", voice.wait { it.stage == Stage.DONE }.text)
        assertTrue(microphone.closed)
        voice.drop(field)
        assertNull(voice.hearing.value)
        assertEquals("pt", voice.languages.state.value.choice.last)
    }

    @Test fun `the language that is spoken is found out, and everything is read again in it`() {
        val speech = FakeSpeech(ArrayDeque(listOf(Guess("fr", 0.95f))))
        val voice = voice(speech, VoiceChoice(listOf("en", "fr")))
        voice.start(field)
        microphone.speak(3)
        assertEquals("fr", voice.wait { it.text == "fr1 fr2 fr3" }.code)
        voice.stop(field)
        voice.wait { it.stage == Stage.DONE }
        // The session is closed just after the last words are shown.
        speech.wait("end fr")
        assertEquals(listOf("open en-ru-uk.tzf", "listen en", "end en", "close en-ru-uk.tzf", "open fr-de.tzf", "listen fr", "end fr"), speech.log)
        assertEquals("it is where the next one starts", "fr", voice.languages.state.value.choice.last)
    }

    @Test fun `an unsure guess at the end is used once and not remembered`() {
        val voice = voice(FakeSpeech(ArrayDeque(listOf(Guess("fr", 0.5f), Guess("fr", 0.5f)))), VoiceChoice(listOf("en", "fr"), last = "en"))
        voice.start(field)
        microphone.speak(1)
        voice.wait { it.text == "en1" }
        voice.stop(field)
        assertEquals("fr done.", voice.wait { it.stage == Stage.DONE }.text)
        assertEquals("en", voice.languages.state.value.choice.last)
    }

    @Test fun `silence ends the recording`() {
        val voice = voice(object : Speech by FakeSpeech() {
            override fun open(pack: File, speech: File) = object : Recognizer {
                override fun listen(code: String) = object : Listening {
                    override fun push(samples: ShortArray, count: Int) = "[]"
                    override fun finish() = "[]"
                    override fun close() = Unit
                }
                override fun close() = Unit
            }
        }, VoiceChoice(listOf("pt"), "pt"))
        voice.start(field)
        microphone.speak(31)
        assertEquals("", voice.wait { it.stage == Stage.DONE }.text)
    }

    @Test fun `another field takes over, and the first hears nothing more`() {
        val voice = voice(FakeSpeech(), VoiceChoice(listOf("pt"), "pt"))
        voice.start(field)
        microphone.speak(1)
        voice.wait { it.text == "pt1" }
        val other = Any()
        voice.start(other)
        assertTrue(voice.hearing.value!!.owner === other)
        voice.drop(field)
        assertTrue("the first one leaving does not end the second", voice.hearing.value!!.owner === other)
        microphone.speak(2)
        voice.wait { it.owner === other && it.text.startsWith("pt1") }
    }

    @Test fun `a microphone in use and a file that cannot be read are explained`() {
        val busy = voice(FakeSpeech(), VoiceChoice(listOf("pt"), "pt")) { throw IOException("In use") }
        busy.start(field)
        assertEquals("In use", busy.wait { it.stage == Stage.FAILED }.problem)

        val broken = voice(FakeSpeech().apply { unreadable = "en-es-it-pt.tzf" }, VoiceChoice(listOf("pt"), "pt"))
        broken.start(field)
        assertTrue(broken.wait { it.stage == Stage.FAILED }.problem!!.contains("Add the language again"))
        assertFalse("it can be downloaded again", broken.languages.state.value.ready)
        assertFalse(File(folder.root, "en-es-it-pt.tzf").exists())
    }

    @Test fun `an idle language leaves the memory`() {
        val speech = FakeSpeech()
        val voice = voice(speech, VoiceChoice(listOf("pt"), "pt"), keepFor = 50)
        voice.start(field)
        voice.stop(field)
        voice.wait { it.stage == Stage.DONE }
        speech.wait("close en-es-it-pt.tzf")
    }
}
