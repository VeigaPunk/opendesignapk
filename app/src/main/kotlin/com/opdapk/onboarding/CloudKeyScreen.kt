package com.opdapk.onboarding

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Connects this phone to Open Design Cloud with the person's own key: where to get one, a field to
 * paste it into, and a free check before it is stored.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudKeyScreen(
    onOpenConsole: () -> Unit,
    onSignUp: () -> Unit,
    onConnected: (message: String?) -> Unit,
    onBack: () -> Unit,
    replacing: String? = null,
) {
    val graph = LocalAppGraph.current
    val model: CloudKeyViewModel = viewModel { CloudKeyViewModel(graph.gateway, replacing) }
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var shown by remember { mutableStateOf(false) }

    if (shown) KeepOffScreenshots()
    LaunchedEffect(model.connected) {
        if (model.connected) {
            onConnected(model.consumeConnected())
        }
    }

    fun submit() {
        if (!model.canSubmit) return
        // The keyboard would cover the answer, which appears under the field.
        keyboard?.hide()
        model.connect()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = opdTopBarExpandedHeight(),
                colors = opdTopBarColors(scrolled = scroll.canScrollBackward),
                title = {
                    Text("Add an Open Design key", maxLines = 2, modifier = Modifier.semantics { heading() })
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(scroll)
                .padding(horizontal = OpdSpacing.xl, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Text(
                text = "Sign in to the Cloud Console in your browser, create a key under API keys and copy it. " +
                    "Then come back and paste it here.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Button(
                onClick = onOpenConsole,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text("Open the Cloud Console") }
            Text(
                text = "This app never asks for your Open Design password. What you generate is charged to the " +
                    "account the key belongs to.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Someone who replaces a key has an account already.
            if (replacing == null) NoAccountYet(onSignUp)
            // The clipboard is read on this tap and never before it.
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val clip = clipboard.getClipEntry()?.clipData
                        model.paste(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
                    }
                },
                enabled = !model.checking,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text("Paste the key") }
            OutlinedTextField(
                value = model.key,
                onValueChange = model::setKeyText,
                label = { Text("API key") },
                singleLine = true,
                isError = model.error != null,
                visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { shown = !shown }) {
                        Icon(
                            imageVector = if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (shown) "Hide the key" else "Show the key",
                        )
                    }
                },
                supportingText = { Text("Checked with Open Design, then kept encrypted on this phone.") },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
            model.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
            Button(
                enabled = model.canSubmit,
                onClick = ::submit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .semantics { if (model.checking) stateDescription = "Checking the key" },
            ) {
                if (model.checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = OpdSpacing.sm).size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    when {
                        model.checking -> "Checking…"
                        model.canRetry -> "Try again"
                        else -> "Connect"
                    },
                )
            }
            Text(
                text = "Design projects, Pipeline and publishing still need a gateway on your computer. " +
                    "You can pair one in Settings and switch between them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** For a person who has no Open Design account: which plan this app needs, and the maker's referral link, named as one. */
@Composable
internal fun NoAccountYet(onSignUp: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = onSignUp,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("No account yet? Create one") }
        Text(
            text = "Pictures, video and sound start at the Go Plus plan; the smaller Go plan covers text models only. " +
                "This is an affiliate link: the maker of this app earns a commission if you subscribe. " +
                "It costs you nothing extra, and the app works the same without it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Keeps a key that is shown in plain text out of screenshots and the recent-apps preview. */
@Composable
private fun KeepOffScreenshots() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/**
 * The typed key and its check. The key lives in memory only: it is not in the saved state, which
 * Android writes to disk, and it is dropped as soon as the service has accepted it.
 */
internal class CloudKeyViewModel(
    private val gateway: GatewayRepository,
    /** The saved key that the new one takes the place of, or null to add one. */
    private val replacing: String? = null,
) : ViewModel() {

    var key by mutableStateOf("")
        private set

    var checking by mutableStateOf(false)
        private set

    var connected by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** The check did not get through, so the same key is worth sending again. */
    var canRetry by mutableStateOf(false)
        private set

    val canSubmit: Boolean get() = !checking && !connected && key.isNotBlank()

    private var check: Job? = null
    private var message: String? = null

    fun setKeyText(text: String) {
        check?.cancel()
        check = null
        checking = false
        key = text.trim()
        error = null
        canRetry = false
    }

    /** Fills the field with what the person chose to paste; it is checked only when they connect. */
    fun paste(text: String?) {
        if (text.isNullOrBlank()) {
            error = "There is nothing to paste yet. Copy the key in the Cloud Console first."
        } else {
            setKeyText(text)
        }
    }

    fun connect() {
        if (!canSubmit) return
        checking = true
        error = null
        canRetry = false
        check = viewModelScope.launch {
            val result = gateway.connectCloud(key, replacing)
            checking = false
            result.fold(
                onSuccess = { saved ->
                    key = ""
                    message = when {
                        saved.alreadySaved -> "That key was already saved. Now using “${saved.connection.name}”."
                        gateway.saved.value.items.size > 1 -> "Now using “${saved.connection.name}”."
                        else -> null
                    }
                    connected = true
                },
                onFailure = { failure ->
                    canRetry = (failure as? GatewayException)?.retryable == true
                    error = failure.message?.takeIf { it.isNotBlank() } ?: "The key could not be checked."
                },
            )
        }
    }

    /** Acknowledges the navigation [connected] asked for and returns what to say after it, if anything. */
    fun consumeConnected(): String? {
        connected = false
        return message.also { message = null }
    }
}
