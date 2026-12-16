package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonObject

private const val PROMPT_PREVIEW_CHARS = 600
private const val REFERENCE_SHA_PREFIX = 12

/** How an asset was made: model, prompt, task id, timestamps, references and the AI flag. */
@Composable
internal fun ProvenanceView(provenance: JsonObject, synthetic: Boolean, modifier: Modifier = Modifier) {
    val request = provenance.obj("request")
    val output = provenance.obj("output")
    val aiGenerated = synthetic || provenance.bool("synthetic") == true

    SectionCard(title = "How it was made", modifier = modifier) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            color = if (aiGenerated) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (aiGenerated) {
                MaterialTheme.colorScheme.onTertiaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        ) {
            Text(
                text = if (aiGenerated) {
                    "AI generated — this file was made by a model."
                } else {
                    "Not AI generated — this file was not made by a model."
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(OpdSpacing.md),
            )
        }

        provenance.string("model")?.takeIf { it.isNotBlank() }?.let { FactRow(label = "Model", value = it) }
        provenance.string("provider")?.takeIf { it.isNotBlank() }?.let { FactRow(label = "Provider", value = it) }
        provenance.string("provider_task_id")?.takeIf { it.isNotBlank() }?.let {
            MonoFactRow(label = "Provider task ID", value = it)
        }
        formatTimestamp(provenance.string("started_at"))?.let { FactRow(label = "Started", value = it) }
        formatTimestamp(provenance.string("finished_at"))?.let { FactRow(label = "Finished", value = it) }
        provenance.string("evidence")?.takeIf { it.isNotBlank() }?.let { FactRow(label = "Evidence", value = it) }

        if (request != null) {
            request.string("prompt")?.takeIf { it.isNotBlank() }?.let {
                PromptBlock(label = "Prompt", prompt = it)
            }
            request.string("negative_prompt")?.takeIf { it.isNotBlank() }?.let {
                PromptBlock(label = "Negative prompt", prompt = it)
            }
            request.double("duration_seconds")?.let { formatDuration(it) }?.let {
                FactRow(label = "Requested duration", value = it)
            }
            request.long("seed")?.let { FactRow(label = "Seed", value = it.toString()) }
            request.int("width")?.let { width ->
                request.int("height")?.let { height ->
                    FactRow(label = "Requested size", value = "$width × $height px")
                }
            }

            val references = request.objects("references")
            if (references.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Text(
                        text = "References",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    references.forEach { reference ->
                        val name = reference.string("name")?.takeIf { it.isNotBlank() } ?: "Reference"
                        val parts = buildList {
                            reference.string("assetId")?.takeIf { it.isNotBlank() }?.let { add(it) }
                            reference.string("sha256")?.takeIf { it.isNotBlank() }?.let {
                                add(it.take(REFERENCE_SHA_PREFIX))
                            }
                            reference.string("mime")?.takeIf { it.isNotBlank() }?.let { add(it) }
                            reference.string("role")?.takeIf { it.isNotBlank() }?.let { add(it) }
                            if (reference.bool("synthetic") == true) add("AI generated")
                        }
                        Text(
                            text = if (parts.isEmpty()) name else "$name · ${parts.joinToString(" · ")}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            val params = request.obj("params")
            if (params != null && params.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Text(
                        text = "Parameters",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    params.forEach { (key, value) ->
                        val text = scalarText(value)
                        if (text.isNotBlank()) FactRow(label = humanLabel(key), value = text)
                    }
                }
            }
        }

        if (output != null) {
            output.string("name")?.takeIf { it.isNotBlank() }?.let { FactRow(label = "Output", value = it) }
            output.long("bytes")?.takeIf { it >= 0 }?.let {
                FactRow(label = "Output size", value = "${formatBytes(it)} ($it bytes)")
            }
            output.int("width")?.let { width ->
                output.int("height")?.let { height ->
                    FactRow(label = "Output dimensions", value = "$width × $height px")
                }
            }
            output.double("duration_seconds")?.let { formatDuration(it) }?.let {
                FactRow(label = "Output duration", value = it)
            }
            output.string("sha256")?.takeIf { it.isNotBlank() }?.let {
                MonoFactRow(label = "Output SHA-256", value = groupHex(it))
            }
            val postprocess = output.strings("postprocess")
            if (postprocess.isNotEmpty()) {
                FactRow(label = "Post-processing", value = postprocess.joinToString(", "))
            }
        }

        val generatedFrom = provenance.strings("generatedFrom")
        if (generatedFrom.isNotEmpty()) {
            MonoFactRow(label = "Made from", value = generatedFrom.joinToString(", "))
        }

        provenance.obj("gateway_source")?.let { source ->
            val name = source.string("name")?.takeIf { it.isNotBlank() }
            val assetId = source.string("assetId")?.takeIf { it.isNotBlank() }
            val sha = source.string("sha256")?.takeIf { it.isNotBlank() }
            val parts = buildList {
                name?.let { add(it) }
                assetId?.let { add(it) }
                sha?.let { add(it.take(REFERENCE_SHA_PREFIX)) }
                if (source.bool("synthetic") == true) add("AI generated")
            }
            if (parts.isNotEmpty()) {
                FactRow(label = "Gateway source", value = parts.joinToString(" · "))
            }
        }
    }
}

@Composable
private fun PromptBlock(label: String, prompt: String) {
    var expanded by remember(prompt) { mutableStateOf(false) }
    val shown = if (expanded || prompt.length <= PROMPT_PREVIEW_CHARS) {
        prompt
    } else {
        prompt.take(PROMPT_PREVIEW_CHARS) + "…"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = shown, style = MaterialTheme.typography.bodyMedium)
        if (!expanded && prompt.length > PROMPT_PREVIEW_CHARS) {
            TextButton(
                onClick = { expanded = true },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Show full prompt")
            }
        }
    }
}

/** A label and a monospace value, for ids and digests that must be read verbatim. */
@Composable
private fun MonoFactRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = OpdFontFamily),
        )
    }
}
