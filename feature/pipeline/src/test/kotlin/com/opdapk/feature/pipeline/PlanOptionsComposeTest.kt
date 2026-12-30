package com.opdapk.feature.pipeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.theme.OpdTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PlanOptionsComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private fun show(selection: PipelineSelection) {
        val state = PipelineUiState(
            loadingPlatforms = false,
            platforms = listOf(vimeo()),
            assets = listOf(sourceVideo()),
            selection = selection,
        )
        compose.setContent {
            OpdTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PlanOptions(state, onFrame = {}, onFit = {}, onClip = { _, _, _ -> }, onPoster = { _, _ -> })
                }
            }
        }
    }

    @Test
    fun `an invalid poster time shows an inline error`() {
        show(PipelineSelection(assetId = "src-1", platformId = "vimeo", posterEnabled = true, posterAt = ""))

        compose.onNodeWithText("A poster frame needs a time of 0 or more seconds.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `a valid poster time shows no inline error`() {
        show(PipelineSelection(assetId = "src-1", platformId = "vimeo", posterEnabled = true, posterAt = "2"))

        compose.onNodeWithText("A poster frame needs a time of 0 or more seconds.").assertDoesNotExist()
    }

    @Test
    fun `a switched-off poster shows no inline error for invalid text`() {
        show(PipelineSelection(assetId = "src-1", platformId = "vimeo", posterEnabled = false, posterAt = ""))

        compose.onNodeWithText("A poster frame needs a time of 0 or more seconds.").assertDoesNotExist()
    }
}
