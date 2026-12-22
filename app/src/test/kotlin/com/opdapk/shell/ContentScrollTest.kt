package com.opdapk.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The top bar is raised only while the screen under it is scrolled, whichever screen that is. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ContentScrollTest {

    @get:Rule
    val compose = createComposeRule()

    private val scroll = ContentScroll()
    private var tab by mutableStateOf("list")

    private fun show() = compose.setContent {
        ContentScrollHost(scroll, Modifier.fillMaxSize()) {
            // Keeps each tab's position while it is away, as the navigation back stack does.
            val holder = rememberSaveableStateHolder()
            holder.SaveableStateProvider(tab) { Tab(tab) }
        }
    }

    @Composable
    private fun Tab(name: String) = when (name) {
        "list" -> LazyColumn(Modifier.fillMaxSize().testTag("list")) { items(100) { Text("Row $it") } }
        "page" -> Column(Modifier.fillMaxSize().testTag("page").verticalScroll(rememberScrollState())) {
            Box(Modifier.height(5000.dp))
        }
        else -> Text("Nothing to scroll")
    }

    private fun scrolled(): Boolean = compose.runOnIdle { scroll.isScrolled }

    @Test
    fun followsTheListUpAndBackDown() {
        show()
        assertFalse(scrolled())
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        assertTrue(scrolled())
        repeat(4) { compose.onNodeWithTag("list").performTouchInput { swipeDown() } }
        assertFalse(scrolled())
    }

    @Test
    fun anotherTabStartsFlatAndTheScrolledOneComesBackRaised() {
        show()
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        assertTrue(scrolled())

        tab = "page"
        assertFalse(scrolled())
        compose.onNodeWithTag("page").performTouchInput { swipeUp() }
        assertTrue(scrolled())

        tab = "empty"
        assertFalse(scrolled())

        tab = "list"
        assertTrue(scrolled())
        tab = "page"
        assertTrue(scrolled())
    }

    @Test
    fun aRegionUnderAnotherOrOffScreenDoesNotCount() {
        val below = region(Rect(0f, 0f, 400f, 800f))
        val above = region(Rect(0f, 0f, 400f, 800f))
        assertEquals(listOf(above), listOf(below, above).uncovered())

        val left = region(Rect(0f, 0f, 200f, 800f))
        val right = region(Rect(200f, 0f, 400f, 800f))
        assertEquals(listOf(left, right), listOf(left, right).uncovered())

        assertEquals(emptyList<ScrollRegion>(), listOf(region(Rect.Zero)).uncovered())
    }

    @Test
    fun aReversedListIsAtItsTopAtTheEnd() {
        assertTrue(ScrollAxisRange({ 0f }, { 100f }, reverseScrolling = true).isAwayFromTop())
        assertFalse(ScrollAxisRange({ 100f }, { 100f }, reverseScrolling = true).isAwayFromTop())
    }

    private fun region(bounds: Rect) = ScrollRegion(bounds, ScrollAxisRange({ 0f }, { 0f }))
}
