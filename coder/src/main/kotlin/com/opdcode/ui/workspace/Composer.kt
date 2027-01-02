package com.opdcode.ui.workspace

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.ui.VoiceButton
import com.opdcode.data.ModelRef
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.provider.Effort
import com.opdcode.run.ProjectSession
import com.opdcode.run.RunState
import com.opdcode.ui.catalogue.Swatches
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.skills.SkillMenu
import com.opdcode.ui.skills.SlashMenu
import com.opdcode.ui.skills.rememberField
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val MAX_IMAGES = 4
private const val LONGEST_SIDE = 1_568

/** The choices that shape an answer, always one tap away. [surface] is what the row lies on. */
@Composable
fun ChoiceChips(
    model: ModelRef?, system: String?, template: String?, enabled: Boolean = true, web: Boolean = true,
    onModel: () -> Unit, onSystem: () -> Unit, onTemplate: () -> Unit, onSkill: (String) -> Unit, onSkills: () -> Unit, surface: Color = MaterialTheme.colorScheme.surface,
) {
    val graph = LocalGraph.current
    val scroll = rememberScrollState()
    val look = graph.catalogue.system(system)
    Row(
        Modifier.fillMaxWidth().edgeFade(scroll, horizontal = true, color = surface).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Choice(model?.let { graph.models.find(it).name } ?: "Pick a model", "Model", model != null, enabled, onModel) { ChoiceIcon(Icons.Outlined.Memory) }
        val efforts = model?.let(graph::efforts).orEmpty()
        if (model != null && efforts.isNotEmpty()) EffortChoice(model, efforts, enabled)
        SkillsChoice(enabled, onSkill, onSkills)
        if (web) {
            Choice(look?.name ?: "Design system", "Design system", look != null, enabled, onSystem) {
                if (look == null) ChoiceIcon(Icons.Outlined.Palette) else Swatches(look.swatches.takeLast(3), 16)
            }
            Choice(graph.catalogue.template(template)?.name ?: "Template", "Template", template != null, enabled, onTemplate) { ChoiceIcon(Icons.Outlined.Dashboard) }
        }
    }
}

@Composable
private fun SkillsChoice(enabled: Boolean, onSkill: (String) -> Unit, onSkills: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Choice("Skills", "Skills", false, enabled, { open = true }) { ChoiceIcon(Icons.Outlined.AutoStories) }
        SkillMenu(open, { open = false }, onSkill, onSkills)
    }
}

/** How long the model thinks. The menu names what each step is for, and Automatic sends nothing. */
@Composable
private fun EffortChoice(model: ModelRef, efforts: List<Effort>, enabled: Boolean) {
    val store = LocalGraph.current.settings
    val settings by store.settings.collectAsState()
    val picked = settings.effort(model)?.takeIf { it in efforts }
    var open by remember { mutableStateOf(false) }
    Box {
        Choice(picked?.let { "${it.label} effort" } ?: "Effort", "Effort", picked != null, enabled, { open = true }) { ChoiceIcon(Icons.Outlined.Psychology) }
        DropdownMenu(open, { open = false }) {
            (listOf(null) + efforts).forEach { effort ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = OpdSpacing.xs)) {
                            Text(effort?.label ?: "Automatic")
                            Quiet(effort?.note ?: "The provider decides")
                        }
                    },
                    onClick = {
                        open = false
                        store.setEffort(model, effort)
                    },
                    trailingIcon = { if (effort == picked) Icon(Icons.Outlined.Check, contentDescription = "Picked") },
                )
            }
        }
    }
}

@Composable
private fun ChoiceIcon(icon: ImageVector) = Icon(icon, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))

