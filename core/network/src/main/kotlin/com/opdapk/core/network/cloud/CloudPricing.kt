package com.opdapk.core.network.cloud

import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.double
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns a catalogue `pricing` block into the app's estimate. A price that cannot be read stays
 * `unknown` with the published text as its basis; it never becomes zero.
 */
internal object CloudPricing {

    private val UNITS = mapOf(
        "per_image" to "image",
        "per_second" to "second",
        "per_1000_characters" to "1,000 characters",
        "per_audio_minute" to "minute of audio",
        "1m_tokens" to "1M tokens",
        "per_provider_credit" to "provider credit",
        "per_task" to "task",
    )

    private val AMOUNT = Regex("""\$\s*(\d+(?:\.\d+)?)""")

    /**
     * The estimate for a model, narrowed by what the request already settles: a tier whose label is
     * one of the chosen [params] (`high`, `720p`), and the clip length for a price per second.
     */
    fun estimate(pricing: JsonObject?, params: JsonObject? = null, durationSec: Int? = null): CostEstimate {
        val display = pricing?.string("display")?.takeIf { it.isNotBlank() }
        val unknown = CostEstimate(kind = "unknown", basis = display?.let { "Published price: $it." })
        val wireUnit = pricing?.string("unit")
        val unit = UNITS[wireUnit] ?: return unknown
        val currency = pricing?.string("currency") ?: return unknown
        val rates = ratesOf(pricing, params, display, currency).filter { it > 0.0 && it.isFinite() }
        if (rates.isEmpty()) return unknown
        val perClip = wireUnit == "per_second" && durationSec != null && durationSec > 0
        val factor = if (perClip) durationSec.toDouble() else 1.0
        val min = rates.min() * factor
        val max = rates.max() * factor
        return CostEstimate(
            kind = if (min == max) "fixed" else "range",
            currency = currency,
            min = min,
            max = if (min == max) null else max,
            unit = if (perClip) "$durationSec-second clip" else unit,
            basis = display?.let { "Published price: $it." },
        )
    }

    private fun ratesOf(pricing: JsonObject, params: JsonObject?, display: String?, currency: String): List<Double> {
        val tiers = pricing.objects("tiers").mapNotNull { tier -> tier.double("rate_usd")?.let { tier.string("label") to it } }
        if (tiers.isNotEmpty()) {
            if (currency != "USD") return emptyList()
            val chosen = params?.values.orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.lowercase() }
                .toSet()
            val narrowed = tiers.filter { (label, _) ->
                label.orEmpty().split('/').any { it.trim().lowercase() in chosen }
            }
            return narrowed.ifEmpty { tiers }.map { it.second }
        }
        if (currency != "USD" || display == null) return emptyList()
        return AMOUNT.findAll(display).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
    }
}
