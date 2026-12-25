package com.opdcode.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opdcode.licenses.LicensesScreen
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Messages
import com.opdcode.ui.keys.KeyEditScreen
import com.opdcode.ui.keys.KeysScreen
import com.opdcode.ui.projects.NewProjectScreen
import com.opdcode.ui.projects.ProjectsScreen
import com.opdcode.ui.settings.SettingsScreen
import com.opdcode.ui.workspace.VersionsScreen
import com.opdcode.ui.workspace.WorkspaceScreen
import kotlinx.coroutines.launch

@Composable
fun CoderApp(requestedProject: String?, onRequestHandled: () -> Unit) {
    val graph = LocalGraph.current
    val navigator = rememberNavigator {
        if (graph.keys.keys.value.isEmpty() && graph.projects.projects.value.isEmpty()) Screen.Welcome else Screen.Projects
    }
    LaunchedEffect(requestedProject) {
        if (requestedProject != null) {
            if (graph.projects.get(requestedProject) != null) navigator.reset(Screen.Projects, Screen.Workspace(requestedProject))
            onRequestHandled()
        }
    }

    val scope = rememberCoroutineScope()
    val messages = remember {
        val host = SnackbarHostState()
        Messages(host) { text ->
            scope.launch {
                host.currentSnackbarData?.dismiss()
                host.showSnackbar(text)
            }
        }
    }
    val saved = rememberSaveableStateHolder()
    // A screen that was closed starts fresh the next time.
    val known = remember { mutableSetOf<String>() }
    LaunchedEffect(navigator.stack) {
        val open = navigator.stack.map { it.toString() }.toSet()
        (known - open).forEach { saved.removeState(it) }
        known.clear()
        known += open
    }

    BackHandler(enabled = navigator.canGoBack) { navigator.back() }
    CompositionLocalProvider(LocalMessages provides messages) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box {
                AnimatedContent(
                    targetState = navigator.stack,
                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) },
                    contentKey = { it.last() },
                    label = "screen",
                ) { stack ->
                    saved.SaveableStateProvider(stack.last().toString()) { Show(stack.last(), navigator) }
                }
                SnackbarHost(
                    messages.host,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 72.dp),
                )
            }
        }
    }
}

@Composable
private fun Show(screen: Screen, navigator: Navigator) {
    val back = navigator::back
    when (screen) {
        Screen.Welcome -> KeyEditScreen(
            keyId = null, firstRun = true, onBack = null,
            onSaved = { navigator.reset(Screen.Projects, Screen.NewProject) }, onSkip = { navigator.reset(Screen.Projects) },
        )
        Screen.Projects -> ProjectsScreen(
            onOpen = { navigator.open(Screen.Workspace(it)) }, onNew = { navigator.open(Screen.NewProject) },
            onSettings = { navigator.open(Screen.Settings) }, onKeys = { navigator.open(Screen.Keys) },
        )
        Screen.NewProject -> NewProjectScreen(
            onBack = back, onCreated = { navigator.reset(Screen.Projects, Screen.Workspace(it)) },
            onAddKey = { navigator.open(Screen.EditKey(null)) },
        )
        is Screen.Workspace -> WorkspaceScreen(screen.projectId, navigator)
        is Screen.Versions -> VersionsScreen(screen.projectId, back)
        Screen.Keys -> KeysScreen(onBack = back, onAdd = { navigator.open(Screen.EditKey(null)) }, onEdit = { navigator.open(Screen.EditKey(it)) })
        is Screen.EditKey -> KeyEditScreen(keyId = screen.keyId, firstRun = false, onBack = back, onSaved = back, onSkip = null)
        Screen.Settings -> SettingsScreen(onBack = back, onKeys = { navigator.open(Screen.Keys) }, onLicences = { navigator.open(Screen.Licences) })
        Screen.Licences -> LicensesScreen(onBack = back)
    }
}
