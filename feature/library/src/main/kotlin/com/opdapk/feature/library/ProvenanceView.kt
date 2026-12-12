package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.serialization.json.JsonObject

/** How an asset was made: model, prompt, task id, timestamps, references and the AI flag. */
@Composable
internal fun ProvenanceView(provenance: JsonObject, synthetic: Boolean, modifier: Modifier = Modifier) {
    Text("Provenance")
}
