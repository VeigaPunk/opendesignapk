package androidx.activity.compose

import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** A swipe from the edge of the screen. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Suppress("DEPRECATION")
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(enabled, onBack)

class ManagedActivityResultLauncher<I, O> internal constructor(private val contract: ActivityResultContract<I, O>, private val done: (O) -> Unit) {
    fun launch(input: I) = contract.start(input, done)
}

@Composable
fun <I, O> rememberLauncherForActivityResult(contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): ManagedActivityResultLauncher<I, O> {
    val now by rememberUpdatedState(onResult)
    return remember { ManagedActivityResultLauncher(contract) { now(it) } }
}
