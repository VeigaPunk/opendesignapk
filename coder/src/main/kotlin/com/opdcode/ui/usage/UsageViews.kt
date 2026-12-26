package com.opdcode.ui.usage

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.ApiKey
import com.opdcode.data.KeyUsageState
import com.opdcode.data.UsageEntry
import com.opdcode.data.UsageSum
import com.opdcode.data.sum
import com.opdcode.engine.net.explain
import com.opdcode.engine.provider.UsageSource
import com.opdcode.engine.usage.UsageWindow
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.dollars
import com.opdcode.ui.common.shortCount
import com.opdcode.ui.common.timeAgo
import kotlin.math.roundToInt

/** `62%`; a trace of use is not shown as nothing, and nearly everything not as everything. */
fun percent(used: Double): String = when {
    used <= 0 -> "0%"
    used < 0.01 -> "under 1%"
    used < 1 -> "${(used * 100).roundToInt().coerceIn(1, 99)}%"
    else -> "${(used * 100).roundToInt()}%"
}

/** `resets in 2 h 10 min`, or null when the time is unknown or has passed. */
fun resetText(resetsAt: Long?, now: Long = System.currentTimeMillis()): String? {
    val minutes = ((resetsAt ?: return null) - now + 59_999) / 60_000
    return when {
        minutes <= 0 -> null
        minutes < 60 -> "resets in $minutes min"
        minutes < 24 * 60 -> "resets in ${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
        else -> "resets in ${minutes / 1440} d" + if (minutes % 1440 >= 60) " ${minutes % 1440 / 60} h" else ""
    }
}

/** `12 answers · 340K in · 9K out · $0.12`, with what is not known left out or said. */
fun countText(sum: UsageSum): String = buildList {
    add("${sum.answers} ${if (sum.answers == 1) "answer" else "answers"}")
    if (sum.input + sum.output > 0) {
        add("${shortCount(sum.input)} in")
        add("${shortCount(sum.output)} out")
    }
    if (sum.priced) add(dollars(sum.cost) + if (sum.unpriced > 0) " plus ${sum.unpriced} without a price" else "")
}.joinToString(" · ")

/** One allowance as a labelled bar. */
@Composable
fun UsageMeter(window: UsageWindow, modifier: Modifier = Modifier) {
    val used = window.used
    val reset = resetText(window.resetsAt)
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(window.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (used != null) Text("${percent(used)} used", style = MaterialTheme.typography.labelLarge, color = meterText(used))
        }
        if (used != null) Bar(used, Modifier.fillMaxWidth().height(8.dp))
        val facts = listOfNotNull(window.detail, reset).joinToString(" · ")
        if (facts.isNotEmpty()) Quiet(facts)
    }
}

@Composable
private fun Bar(used: Double, modifier: Modifier) {
    Box(modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHighest).clearAndSetSemantics {}) {
        if (used > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(used.toFloat().coerceIn(0.01f, 1f)).background(if (used >= FULL) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary))
    }
}

@Composable
private fun meterText(used: Double) = if (used >= FULL) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface

private const val FULL = 0.9

/** Everything known about one key: what the provider reports, then what this phone counted. */
@Composable
fun KeyUsageDetails(key: ApiKey, state: KeyUsageState, month: List<UsageEntry>, today: String) {
    val report = state.usage.report
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        state.windows.forEach { UsageMeter(it) }
        report?.facts?.forEach { Line(it.name, it.value) }
        val source = when {
            report != null -> listOfNotNull(report.plan, "${key.preset.name} said this ${timeAgo(report.fetchedAt)}").joinToString(" · ")
            state.usage.limits.isNotEmpty() -> "From the last answer, ${timeAgo(state.usage.limitsAt)}"
            else -> null
        }
        source?.let { Quiet(it) }
        val error = state.error
        when {
            error != null -> Text(
                "The usage could not be loaded: " + error.explain(key.preset.name).title.replaceFirstChar(Char::lowercase),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
            state.loading && report == null -> Quiet("Asking ${key.preset.name}")
            report == null -> whyNoReport(key)?.let { Quiet(it) }
        }
        val now = month.filter { it.day == today }
        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text("Counted on this phone", style = MaterialTheme.typography.labelLarge)
            Line("Today", if (now.isEmpty()) "nothing yet" else countText(now.sum()))
            if (month.size > now.size) Line("30 days", countText(month.sum()))
        }
        val models = month.groupBy { it.modelId }.mapValues { it.value.sum() }.entries.sortedByDescending { it.value.input + it.value.output }
        if (models.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Text("By model, 30 days", style = MaterialTheme.typography.labelLarge)
                models.take(6).forEach { (model, sum) -> Line(model, countText(sum)) }
                if (models.size > 6) Quiet("and ${models.size - 6} more")
            }
        }
    }
}

private fun whyNoReport(key: ApiKey): String? = when {
    key.preset.customAddress || key.preset.id == "ollama" -> null
    key.preset.usage == UsageSource.OPEN_DESIGN -> "Open Design shows plan and wallet only on its dashboard; its keys cannot ask for them."
    key.preset.usage == null -> "${key.preset.name} shows account usage only on its own site. Its keys cannot ask for it."
    else -> null
}

@Composable
private fun Line(name: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Quiet(name)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The one thing worth knowing about a key at a glance, or null when nothing is known yet. */
fun usageSummary(state: KeyUsageState?, today: UsageSum, now: Long = System.currentTimeMillis()): String? {
    val tightest = state?.tightest
    val used = tightest?.used
    return when {
        used != null -> "${tightest.name}: ${percent(used)} used" + (if (used >= FULL) resetText(tightest.resetsAt, now)?.let { ", $it" } else null).orEmpty()
        state?.usage?.report?.facts?.isNotEmpty() == true -> state.usage.report.facts.first().let { "${it.name}: ${it.value}" }
        today.answers > 0 -> "Today: " + if (today.priced) dollars(today.cost) else "${shortCount(today.input + today.output)} tokens"
        else -> null
    }
}

/** All keys side by side, the way a status bar shows them. It leads to the full page. */
@Composable
fun UsageStrip(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    val keys by graph.keys.keys.collectAsState()
    val usage by graph.usage.usage.collectAsState()
    val entries by graph.ledger.entries.collectAsState()
    val shown = keys.filter { it.enabled }
    LaunchedEffect(shown.map { it.id }) { shown.forEach { graph.refreshUsage(it.id, STALE_MILLIS) } }
    // A key nothing is known about yet has nothing to say here; it is still in Settings.
    val told = shown.mapNotNull { key -> usageSummary(usage[key.id], remember(entries, key.id) { graph.ledger.today(key.id).sum() })?.let { key to it } }
    if (told.isEmpty()) return
    val scroll = rememberScrollState()
    Row(
        modifier.fillMaxWidth().edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        told.forEach { (key, summary) ->
            val state = usage[key.id]
            Surface(
                onClick = onOpen, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.semantics { contentDescription = "${key.label}. $summary. Open keys and usage" },
            ) {
                Column(
                    Modifier.clearAndSetSemantics {}.heightIn(min = 64.dp).widthIn(min = 132.dp, max = 220.dp).padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs, Alignment.CenterVertically),
                ) {
                    Text(key.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    state?.tightest?.used?.let { Bar(it, Modifier.widthIn(min = 108.dp, max = 196.dp).fillMaxWidth().height(4.dp)) }
                }
            }
        }
    }
}

/** Old enough to ask again without the person asking for it. */
const val STALE_MILLIS = 5 * DateUtils.MINUTE_IN_MILLIS