/** A choice that has been made is filled in; one that is still open is an outline. */
@Composable
private fun Choice(text: String, what: String, made: Boolean, enabled: Boolean, onClick: () -> Unit, mark: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    AssistChip(
        onClick = onClick, enabled = enabled, shape = CircleShape,
        label = { Text(text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.widthIn(max = 200.dp)) },
        leadingIcon = { Box(Modifier.semantics { contentDescription = what }) { mark() } },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (made) scheme.secondaryContainer else Color.Transparent, labelColor = if (made) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
            leadingIconContentColor = if (made) scheme.primary else scheme.onSurfaceVariant,
        ),
        border = if (made) null else AssistChipDefaults.assistChipBorder(enabled),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(
    session: ProjectSession, run: RunState, text: String, onText: (String) -> Unit, images: List<ImageRef>, onImages: (List<ImageRef>) -> Unit,
    canSee: Boolean, suggestions: List<Suggestion>, chatOnly: Boolean = false, onSkills: () -> Unit, chips: @Composable () -> Unit, onSend: () -> Unit,
) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val asking = run.question != null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val added = withContext(Dispatchers.IO) { uris.take(MAX_IMAGES - images.size).mapNotNull { uri -> smallJpeg(context, uri)?.let(session::addImage) } }
            if (added.size < uris.size) messages("Some pictures could not be added. $MAX_IMAGES fit in one message.")
            onImages((images + added).distinct())
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.sm), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        if (text.isBlank() && images.isEmpty() && suggestions.isNotEmpty()) SuggestionRow(suggestions) { onText(it.request) }
        chips()
        if (images.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                images.forEach { ref -> Attached(session, ref) { onImages(images - ref) } }
            }
        }
        var field by rememberField(text)
        if (!asking) SlashMenu(text, onText, onSkills)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            if (canSee && !run.running) {
                IconButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = images.size < MAX_IMAGES) {
                    Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = "Attach pictures")
                }
            }
            TextField(
                value = field,
                onValueChange = {
                    field = it
                    if (it.text != text) onText(it.text)
                },
                modifier = Modifier.weight(1f), maxLines = 6, shape = MaterialTheme.shapes.large,
                placeholder = { Text(if (asking) "Your answer" else if (run.running) "Write the next message" else if (chatOnly) "Ask anything" else "What should change?") },
                trailingIcon = { VoiceButton(text, onText) },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            if (run.running && !(asking && text.isNotBlank())) {
                FilledIconButton(onClick = session::stop, modifier = Modifier.size(56.dp)) { Icon(Icons.Outlined.Stop, contentDescription = "Stop") }
            } else {
                FilledIconButton(onClick = onSend, enabled = text.isNotBlank() || images.isNotEmpty(), modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Outlined.ArrowUpward, contentDescription = if (asking) "Answer" else "Send")
                }
            }
        }
    }
}

/** Next steps the person may not have thought of. A tap writes the request, so it can still be changed before it is sent. */
@Composable
private fun SuggestionRow(suggestions: List<Suggestion>, onPick: (Suggestion) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        Modifier.fillMaxWidth().edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        suggestions.forEach { suggestion ->
            SuggestionChip(
                onClick = { onPick(suggestion) }, label = { Text(suggestion.label) }, shape = CircleShape, border = null,
                colors = SuggestionChipDefaults.suggestionChipColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer, labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}

@Composable
private fun Attached(session: ProjectSession, ref: ImageRef, onRemove: () -> Unit) {
    Box {
        Picture(session, ref, 72)
        Surface(Modifier.align(Alignment.TopEnd), shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
            IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Close, contentDescription = "Remove this picture") }
        }
    }
}

/** A copy without location data that is small enough for every provider, or null when it is not a picture. */
private fun smallJpeg(context: Context, uri: Uri): ByteArray? = try {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val scale = LONGEST_SIDE.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
} catch (e: IOException) {
    null
} catch (e: SecurityException) {
    null
}

/** Asks once whether the app may show the progress notification. The work does not depend on the answer. */
@Composable
fun rememberNotificationRequest(): () -> Unit {
    val settings = LocalGraph.current.settings
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return {
        if (Build.VERSION.SDK_INT >= 33 && !settings.settings.value.askedForNotifications) {
            settings.update { it.copy(askedForNotifications = true) }
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
