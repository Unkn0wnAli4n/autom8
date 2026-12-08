package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import java.time.LocalDate

/**
 * What AI costs, per automation (and for the rest of the app): calls, tokens and an estimated cost
 * from list prices. Kept per day in the engine namespace as spend.<owner>.<yyyy-mm-dd>; owner is the automation id,
 * or "app" for AI used outside a run (the automation builder, say). On-device models and the Gemini
 * app cost nothing. Budgets (RunPolicy maxUsdDay / maxUsdMonth) are checked before each cloud call of a run.
 */
object Spend {
    const val APP = "app"
    data class Total(val calls: Int = 0, val input: Long = 0, val output: Long = 0, val usd: Double = 0.0) {
        operator fun plus(o: Total) = Total(calls + o.calls, input + o.input, output + o.output, usd + o.usd)
    }

    /** US$ per million tokens (input, output): list prices, close enough for budgets. */
    fun price(model: String, provider: String): Pair<Double, Double> {
        if (provider in setOf("local", "gemini-nano", "gemini-app")) return 0.0 to 0.0
        val m = model.lowercase()
        return when {
            "live" in m || "native-audio" in m -> 2.0 to 8.0      // mostly audio tokens
            "flash-lite" in m -> .10 to .40
            "flash" in m -> .30 to 2.50
            "gemini" in m && "pro" in m -> 1.25 to 10.0
            "gpt-5-nano" in m || "gpt-4.1-nano" in m -> .05 to .40
            "gpt-5-mini" in m || "gpt-4.1-mini" in m -> .25 to 2.0
            "gpt-4o-mini" in m -> .15 to .60
            "gpt-4o" in m -> 2.50 to 10.0
            "gpt" in m || m.startsWith("o") -> 1.25 to 10.0
            "haiku" in m -> 1.0 to 5.0
            "sonnet" in m -> 3.0 to 15.0
            "opus" in m -> 5.0 to 25.0
            "fable" in m || "mythos" in m -> 5.0 to 25.0
            "deepseek" in m -> .28 to .42
            else -> 1.0 to 4.0
        }
    }

    private fun key(owner: String, day: LocalDate = LocalDate.now()) = "spend.$owner.$day"

    fun day(context: Context, owner: String, day: LocalDate = LocalDate.now()): Total =
        (context.autom8.db.get("engine", key(owner, day)) as? Map<*, *>)?.let {
            Total((it["calls"] as? Number)?.toInt() ?: 0, (it["in"] as? Number)?.toLong() ?: 0, (it["out"] as? Number)?.toLong() ?: 0, (it["usd"] as? Number)?.toDouble() ?: 0.0)
        } ?: Total()

    /** The last [days] days added up (today included). */
    fun recent(context: Context, owner: String, days: Int): Total = (0 until days).fold(Total()) { acc, d -> acc + day(context, owner, LocalDate.now().minusDays(d.toLong())) }

    /** This calendar month so far. */
    fun month(context: Context, owner: String): Total = recent(context, owner, LocalDate.now().dayOfMonth)

    /** Every owner that spent something in the last [days] days, most expensive first. */
    fun owners(context: Context, days: Int = 30): List<Pair<String, Total>> {
        val since = LocalDate.now().minusDays(days.toLong() - 1)
        val all = HashMap<String, Total>()
        context.autom8.db.values("engine").forEach { (k, _) ->
            if (!k.startsWith("spend.")) return@forEach
            val owner = k.removePrefix("spend.").substringBeforeLast('.')
            val date = runCatching { LocalDate.parse(k.substringAfterLast('.')) }.getOrNull() ?: return@forEach
            if (date.isBefore(since)) return@forEach
            all[owner] = (all[owner] ?: Total()) + day(context, owner, date)
        }
        return all.entries.map { it.key to it.value }.sortedByDescending { it.second.usd }
    }

    @Synchronized fun record(context: Context, owner: String?, provider: String, model: String, input: Long, output: Long) {
        val o = owner ?: APP
        val (pi, po) = price(model, provider)
        val cost = input * pi / 1e6 + output * po / 1e6
        val t = day(context, o) + Total(1, input, output, cost)
        context.autom8.db.set("engine", key(o), mapOf("calls" to t.calls, "in" to t.input, "out" to t.output, "usd" to t.usd))
    }

    /** Rough token count when a provider doesn't say: ~4 characters a token, ~260 per picture. */
    fun estimate(text: String, images: Int = 0): Long = text.length / 4L + images * 260L

    /** Why this run's automation may not spend more on AI now (its daily / monthly budget), or null. */
    fun overBudget(context: Context, automationId: String): String? {
        val p = dev.autom8.runtime.RunPolicy.get(context, automationId)
        if (p.maxUsdDay > 0) { val d = day(context, automationId); if (d.usd >= p.maxUsdDay) return "it spent ${usd(d.usd)} on AI today (budget ${usd(p.maxUsdDay)})" }
        if (p.maxUsdMonth > 0) { val m = month(context, automationId); if (m.usd >= p.maxUsdMonth) return "it spent ${usd(m.usd)} on AI this month (budget ${usd(p.maxUsdMonth)})" }
        return null
    }

    fun usd(v: Double) = if (v < 0.01 && v > 0) "<$0.01" else "$" + "%.2f".format(v)
}
