package com.opdcode.engine.usage

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.long
import com.opdcode.engine.net.number
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.Target
import com.opdcode.engine.provider.UsageSource
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Asks a provider how much of a key's allowance is used. Each address belongs to the key's own server. */
class UsageReader(private val client: ProviderClient, private val now: () -> Long = System::currentTimeMillis) {

    /** Null when this provider has nothing a key may ask. */
    suspend fun read(target: Target): UsageReport? {
        val report = when (target.preset.usage) {
            UsageSource.OMP_PASS -> ompPass(client.account(target, "/v1/usage"))
            UsageSource.VERCEL -> vercel(target)
            UsageSource.OPENROUTER -> openRouter(client.account(target, "/api/v1/key"))
            UsageSource.DEEPSEEK -> deepSeek(client.account(target, "/user/balance"))
            UsageSource.MOONSHOT -> moonshot(client.account(target, "/v1/users/me/balance"))
            UsageSource.MISTRAL -> mistral(client.account(target, "/v1/billing/budget"))
            UsageSource.ZAI_CODING -> zai(client.account(target, "/api/monitor/usage/quota/limit", bearer = false))
            UsageSource.OPENCODE_GO -> openCode(client.account(target, "/zen/go/v1/usage"))
            UsageSource.MINIMAX -> miniMax(client.account(target, "/v1/token_plan/remains"))
            UsageSource.OPEN_DESIGN, null -> return null
        }
        if (report.isEmpty) throw ApiException(ApiError(ErrorKind.UNEXPECTED))
        return report.copy(fetchedAt = now())
    }

    private fun ompPass(body: JsonElement): UsageReport {
        val plan = body.at("plan", "name").text
        val status = body.at("plan", "status").text?.takeIf { it != "active" }
        return UsageReport(
            plan = listOfNotNull(plan, status).joinToString(", ").ifEmpty { null },
            windows = listOf("5 hours" to "rolling5h", "Week" to "weekly7d").mapNotNull { (name, key) ->
                val window = body.at("windows", key) ?: return@mapNotNull null
                UsageWindow(name, window.at("usedFraction").number, resetsAt = seconds(window.at("resetsAt")))
            },
        )
    }

    private suspend fun vercel(target: Target): UsageReport {
        val body = client.account(target, "/v1/credits")
        val pass = body.at("token_pass")
        val windows = listOfNotNull(
            pass.at("window")?.let { spent("5 hours", it.at("used").number, it.at("limit").number, time(it.at("resets_at"))) },
            pass?.let {
                val granted = it.at("granted").number
                val left = it.at("remaining").number
                spent("Month", if (granted != null && left != null) granted - left else null, granted, time(it.at("resets_at")))
            },
        )
        val today = Instant.ofEpochMilli(now()).atZone(ZoneOffset.UTC).toLocalDate()
        // Reports are a paid feature of some teams; the credit is still worth showing without them.
        val month = try {
            client.account(target, "/v1/report", query = mapOf("start_date" to today.withDayOfMonth(1).toString(), "end_date" to today.toString(), "group_by" to "model"))
                .at("results").arr?.sumOf { it.at("total_cost").number ?: 0.0 }
        } catch (e: ApiException) {
            null
        }
        return UsageReport(
            plan = if (pass != null) "Token Pass" else null, windows = windows,
            facts = listOfNotNull(
                fact("Credit left", body.at("balance").number, "USD"), fact("Spent this month", month, "USD"),
                fact("Spent in total", body.at("total_used").number, "USD"),
            ),
        )
    }

    private fun openRouter(body: JsonElement): UsageReport {
        val key = body.at("data")
        val limit = key.at("limit").number
        val left = key.at("limit_remaining").number
        val every = key.at("limit_reset").text
        return UsageReport(
            plan = if (key.at("is_free_tier").flag == true) "Free tier" else null,
            windows = listOfNotNull(
                if (limit != null && left != null) spent(every?.let { "Limit, $it" } ?: "Limit of this key", limit - left, limit, null) else null,
            ),
            facts = listOfNotNull(
                fact("Today", key.at("usage_daily").number, "USD"), fact("This week", key.at("usage_weekly").number, "USD"),
                fact("This month", key.at("usage_monthly").number, "USD"),
            ).ifEmpty { listOfNotNull(fact("Spent in total", key.at("usage").number, "USD")) },
        )
    }

    private fun deepSeek(body: JsonElement) = UsageReport(
        facts = body.at("balance_infos").arr.orEmpty().mapNotNull { fact("Credit left", it.at("total_balance").number, it.at("currency").text) },
    )

