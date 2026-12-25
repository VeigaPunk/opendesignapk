package com.opdcode.ui.keys

import android.content.ClipboardManager
import android.content.Context
import com.opdcode.AppGraph
import com.opdcode.data.KeyDraft
import com.opdcode.data.KeyProblem
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.explain
import com.opdcode.engine.provider.FoundKey
import com.opdcode.engine.provider.Presets

/** What became of one key of a paste. */
data class ImportedKey(val name: String, val outcome: String, val saved: Boolean)

/** The text on the clipboard. Android tells the person that the app read it. */
internal fun clipboardText(context: Context): String =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()

/** Checks every key of a paste with its provider and saves the ones that work. */
internal suspend fun importKeys(graph: AppGraph, found: List<FoundKey>): List<ImportedKey> = found.filter { it.presetId != null }.map { key ->
    val preset = Presets.of(key.presetId.orEmpty())
    val ending = "${preset.name}, ends in ${key.secret.takeLast(4)}"
    if (graph.keys.find(preset.id, key.secret) != null) return@map ImportedKey(ending, "Already saved", true)
    val draft = KeyDraft(null, preset.id, "", preset.protocol, preset.baseUrl, key.secret)
    try {
        val target = graph.keys.target(draft)
        val models = graph.client.models(target)
        graph.client.checkKey(target)
        val saved = graph.keys.save(draft)
        graph.refreshModels(saved.id)
        graph.refreshUsage(saved.id)
        ImportedKey(ending, if (models.isEmpty()) "Saved" else "Saved, ${models.size} models", true)
    } catch (e: ApiException) {
        ImportedKey(ending, "Not saved: " + e.error.explain(preset.name).title.replaceFirstChar(Char::lowercase), false)
    } catch (e: KeyProblem) {
        ImportedKey(ending, "Not saved: ${e.message}", false)
    }
}
