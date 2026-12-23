package com.opdapk.nav

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.model.DesignRoute
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Each area keeps its own place while another one is shown, and nothing piles up behind it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AreaNavigationTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var nav: NavHostController

    private fun showPaired() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(navController = nav, startDestination = StartRoute::class) {
                composable<StartRoute> { Text("start") }
                composable<OnboardingRoute> { Text("onboarding") }
                composable<LicensesRoute> { Text("detail") }
                composable<StudioRoute> { Text("studio") }
                composable<DesignRoute> { Text("design") }
                composable<PipelineRoute> { Text("pipeline") }
                composable<LibraryRoute> { Text("library") }
            }
        }
        on { startOver(StudioRoute()) }
    }

    private fun on(action: NavHostController.() -> Unit) {
        compose.runOnIdle { nav.action() }
        compose.waitForIdle()
    }

    private fun area(): ShellArea? = nav.currentDestination?.area()

    private fun entryId(): String? = nav.currentBackStackEntry?.id

    @Test
    fun anAreaComesBackAsTheSameEntry() {
        showPaired()
        val studio = entryId()
        ShellArea.entries.filter { it != ShellArea.STUDIO }.forEach { other ->
            on { navigateToArea(other) }
            assertEquals(other, area())
            assertNull(nav.previousBackStackEntry)
            on { navigateToArea(ShellArea.STUDIO) }
            assertEquals(studio, entryId())
        }
    }

    @Test
    fun anAreaReopensItsDetailScreen() {
        showPaired()
        on { navigateToArea(ShellArea.DESIGN) }
        on { navigate(LicensesRoute) }
        val detail = entryId()
        on { navigate(LibraryRoute()) }
        on { navigateToArea(ShellArea.STUDIO) }
        assertEquals(ShellArea.STUDIO, area())

        on { navigateToArea(ShellArea.DESIGN) }
        assertEquals(detail, entryId())
        on { popBackStack() }
        assertEquals(ShellArea.DESIGN, area())
    }

    @Test
    fun aLinkIntoAnotherAreaDoesNotTakeItsPlace() {
        showPaired()
        val studio = entryId()
        on { navigate(PipelineRoute(assetId = "clip")) }
        on { navigateToArea(ShellArea.STUDIO) }
        assertEquals(studio, entryId())
        assertNull(nav.previousBackStackEntry)
    }

    @Test
    fun anotherAccountKeepsTheFormAndForgetsTheOldProjects() {
        showPaired()
        val studio = entryId()
        on { navigateToArea(ShellArea.DESIGN) }
        val design = entryId()
        on { navigateToArea(ShellArea.STUDIO) }
        on { accountChanged() }
        assertEquals(studio, entryId())

        on { navigateToArea(ShellArea.DESIGN) }
        val fresh = entryId()
        assertNotEquals(design, fresh)
        on { accountChanged() }
        assertEquals(ShellArea.DESIGN, area())
        assertNotEquals(fresh, entryId())

        // A screen outside the areas, such as Settings, gives way.
        on { navigate(LicensesRoute) }
        on { accountChanged() }
        assertEquals(ShellArea.STUDIO, area())
        assertNull(nav.previousBackStackEntry)
    }

    @Test
    fun startingOverForgetsWhatTheAreasKept() {
        showPaired()
        on { navigateToArea(ShellArea.DESIGN) }
        val design = entryId()
        on { navigateToArea(ShellArea.LIBRARY) }
        on { startOver(OnboardingRoute) }
        assertNull(nav.previousBackStackEntry)

        on { startOver(StudioRoute()) }
        on { navigateToArea(ShellArea.DESIGN) }
        assertEquals(ShellArea.DESIGN, area())
        assertNotEquals(design, entryId())
    }
}
