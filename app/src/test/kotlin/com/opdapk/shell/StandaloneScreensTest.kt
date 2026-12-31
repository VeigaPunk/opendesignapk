package com.opdapk.shell

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.NeedsGatewayState
import com.opdapk.core.designsystem.components.StandaloneMode
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ShellArea
import com.opdapk.onboarding.NoAccountYet
import com.opdapk.onboarding.OnboardingScreen
import com.opdapk.settings.cloudStateLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the frame and the first screen say to a phone that works without a gateway. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class StandaloneScreensTest {

    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()
    private val mode = StandaloneMode(pairGateway = { tapped += "pair" }, openWeb = { tapped += "web" })

    private fun shell(state: ConnectionState, standalone: StandaloneMode?) = compose.setContent {
        CompositionLocalProvider(LocalStandaloneMode provides standalone) {
            OpdShell(
                area = ShellArea.STUDIO,
                connection = state,
                connectionMessage = null,
                snackbar = SnackbarHostState(),
                onAreaSelected = {},
                onOpenSettings = {},
                onRetry = { tapped += "retry" },
                onPairAgain = { tapped += "pair again" },
                onNewKey = { tapped += "new key" },
            ) { Text("content") }
        }
    }

    @Test
    fun aRefusedKeyAsksForANewOne() {
        shell(ConnectionState.UNAUTHORIZED, mode)
        compose.onNodeWithText("Open Design did not accept your key").assertExists()
        compose.onNodeWithText("New key").performClick()
        assertEquals(listOf("new key"), tapped)
    }

    @Test
    fun offlineSaysWhatIsStillThere() {
        shell(ConnectionState.OFFLINE, mode)
        compose.onNodeWithText("Offline — showing what is on this phone").assertExists()
        compose.onNodeWithText("Reconnect").performClick()
        assertEquals(listOf("retry"), tapped)
    }

    @Test
    fun aGatewayKeepsItsOwnWords() {
        shell(ConnectionState.UNAUTHORIZED, null)
        compose.onNodeWithText("This device lost access — pair it again").assertExists()
        compose.onNodeWithText("Pair").performClick()
        assertEquals(listOf("pair again"), tapped)
    }

    @Test
    fun anAreaThatNeedsAGatewayOffersBothWaysForward() {
        compose.setContent { NeedsGatewayState(title = "Pipeline needs a gateway", message = "Why.", mode = mode) }
        compose.onNodeWithText("Pair a gateway").performScrollTo().performClick()
        compose.onNodeWithText("Use Open Design on the web").performScrollTo().performClick()
        assertEquals(listOf("pair", "web"), tapped)
    }

    @Test
    fun theFirstScreenOffersEveryWayIn() {
        compose.setContent {
            OnboardingScreen(
                onScan = { tapped += "scan" },
                onManual = { tapped += "manual" },
                onUseKey = { tapped += "key" },
                onOpenCloud = { tapped += "web" },
            )
        }
        listOf(
            "Scan the pairing code",
            "Enter the address instead",
            "Use an Open Design key",
            "Use Open Design on the web",
        ).forEach { compose.onNodeWithText(it).performScrollTo().performClick() }
        assertEquals(listOf("scan", "manual", "key", "web"), tapped)
    }

    @Test
    fun theSignUpLinkSaysWhatItIsAndWhichPlanTheAppNeeds() {
        compose.setContent { NoAccountYet(onSignUp = { tapped += "sign up" }) }
        compose.onNodeWithText("affiliate link", substring = true).assertExists()
        compose.onNodeWithText("Go Plus", substring = true).assertExists()
        compose.onNodeWithText("No account yet? Create one").performClick()
        assertEquals(listOf("sign up"), tapped)
    }

    @Test
    fun theKeysStateIsNotCalledAPairing() {
        ConnectionState.entries.forEach { state ->
            assertEquals(false, cloudStateLabel(state).contains("pair", ignoreCase = true))
        }
    }
}
