package com.opdcode.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import com.opdapk.core.connect.Service
import com.opdcode.licenses.LicensesScreen
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Messages
import com.opdcode.ui.connect.ConnectionScreen
import com.opdcode.ui.connect.ConnectionsScreen
import com.opdcode.ui.connect.FromDriveScreen
import com.opdcode.ui.connect.FromGitHubScreen
import com.opdcode.ui.connect.PushScreen
import com.opdcode.ui.connect.SaveToDriveScreen
import com.opdcode.ui.keys.KeyEditScreen
import com.opdcode.ui.keys.KeysScreen
import com.opdcode.ui.own.OwnCodeScreen
import com.opdcode.ui.projects.HomeScreen
import com.opdcode.ui.settings.SettingsScreen
import com.opdcode.ui.settings.VoiceScreen
import com.opdcode.ui.settings.WebSearchScreen
import com.opdcode.ui.skills.EditSkillScreen
import com.opdcode.ui.skills.OfferScreen
import com.opdcode.ui.skills.SkillsScreen
import com.opdcode.ui.workspace.ReviewScreen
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
            graph.projects.get(requestedProject)?.let { project ->
                // A thread opens on top of its project, so that back leads there.
                navigator.reset(*listOfNotNull(Screen.Projects, project.thread?.let { Screen.Workspace(it.parent) }, Screen.Workspace(requestedProject)).toTypedArray())
            }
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
                    // A deeper screen comes in from the right and leaves the same way.
                    transitionSpec = {
                        val way = if (targetState.size >= initialState.size) 1 else -1
                        (fadeIn(tween(220)) + slideInHorizontally(tween(280)) { way * it / 12 }) togetherWith
                            (fadeOut(tween(120)) + slideOutHorizontally(tween(280)) { -way * it / 24 })
                    },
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
            onSaved = { navigator.reset(Screen.Projects) }, onSkip = { navigator.reset(Screen.Projects) },
        )
        Screen.Projects -> HomeScreen(
            onOpen = { navigator.open(Screen.Workspace(it)) }, onSettings = { navigator.open(Screen.Settings) },
            onKeys = { navigator.open(Screen.Keys) }, onAddKey = { navigator.open(Screen.EditKey(null)) },
            onGitHub = { navigator.open(Screen.FromGitHub) }, onDrive = { navigator.open(Screen.FromDrive(null)) },
            onSkills = { navigator.open(Screen.Skills) },
        )
        is Screen.Workspace -> WorkspaceScreen(screen.projectId, navigator)
        is Screen.Versions -> VersionsScreen(screen.projectId, back)
        is Screen.Review -> ReviewScreen(screen.threadId, navigator)
        Screen.Keys -> KeysScreen(onBack = back, onAdd = { navigator.open(Screen.EditKey(null)) }, onEdit = { navigator.open(Screen.EditKey(it)) })
        is Screen.EditKey -> KeyEditScreen(keyId = screen.keyId, firstRun = false, onBack = back, onSaved = back, onSkip = null)
        Screen.Settings -> SettingsScreen(
            onBack = back, onKeys = { navigator.open(Screen.Keys) }, onConnections = { navigator.open(Screen.Connections) },
            onSkills = { navigator.open(Screen.Skills) }, onWebSearch = { navigator.open(Screen.WebSearch) }, onVoice = { navigator.open(Screen.VoiceTyping) },
            onOwnCode = { navigator.open(Screen.OwnCode) }, onLicences = { navigator.open(Screen.Licences) },
        )
        Screen.WebSearch -> WebSearchScreen(onBack = back, onAddPass = { navigator.open(Screen.EditKey(null)) })
        Screen.Skills -> SkillsScreen(
            onBack = back, onNew = { navigator.open(Screen.EditSkill(null)) }, onEdit = { navigator.open(Screen.EditSkill(it)) }, onOffer = { navigator.open(Screen.Offer(it)) },
        )
        is Screen.EditSkill -> EditSkillScreen(screen.name, back) { navigator.open(Screen.Offer(it)) }
        is Screen.Offer -> OfferScreen(screen.offer, back) {
            navigator.back()
            // The empty form that the link was pasted into has done its work.
            if (navigator.current == Screen.EditSkill(null)) navigator.back()
        }
        Screen.VoiceTyping -> VoiceScreen(back)
        Screen.OwnCode -> OwnCodeScreen(back, onConnect = { navigator.open(Screen.Connection(Service.GITHUB)) }) { navigator.reset(Screen.Projects, Screen.Workspace(it)) }
        Screen.Licences -> LicensesScreen(onBack = back)
        Screen.Connections -> ConnectionsScreen(back) { navigator.open(Screen.Connection(it)) }
        is Screen.Connection -> ConnectionScreen(screen.service, back)
        is Screen.Push -> PushScreen(screen.projectId, back)
        is Screen.SaveToDrive -> SaveToDriveScreen(screen.projectId, back)
        Screen.FromGitHub -> FromGitHubScreen({ navigator.reset(Screen.Projects, Screen.Workspace(it)) }, back)
        is Screen.FromDrive -> FromDriveScreen(screen.projectId, { navigator.reset(Screen.Projects, Screen.Workspace(it)) }, back)
    }
}