    private fun moonshot(body: JsonElement) = UsageReport(
        facts = listOfNotNull(
            fact("Credit left", body.at("data", "available_balance").number, "USD"), fact("Of that, vouchers", body.at("data", "voucher_balance").number, "USD"),
        ),
    )

    private fun mistral(body: JsonElement) = UsageReport(
        windows = listOf("API budget" to "api_budget", "Vibe budget" to "vibe_budget").mapNotNull { (name, key) ->
            val budget = body.at(key) as? JsonObject ?: return@mapNotNull null
            val used = budget["usage_percentage"].number ?: return@mapNotNull null
            UsageWindow(name, used / 100, budget["initial_budget"].number?.let { "of ${money(it, budget["currency"].text)}" }, time(budget["reset_at"]))
        },
    )

    private fun zai(body: JsonElement): UsageReport {
        // This service answers 200 even for a wrong key and says so in the body.
        if (body.at("success").flag == false) throw ApiException(ApiError(ErrorKind.KEY_REJECTED, body.at("msg").text.orEmpty()))
        val windows = body.at("data", "limits").arr.orEmpty().mapNotNull { limit ->
            val used = limit.at("percentage").number ?: return@mapNotNull null
            val count = limit.at("number").long ?: 1
            val span = when (limit.at("unit").long) {
                3L -> if (count == 1L) "Hour" else "$count hours"
                4L -> if (count == 1L) "Day" else "$count days"
                5L -> if (count == 1L) "Month" else "$count months"
                6L -> if (count == 1L) "Week" else "$count weeks"
                else -> "Allowance"
            }
            val tools = limit.at("type").text == "TIME_LIMIT"
            UsageWindow(if (tools) "$span, search and web tools" else span, used / 100, resetsAt = limit.at("nextResetTime").long)
        }
        return UsageReport(body.at("data", "level").text?.replaceFirstChar(Char::uppercase), windows)
    }

    private fun openCode(body: JsonElement) = UsageReport(
        windows = listOf("5 hours" to "rolling", "Week" to "weekly", "Month" to "monthly").mapNotNull { (name, key) ->
            val window = body.at("usage", key) ?: return@mapNotNull null
            UsageWindow(name, window.at("percent").number?.div(100), resetsAt = time(window.at("resetsAt")))
        },
    )

    private fun miniMax(body: JsonElement): UsageReport {
        when (body.at("base_resp", "status_code").long) {
            null, 0L -> Unit
            1004L, 2049L -> throw ApiException(ApiError(ErrorKind.KEY_REJECTED, body.at("base_resp", "status_msg").text.orEmpty()))
            else -> throw ApiException(ApiError(ErrorKind.UNEXPECTED, body.at("base_resp", "status_msg").text.orEmpty()))
        }
        val plan = body.at("model_remains").arr.orEmpty().let { all -> all.firstOrNull { it.at("model_name").text == "general" } ?: all.firstOrNull() }
        fun window(name: String, left: String, status: String, end: String): UsageWindow? = when (plan.at(status).long) {
            3L -> UsageWindow(name, detail = "No limit")
            2L -> UsageWindow(name, 1.0, resetsAt = plan.at(end).long)
            else -> plan.at(left).number?.let { UsageWindow(name, 1 - it / 100, resetsAt = plan.at(end).long) }
        }
        return UsageReport(
            windows = listOfNotNull(
                window("5 hours", "current_interval_remaining_percent", "current_interval_status", "end_time"),
                window("Week", "current_weekly_remaining_percent", "current_weekly_status", "weekly_end_time"),
            ),
        )
    }

    private fun spent(name: String, used: Double?, limit: Double?, resetsAt: Long?): UsageWindow? {
        if (used == null || limit == null) return null
        return UsageWindow(name, if (limit > 0) used / limit else null, "${money(used, "USD")} of ${money(limit, "USD")}", resetsAt)
    }

    private fun fact(name: String, amount: Double?, currency: String?) = amount?.let { UsageFact(name, money(it, currency)) }

    companion object {
        fun money(amount: Double, currency: String?): String {
            val number = "%.2f".format(Locale.ROOT, kotlin.math.abs(amount))
            val sign = if (amount < 0 && number != "0.00") "-" else ""
            return when (currency?.uppercase()) {
                "USD", null -> "$sign$$number"
                "EUR" -> "$sign€$number"
                "CNY" -> "$sign¥$number"
                else -> "$sign$number $currency"
            }
        }

        private fun seconds(value: JsonElement?): Long? = value.long?.takeIf { it > 0 }?.times(1000)

        internal fun time(value: JsonElement?): Long? =
            value.text?.let { text -> runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull() }
    }
}
