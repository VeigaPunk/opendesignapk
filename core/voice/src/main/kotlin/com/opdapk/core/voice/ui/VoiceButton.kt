package com.opdapk.core.voice.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.Echo
import com.opdapk.core.voice.Languages
import com.opdapk.core.voice.LocalVoice
import com.opdapk.core.voice.Stage
import com.opdapk.core.voice.Voice
import com.opdapk.core.voice.continued

/**
 * The microphone of a text field: what is said appears behind [text] while the person speaks. Typing, or sending
 * the text, ends the dictation. A long press opens the languages. Nothing is shown where there is no voice typing.
 */
@Composable
fun VoiceButton(text: String, onText: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val voice = LocalVoice.current ?: return
    Microphone(voice, text, onText, enabled, modifier)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Microphone(voice: Voice, text: String, onText: (String) -> Unit, enabled: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val owner = remember(voice) { Any() }
    val current by voice.hearing.collectAsState()
    val heard = current?.takeIf { it.owner === owner }
    val now by rememberUpdatedState(text)
    val write by rememberUpdatedState(onText)
    var before by remember { mutableStateOf("") }
    var echo by remember { mutableStateOf<Echo?>(null) }
    var sheet by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var refused by remember { mutableStateOf(false) }

    fun listen() {
        before = now
        echo = Echo(now)
        voice.start(owner)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refused = !granted
        if (granted) listen() else sheet = true
    }
    fun begin() {
        problem = null
        when {
            !voice.languages.state.value.ready -> sheet = true
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> ask.launch(Manifest.permission.RECORD_AUDIO)
            else -> listen()
        }
    }

    LaunchedEffect(text) { if (echo?.saw(text) == false) voice.drop(owner) }
    LaunchedEffect(heard?.text, heard?.stage) {
        if (heard == null) return@LaunchedEffect
        val whole = continued(before, heard.text)
        if (heard.text.isNotEmpty() && whole != now) {
            echo?.wrote(whole)
            write(whole)
        }
        if (heard.stage == Stage.DONE || heard.stage == Stage.FAILED) {
            problem = heard.problem
            if (problem != null) sheet = true
            echo = null
            voice.drop(owner)
        }
    }
    LaunchedEffect(enabled) { if (!enabled) voice.stop(owner) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, owner) {
        // Android hands no sound to an app that is not in front.
        val watch = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) voice.stop(owner) }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            voice.drop(owner)
        }
    }

    val listening = heard?.stage == Stage.LISTENING
    val finishing = heard?.stage == Stage.FINISHING
    if (listening) KeepScreenOn()
    val scheme = MaterialTheme.colorScheme
    val level by animateFloatAsState(if (listening) heard?.level ?: 0f else 0f, label = "level")
    Box(
        modifier.size(OpdSpacing.touchTarget).clip(CircleShape)
            .combinedClickable(
                enabled = enabled && !finishing, role = Role.Button, onLongClickLabel = "Choose the language", onLongClick = { sheet = true },
                onClickLabel = if (listening) "Stop" else "Speak",
            ) { if (listening) voice.stop(owner) else begin() }
            .semantics {
                contentDescription = if (listening) "Stop listening" else "Speak"
                if (listening) stateDescription = "Listening in ${Languages.label(heard?.code.orEmpty())}"
            }
            .drawBehind {
                if (listening) {
                    drawCircle(scheme.primary.copy(alpha = 0.25f), size.minDimension * (0.36f + 0.14f * level))
                    drawCircle(scheme.primary, size.minDimension * 0.36f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            finishing -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            listening -> Icon(Icons.Outlined.Stop, contentDescription = null, tint = scheme.onPrimary)
            else -> Icon(Icons.Outlined.Mic, contentDescription = null, tint = scheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f))
        }
    }

    if (sheet) {
        LanguageSheet(voice, problem ?: REFUSED.takeIf { refused }, refused, onClose = { sheet = false }) {
            sheet = false
            begin()
        }
    }
}

private const val REFUSED = "The app may not use the microphone. Allow it in the app's settings, under Permissions."

/** The languages where they are needed, with a way back to speaking. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageSheet(voice: Voice, problem: String?, refused: Boolean, onClose: () -> Unit, onSpeak: () -> Unit) {
    val context = LocalContext.current
    val state by voice.languages.state.collectAsState()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth()) {
            Text("Voice typing", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = OpdSpacing.lg).semantics { heading() })
            if (problem != null) {
                Text(
                    problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { VoiceLanguages(voice) }
            if (state.ready) {
                Column(Modifier.fillMaxWidth().padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    if (refused) OutlinedButton(onClick = { openAppSettings(context) }, modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)) { Text("Open the app's settings") }
                    Button(onClick = onSpeak, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = MaterialTheme.shapes.medium) { Text("Start speaking") }
                }
            }
        }
    }
}

private fun openAppSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}
