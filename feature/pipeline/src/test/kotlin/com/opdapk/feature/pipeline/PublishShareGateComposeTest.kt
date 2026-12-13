package com.opdapk.feature.pipeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.Disclosure
import com.opdapk.core.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The share button must route a synthetic asset into the disclosure sheet instead of starting the
 * share. [DisclosureGateTest] pins the state behind [PipelineUiState.disclosurePending]; this pins
 * that the button actually consults it, which is the half a state test cannot see.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PublishShareGateComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private val vimeo = Platform(
        id = "vimeo",
        name = "Vimeo",
        disclosure = Disclosure(operatorStep = "Tick 'Includes AI-generated content that appears real'."),
    )

    private val synthetic = Asset(
        id = "as_1",
        kind = AssetKind.VIDEO,
        name = "clip.mp4",
        origin = AssetOrigin.UPLOAD,
        synthetic = true,
    )

    private fun state(acknowledged: Boolean) = PipelineUiState(
        loadingPlatforms = false,
        platforms = listOf(vimeo),
        assets = listOf(synthetic),
        selection = PipelineSelection(assetId = synthetic.id, platformId = vimeo.id),
        acknowledged = acknowledged,
    )

    private fun show(acknowledged: Boolean, onShare: () -> Unit) {
        val state = state(acknowledged)
        compose.setContent {
            OpdTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublishStep(
                        state = state,
                        onSurface = {},
                        onPrivacy = {},
                        onDryRun = {},
                        onExecute = {},
                        onShare = onShare,
                        onAcknowledge = {},
                        onDismissDisclosure = {},
                    )
                }
            }
        }
    }

    @Test
    fun `an unacknowledged asset does not start the share`() {
        var shares = 0
        show(acknowledged = false) { shares++ }

        compose.onNodeWithText("Open the share sheet").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("the share must wait for the acknowledgement", 0, shares)
    }

    @Test
    fun `an acknowledged asset starts the share`() {
        var shares = 0
        show(acknowledged = true) { shares++ }

        compose.onNodeWithText("Open the share sheet").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("an acknowledged asset shares straight away", 1, shares)
    }
}
