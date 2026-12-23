package com.opdcode.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opdcode.engine.net.AppJson
import kotlinx.serialization.Serializable

@Serializable
sealed interface Screen {
    @Serializable data object Welcome : Screen
    @Serializable data object Projects : Screen
    @Serializable data object NewProject : Screen
    @Serializable data class Workspace(val projectId: String) : Screen
    @Serializable data class Versions(val projectId: String) : Screen
    @Serializable data object Keys : Screen
    @Serializable data class EditKey(val keyId: String?) : Screen
    @Serializable data object Settings : Screen
    @Serializable data object Licences : Screen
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
