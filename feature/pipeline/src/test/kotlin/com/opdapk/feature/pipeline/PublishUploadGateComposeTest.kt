package com.opdapk.feature.pipeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.theme.OpdTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "Upload for real" must say it needs a passing Verify before the confirmation dialog, not refuse
 * after the person confirmed. The rule itself is [PipelineUiState.verifiedForUpload]; this pins that
 * the button reads it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PublishUploadGateComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private fun show(
        verify: StepState,
        selection: PipelineSelection = PipelineSelection(assetId = "src-1", platformId = "vimeo"),
    ) {
        val state = PipelineUiState(
            loadingPlatforms = false,
            platforms = listOf(vimeo()),
            assets = listOf(sourceVideo()),
            selection = selection,
            verify = verify,
        )
        compose.setContent {
            OpdTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublishStep(
                        state = state,
                        onSurface = {},
                        onPrivacy = {},
                        onDryRun = {},
                        onExecute = {},
                        onShare = {},
                        onAcknowledge = {},
                        onDismissDisclosure = {},
                    )
                }
            }
        }
    }

    @Test
    fun `without a passing verify the real upload is off and says why`() {
        show(verify = StepState())

        compose.onNodeWithText("Upload for real").performScrollTo().assertIsNotEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Upload for real?").assertDoesNotExist()
        compose.onNodeWithText("Run Verify", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a passing verify of this file opens the confirmation`() {
        val passed = succeeded(PipelineGateway.VERIFY)
        show(verify = StepState(jobId = passed.id, job = passed, assetId = "src-1"))

        compose.onNodeWithText("Upload for real").performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Upload for real?").assertIsDisplayed()
    }

    @Test
    fun `without an attached metadata document the note names typed title and description`() {
        show(
            verify = StepState(),
            selection = PipelineSelection(
                assetId = "src-1",
                platformId = "vimeo",
                title = "Harbour",
                description = "A dusk sail",
            ),
        )

        compose.onNodeWithText("from the Metadata fields", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("carries no description", substring = true).assertDoesNotExist()
    }
}
