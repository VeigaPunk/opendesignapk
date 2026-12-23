package com.opdapk.accounts

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ShellArea
import com.opdapk.shell.OpdShell
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The switcher in the frame and the account list in Settings. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AccountScreensTest {

    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()
    private val work = AccountRow("1", "Work key", "Works without a gateway", isCloud = true, active = true)
    private val desk = AccountRow("2", "Desk", "desk.test:8790", isCloud = false, active = false)

    private fun shell(vararg accounts: AccountRow) = compose.setContent {
        OpdShell(
            area = ShellArea.STUDIO,
            connection = ConnectionState.ONLINE,
            connectionMessage = null,
            snackbar = SnackbarHostState(),
            onAreaSelected = {},
            onOpenSettings = {},
            onRetry = {},
            onPairAgain = {},
            accounts = accounts.toList(),
            onUseAccount = { tapped += "use $it" },
            onAddKey = { tapped += "key" },
            onAddGateway = { tapped += "gateway" },
        ) { Text("content") }
    }

    @Test
    fun oneAccountNeedsNoSwitcher() {
        shell(work)
        compose.onNodeWithText("content").assertExists()
        compose.onNodeWithText("Work key").assertDoesNotExist()
    }

    @Test
    fun theLineOpensTheSwitcherAndARowSwitches() {
        shell(work, desk)
        compose.onNodeWithText("Work key").performClick()
        compose.onNodeWithText("Switch account").assertExists()
        compose.onNode(hasText("Work key") and isSelectable()).assertIsSelected()
        compose.onNodeWithText("Desk").performClick()
        compose.waitForIdle()
        assertEquals(listOf("use 2"), tapped)
        compose.onNodeWithText("Switch account").assertDoesNotExist()
    }

    @Test
    fun theSwitcherAddsAnAccount() {
        shell(work, desk)
        compose.onNodeWithText("Work key").performClick()
        compose.onNodeWithText(ADD_KEY).performClick()
        compose.waitForIdle()
        assertEquals(listOf("key"), tapped)
    }

    private fun card(rename: suspend (String, String) -> String? = { _, _ -> null }) = compose.setContent {
        val scope = rememberCoroutineScope()
        Column {
            AccountsCard(
                accounts = listOf(work, desk),
                onUse = { tapped += "use $it" },
                onRename = rename,
                onRemove = { tapped += "remove $it" },
                onAddKey = { tapped += "key" },
                onAddGateway = { tapped += "gateway" },
                launch = { block -> scope.launch { block() } },
            )
        }
    }

    @Test
    fun removingAsksFirst() {
        card()
        compose.onNodeWithContentDescription("Options for Work key").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Remove “Work key”?").assertExists()
        assertEquals(emptyList<String>(), tapped)
        compose.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("remove 1"), tapped)
    }

    @Test
    fun aRefusedNameKeepsTheDialogOpenAndSaysWhy() {
        card { id, name -> if (name == "bad") "Choose another name." else null.also { tapped += "$id is $name" } }
        compose.onNodeWithContentDescription("Options for Desk").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("bad")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Choose another name.").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("Studio desk")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("2 is Studio desk"), tapped)
        compose.onNodeWithText("Rename this account").assertDoesNotExist()
    }

    @Test
    fun bothWaysToAddAreInTheList() {
        card()
        compose.onNodeWithText(ADD_KEY).performClick()
        compose.onNodeWithText(ADD_GATEWAY).performClick()
        compose.onNodeWithText("Desk").performClick()
        assertEquals(listOf("key", "gateway", "use 2"), tapped)
    }
}
