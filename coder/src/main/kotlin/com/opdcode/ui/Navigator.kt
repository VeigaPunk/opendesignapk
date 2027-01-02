package com.opdcode.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opdapk.core.connect.Service
import com.opdcode.engine.net.AppJson
import com.opdcode.engine.skills.SkillOffer
import kotlinx.serialization.Serializable

@Serializable
sealed interface Screen {
    @Serializable data object Welcome : Screen
    @Serializable data object Projects : Screen
    @Serializable data class Workspace(val projectId: String) : Screen
    @Serializable data class Versions(val projectId: String) : Screen

    /** What a thread changed. */
    @Serializable data class Review(val threadId: String) : Screen
    @Serializable data object Keys : Screen
    @Serializable data class EditKey(val keyId: String?) : Screen
    @Serializable data object Settings : Screen
    @Serializable data object WebSearch : Screen
    @Serializable data object Skills : Screen

    /** A new skill without [name]. */
    @Serializable data class EditSkill(val name: String?) : Screen
    @Serializable data class Offer(val offer: SkillOffer) : Screen
    @Serializable data object VoiceTyping : Screen
    @Serializable data object Licences : Screen
    @Serializable data object OwnCode : Screen
    @Serializable data object Connections : Screen
    @Serializable data class Connection(val service: Service) : Screen
    @Serializable data class Push(val projectId: String) : Screen
    @Serializable data class SaveToDrive(val projectId: String) : Screen
    @Serializable data object FromGitHub : Screen

    /** Into the project, or as a new one without [projectId]. */
    @Serializable data class FromDrive(val projectId: String?) : Screen
}

/** The screens on top of each other. Never empty. */
class Navigator(initial: List<Screen>) {
    var stack by mutableStateOf(initial)
        private set

    val current: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    fun open(screen: Screen) {
        if (screen != current) stack = stack + screen
    }

    fun back() {
        if (canGoBack) stack = stack.dropLast(1)
    }

    /** Replaces everything, for the end of a flow that should not be walked back into. */
    fun reset(vararg screens: Screen) {
        stack = screens.toList()
    }

    companion object {
        val Saver = Saver<Navigator, String>(
            save = { AppJson.encodeToString(it.stack) },
            restore = { text -> runCatching { AppJson.decodeFromString<List<Screen>>(text) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let(::Navigator) },
        )
    }
}

@Composable
fun rememberNavigator(first: () -> Screen): Navigator =
    rememberSaveable(saver = Navigator.Saver) { Navigator(listOf(first())) }
