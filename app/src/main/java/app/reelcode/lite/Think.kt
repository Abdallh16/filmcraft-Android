package app.reelcode.lite

import org.json.JSONObject

/**
 * Thinking levels and how each one maps to the request.
 *   off    : no reasoning. Fastest, used for plain tool-call building.
 *   low    : short reasoning (budget ~1k tokens), idle limit 2 min, total 5 min.
 *   medium : normal reasoning (budget ~4k), idle limit 3 min, total 8 min.
 *   high   : deep reasoning (budget ~16k), idle limit 5 min, total 15 min, higher temperature as thinking models recommend.
 *   smart  : the app picks per step: medium while planning, low while building scenes, high for final assembly / review.
 * The request carries every known "thinking on" switch at once (reasoning_effort, chat_template_kwargs thinking/enable_thinking, a reasoning budget),
 * because each model family reads a different one and silently ignores the rest. If the provider refuses, the next simpler form is tried.
 */
object Think {
    val LEVELS = listOf("off", "low", "medium", "high")

    class Plan(val level: String, val variants: List<JSONObject>, val idleMs: Int, val totalMs: Long, val temp: Double, val budget: Int)

    fun norm(v: String): String = when (v.trim().lowercase()) {
        "", "auto", "smart" -> "smart"
        "none", "no", "false", "0" -> "off"
        "off", "low", "medium", "high" -> v.trim().lowercase()
        "med", "mid", "normal" -> "medium"
        "max", "deep", "xhigh" -> "high"
        else -> "smart"
    }

    fun stepDown(level: String): String = when (level) { "high" -> "medium"; "medium" -> "low"; else -> "off" }

    fun smart(planned: Boolean, pending: Int): String = if (!planned) "medium" else if (pending > 0) "low" else "high"

    fun plan(model: String, levelIn: String, maxTok: Int): Plan {
        val level = if (levelIn in LEVELS) levelIn else "low"
        val m = model.lowercase()
        val budget = when (level) { "low" -> 1024; "medium" -> 4096; "high" -> 16384; else -> 0 }.coerceAtMost(Math.max(512, maxTok / 2))
        fun kw(on: Boolean) = JSONObject().put("chat_template_kwargs", JSONObject().put("thinking", on).put("enable_thinking", on))
        fun merge(vararg o: JSONObject): JSONObject { val r = JSONObject(); for (x in o) { val k = x.keys(); while (k.hasNext()) { val n = k.next(); r.put(n, x.get(n)) } }; return r }
        fun ef(v: String) = JSONObject().put("reasoning_effort", v)
        val oss = m.contains("gpt-oss")
        val v = ArrayList<JSONObject>()
        if (level == "off") {
            if (oss) { v.add(ef("low")) }
            else { v.add(merge(kw(false), ef("none"))); v.add(kw(false)); v.add(ef("none")) }
        } else if (oss) {
            v.add(ef(level))
        } else {
            v.add(merge(ef(level), kw(true), JSONObject().put("reasoning_budget", budget)))
            v.add(merge(ef(level), kw(true)))
            v.add(kw(true))
            v.add(ef(level))
        }
        val idle = when (level) { "high" -> 300_000; "medium" -> 180_000; else -> 120_000 }
        val total = when (level) { "high" -> 900_000L; "medium" -> 480_000L; else -> 300_000L }
        val temp = if (level == "high" || level == "medium") 0.6 else 0.4
        return Plan(level, v, idle, total, temp, budget)
    }

    fun isTimeout(e: Throwable): Boolean = e is java.net.SocketTimeoutException || (e.message ?: "").contains("took longer", true) || (e.message ?: "").contains("timed out", true)

    /** Plain words for the real cause of a network failure. */
    fun describe(e: Throwable): String = when {
        e is java.net.UnknownHostException -> "no internet or the server name can't be resolved (${e.message})"
        e is java.net.ConnectException -> "can't connect to the server (${e.message})"
        isTimeout(e) -> "timeout: the server was silent too long"
        e is javax.net.ssl.SSLException -> "secure connection failed (${e.message})"
        e is java.io.EOFException || (e.message ?: "").contains("unexpected end of stream", true) -> "the connection was cut by the network or the server"
        (e.message ?: "").contains("reset", true) || (e.message ?: "").contains("broken pipe", true) -> "the connection was reset"
        else -> (e.message ?: e.javaClass.simpleName).take(120)
    }
}
