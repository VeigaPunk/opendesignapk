package com.opdapk.core.voice.ui

import android.Manifest
import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.voice.FakeMicrophone
import com.opdapk.core.voice.FakeSpeech
import com.opdapk.core.voice.LanguageStore
import com.opdapk.core.voice.Languages
import com.opdapk.core.voice.LocalVoice
import com.opdapk.core.voice.Packs
import com.opdapk.core.voice.Voice
import com.opdapk.core.voice.VoiceChoice
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h780dp-xhdpi")
class VoiceButtonTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val microphone = FakeMicrophone()
    private var text by mutableStateOf("")

    @After fun close() {
        scope.cancel()
        worker.close()
    }

    private fun show(vararg mine: String): Voice {
        (mine.map { Languages.of(it)!!.pack } + Packs.speech + Packs.detector).forEach { File(folder.root, it.name).writeText("x") }
        File(folder.root, "choice.json").writeText(Json.encodeToString(VoiceChoice(mine.toList(), mine.singleOrNull())))
        val voice = Voice(LanguageStore(folder.root, OkHttpClient(), scope), FakeSpeech(), { microphone }, scope, worker)
        compose.setContent {
            OpdTheme {
                CompositionLocalProvider(LocalVoice provides voice) {
                    Column {
                        BasicTextField(text, { text = it })
                        VoiceButton(text, { text = it })
                    }
                }
            }
        }
        return voice
    }

    private fun allow() = shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.RECORD_AUDIO)

    private fun waitFor(what: String, until: () -> Boolean) = compose.waitUntil(what, 10_000, until)

    @Test fun `what is said lands behind what was typed, and stopping keeps it`() {
        allow()
        text = "A page for"
        show("pt")
        compose.onNodeWithContentDescription("Speak").performClick()
        microphone.speak(2)
        waitFor("the words") { text == "A page for pt1 pt2" }
        compose.onNodeWithContentDescription("Stop listening").performClick()
        waitFor("the last words") { text == "A page for pt done." }
        compose.onNodeWithContentDescription("Speak").assertIsDisplayed()
    }

    @Test fun `typing ends the dictation and nothing is written over`() {
        allow()
        val voice = show("pt")
        compose.onNodeWithContentDescription("Speak").performClick()
        microphone.speak(1)
        waitFor("the word") { text == "pt1" }
        compose.onNode(hasSetTextAction()).performTextInput("x")
        waitFor("the end") { voice.hearing.value == null }
        val typed = text
        microphone.speak(2)
        compose.waitForIdle()
        assertEquals(typed, text)
    }

    @Test fun `without a language the first tap offers them and records nothing`() {
        val voice = show()
        compose.onNodeWithContentDescription("Speak").performClick()
        compose.onNodeWithText("Choose a language").assertIsDisplayed()
        compose.onNodeWithText("Start speaking").assertDoesNotExist()
        compose.onNodeWithText(Languages.all.maxOf { it.name }).performScrollTo().assertIsDisplayed()
        assertNull(voice.hearing.value)
    }

    @Test fun `nothing is shown in a build without voice typing`() {
        compose.setContent { OpdTheme { VoiceButton(text, { text = it }) } }
        compose.onAllNodesWithContentDescription("Speak").assertCountEquals(0)
    }
}
