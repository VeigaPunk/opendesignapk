package com.opdcode.data

import com.opdcode.engine.protocol.TokenUsage
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** What one key used with one model on one day, as counted on this phone. */
@Serializable
data class UsageEntry(
    val keyId: String,
    /** The phone's own date, `2026-12-25`. */
    val day: String,
    val modelId: String,
    val answers: Int = 0,
    val input: Long = 0,
    val output: Long = 0,
    val cached: Long = 0,
    /** US dollars of the answers whose price is known. */
    val cost: Double = 0.0,
    /** Answers nobody gave a price for, so [cost] is not the whole story. */
    val unpriced: Int = 0,
)

/** The sum over some entries. */
data class UsageSum(val answers: Int, val input: Long, val output: Long, val cached: Long, val cost: Double, val unpriced: Int) {
    val priced: Boolean get() = answers > unpriced
}

fun List<UsageEntry>.sum() = UsageSum(sumOf { it.answers }, sumOf { it.input }, sumOf { it.output }, sumOf { it.cached }, sumOf { it.cost }, sumOf { it.unpriced })

/** Counts every answer per key, day and model. It stays on the phone and is what providers without a usage address fall back to. */
class UsageLedger(folder: File, private val today: () -> LocalDate = LocalDate::now) {
    private val file = JsonFile(File(folder, "usage.json"), ListSerializer(UsageEntry.serializer())) { emptyList() }
    private val state = MutableStateFlow(file.read())

    val entries: StateFlow<List<UsageEntry>> = state.asStateFlow()

    @Synchronized
    fun add(keyId: String, modelId: String, usage: TokenUsage?, costUsd: Double?) {
        val day = today()
        val name = day.toString()
        val old = state.value.firstOrNull { it.keyId == keyId && it.day == name && it.modelId == modelId } ?: UsageEntry(keyId, name, modelId)
        val new = old.copy(
            answers = old.answers + 1, input = old.input + (usage?.input ?: 0), output = old.output + (usage?.output ?: 0),
            cached = old.cached + (usage?.cached ?: 0), cost = old.cost + (costUsd ?: 0.0), unpriced = old.unpriced + if (costUsd == null) 1 else 0,
        )
        val oldest = day.minusDays(KEPT_DAYS).toString()
        store(state.value.filter { it !== old && it.day >= oldest } + new)
    }

    @Synchronized
    fun forget(keyId: String) = store(state.value.filter { it.keyId != keyId })

    fun today(keyId: String): List<UsageEntry> = since(keyId, 0)
    fun month(keyId: String): List<UsageEntry> = since(keyId, 29)

    private fun since(keyId: String, days: Long): List<UsageEntry> {
        val first = today().minusDays(days).toString()
        return state.value.filter { it.keyId == keyId && it.day >= first }
    }

    private fun store(entries: List<UsageEntry>) {
        file.write(entries)
        state.value = entries
    }

    private companion object {
        const val KEPT_DAYS = 90L
    }
}
