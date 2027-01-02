package com.opdapk.settings

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A connection's page, where a token is typed, ends right at the top edge of the keyboard. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class ConnectionsKeyboardTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theKeyboardLeavesNoEmptyBand() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            Page("GitHub", onBack = {}) { Text("content") }
        }
        val keyboard = 600
        compose.runOnUiThread {
            view.rootView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
                    .setVisible(WindowInsets.Type.ime(), true).build(),
            )
        }
        compose.waitForIdle()
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        val page = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.bottom
        assertEquals(window - keyboard, page, 1f)
    }
}
