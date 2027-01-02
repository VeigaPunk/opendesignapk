package com.opdapk.feature.design

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.data.chat.Chat
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The field at the top of Design and a chat outside any project. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatScreensTest {
    @get:Rule val compose = createComposeRule()
    private val did = mutableListOf<String>()
    private fun field() = compose.onNode(hasSetTextAction())

    @Test fun `what is typed opens a chat unless a project is asked for`() {
        var starting by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            OpdTheme { StartBar({ did += "chat: $it" }, { did += "project: $it"; starting = true; error = null }, null, starting = starting, error = error) }
        }
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        field().performTextInput("What is rye?")
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("chat: What is rye?"), did)
        compose.onNodeWithText("Ask anything").assertExists()

        compose.onNodeWithText("New project").performClick()
        compose.onNodeWithText("Describe what to design").assertExists()
        field().performTextInput("A bakery page")
        compose.onNodeWithContentDescription("Start the project").performClick()
        compose.runOnIdle {
            starting = false
            error = "No agent is installed."
        }
        compose.onNodeWithText("No agent is installed.").assertIsDisplayed()
        field().assertTextContains("A bakery page")
        compose.onNodeWithContentDescription("Start the project").performClick()
        compose.runOnIdle { starting = false }
        compose.onNodeWithText("Describe what to design").assertExists()
        assertEquals(listOf("project: A bakery page", "project: A bakery page"), did.drop(1))
    }

    @Test fun `with the phone's own key there is only the chat`() {
        compose.setContent { OpdTheme { StartBar({ did += it }, null, { did += "chats" }) } }
        compose.onNodeWithText("New project").assertDoesNotExist()
        compose.onNodeWithText("Your chats").performClick()
        assertEquals(listOf("chats"), did)
    }

    @Test fun `a chat shows the answer as it arrives, and a way on when it fails`() {
        var chat by mutableStateOf(Chat("c", "Rye", 1, listOf(ChatLine(true, "What is rye?"))))
        var live by mutableStateOf<String?>("Rye is")
        compose.setContent {
            OpdTheme {
                ChatConversation(
                    chat, live, listOf(ChatModel("a"), ChatModel("b", standard = true)), { did += "model $it" }, { did += it }, { did += "again" }, { did += "stop" },
                )
            }
        }
        compose.onNodeWithText("Rye is").assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop").performClick()
        compose.runOnIdle {
            live = null
            chat = chat.copy(lines = chat.lines + ChatLine(false, "Rye is"), problem = "The connection ended.")
        }
        compose.onNodeWithText("The connection ended.").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        compose.runOnIdle { chat = chat.copy(lines = chat.lines.dropLast(1) + ChatLine(false, "Rye is a grain."), problem = null) }
        compose.onNodeWithText("Try again").assertDoesNotExist()
        compose.onNodeWithText("b").performClick()
        compose.onNodeWithText("a").performClick()
        field().performTextInput("And spelt?")
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("stop", "again", "model a", "And spelt?"), did)
    }
}
