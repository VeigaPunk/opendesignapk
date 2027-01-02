package com.opdcode.data

import com.opdcode.engine.provider.Effort
import com.opdcode.engine.search.SearchService
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode { DARK, LIGHT, SYSTEM }

/** One model of one key: two keys of the same provider can bill different accounts. */
@Serializable
data class ModelRef(val keyId: String, val modelId: String)

@Serializable
data class ModelEffort(val model: ModelRef, val effort: Effort)

@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.DARK,
    /** The whole interface in the code font. */
    val mono: Boolean = false,
    val favourites: List<ModelRef> = emptyList(),
    /** Newest first. The first one is what a new project starts with. */
    val recents: List<ModelRef> = emptyList(),
    /** Models that answered that they cannot call tools. */
    val withoutTools: Set<ModelRef> = emptySet(),
    /** How long a model thinks, for the models whose effort the person has picked. */
    val efforts: List<ModelEffort> = emptyList(),
    /** The model changes things on GitHub and in Drive without asking, and projects may use the network. */
    val allowEverything: Boolean = true,
    /** The model may split work into threads and hand parts of it to subagents. */
    val helpers: Boolean = true,
    /** The model may search the web. */
    val webSearch: Boolean = true,
    /** The only service that searches, or null to let the app take the first one that is set up and answers. */
    val searchWith: SearchService? = null,
    /** The system permission dialog is shown at most once by this app. */
    val askedForNotifications: Boolean = false,
) {
    fun effort(model: ModelRef): Effort? = efforts.firstOrNull { it.model == model }?.effort
}

class SettingsStore(folder: File) {
    private val file = JsonFile(File(folder, "settings.json"), Settings.serializer()) { Settings() }
    private val state = MutableStateFlow(file.read())

    val settings: StateFlow<Settings> = state.asStateFlow()

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(state.value)
        if (next == state.value) return
        file.write(next)
        state.value = next
    }

    fun toggleFavourite(model: ModelRef) = update {
        it.copy(favourites = if (model in it.favourites) it.favourites - model else it.favourites + model)
    }

    fun used(model: ModelRef) = update { it.copy(recents = (listOf(model) + (it.recents - model)).take(8)) }

    /** Null goes back to what the provider does by itself. */
    fun setEffort(model: ModelRef, effort: Effort?) = update {
        it.copy(efforts = it.efforts.filter { set -> set.model != model } + listOfNotNull(effort?.let { ModelEffort(model, effort) }))
    }

    /** Lets models that once said they cannot call tools try again: all of them, or those of one key. */
    fun retryTools(keyId: String? = null) = update {
        it.copy(withoutTools = if (keyId == null) emptySet() else it.withoutTools.filterNot { ref -> ref.keyId == keyId }.toSet())
    }

    fun forgetKey(keyId: String) = update {
        it.copy(
            favourites = it.favourites.filter { ref -> ref.keyId != keyId },
            recents = it.recents.filter { ref -> ref.keyId != keyId },
            withoutTools = it.withoutTools.filter { ref -> ref.keyId != keyId }.toSet(),
            efforts = it.efforts.filter { set -> set.model.keyId != keyId },
        )
    }
}
