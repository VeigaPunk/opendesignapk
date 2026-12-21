package com.opdapk.shell

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult

/** Longest message a snackbar may show; a gateway message that runs longer is cut with an ellipsis. */
private const val MAX_MESSAGE_LENGTH = 160
private val WHITESPACE_RUN = Regex("\\s+")

/**
 * The one way the app shows a transient message. Every caller goes through this so wording length,
 * duration and the action contract stay identical across the shell and the screens it hosts.
 *
 * A message is trimmed, collapsed to a single line of whitespace and cut at [MAX_MESSAGE_LENGTH];
 * an action label is only offered when [onAction] is supplied, so a snackbar can never carry a dead
 * button. Returns the [SnackbarResult] of the show.
 */
suspend fun SnackbarHostState.showMessage(
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    duration: SnackbarDuration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
): SnackbarResult {
    val text = message.replace(WHITESPACE_RUN, " ").trim()
    if (text.isEmpty()) return SnackbarResult.Dismissed
    val shown = if (text.length > MAX_MESSAGE_LENGTH) text.take(MAX_MESSAGE_LENGTH - 1).trimEnd() + "…" else text
    val label = actionLabel?.takeIf { onAction != null }
    val result = showSnackbar(message = shown, actionLabel = label, withDismissAction = false, duration = duration)
    if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
    return result
}
