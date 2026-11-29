package app.reelcode.lite

import org.json.JSONObject

/** Context window and max output tokens per model: user override > learned (provider metadata or error text) > rough table > default. */
object ModelLimits {
    class L(val ctx: Int, val out: Int)
    class Parsed(val ctx: Int?, val prompt: Int?, val limit: Int?)

    // Rough public figures by name fragment. Only a starting point: errors from the provider correct them.
    private val table = listOf(
        "gemini" to L(1_000_000, 16384), "claude" to L(200_000, 16384), "gpt-4.1" to L(1_000_000, 16384), "gpt-4o" to L(128_000, 16384),
        "gpt-5" to L(400_000, 32768), "o3" to L(200_000, 32768), "o4" to L(200_000, 32768),
        "deepseek" to L(128_000, 16384), "kimi" to L(128_000, 16384), "qwen3" to L(128_000, 16384), "qwen" to L(128_000, 8192),
        "llama-3.1" to L(128_000, 8192), "llama-3.3" to L(128_000, 8192), "llama-4" to L(512_000, 8192), "nemotron" to L(128_000, 16384),
        "gpt-oss" to L(128_000, 16384), "glm" to L(128_000, 16384), "minimax" to L(200_000, 16384), "mistral" to L(128_000, 8192), "mixtral" to L(32_000, 8192),
        "gemma" to L(128_000, 8192), "grok" to L(128_000, 16384)
    )
    const val DEF_CTX = 64_000
    const val DEF_OUT = 16384

    fun known(model: String): L? { val m = model.lowercase(); return table.firstOrNull { m.contains(it.first) }?.second }

    private fun gi(o: JSONObject, vararg keys: String): Int {
        for (k in keys) { val v = o.optInt(k, 0); if (v > 0) return v }
        return 0
    }

    /** Reads whichever limit fields a provider /models entry carries (OpenRouter, Together, Groq, vLLM, ...). */
    fun fromMeta(o: JSONObject): L? {
        val tp = o.optJSONObject("top_provider")
        var ctx = gi(o, "context_length", "context_window", "max_context_length", "max_model_len", "max_input_tokens", "context_size", "n_ctx")
        if (ctx == 0 && tp != null) ctx = gi(tp, "context_length")
        var out = gi(o, "max_completion_tokens", "max_output_tokens", "max_tokens")
        if (out == 0 && tp != null) out = gi(tp, "max_completion_tokens")
        return if (ctx > 0 || out > 0) L(ctx, out) else null
    }

    fun parseError(body: String): Parsed {
        val b = body.lowercase().replace(",", "")
        fun first(vararg re: String): Int? { for (r in re) { Regex(r).find(b)?.let { m -> m.groupValues[1].toIntOrNull()?.let { return it } } }; return null }
        val ctx = first("maximum context length is (\\d{4,8})", "context (?:length|window)[^0-9]{0,40}(\\d{4,8})", "max_model_len[^0-9]{0,10}(\\d{4,8})")
        val prompt = first("(\\d{2,8}) in the messages", "request has (\\d{2,8}) input tokens", "(?:prompt|messages|input)[^0-9.]{0,30}(\\d{3,8}) tokens")
        val limit = if (b.contains("max_tokens") || b.contains("max_completion_tokens") || b.contains("completion tokens") || b.contains("output tokens"))
            first("(?:less than or equal to|at most|<=|maximum value (?:is|of)|must be (?:less|lower) than)\\s*(\\d{3,7})", "(?:max_tokens|max_completion_tokens)[^0-9]{0,60}(\\d{3,7})") else null
        return Parsed(ctx, prompt, limit)
    }

    /** New max_tokens to retry with after a 400, or null when the error does not look like a size problem. */
    fun retryMax(body: String, sent: Int): Pair<Int, Parsed>? {
        val b = body.lowercase()
        val p = parseError(body)
        val sizeRelated = b.contains("max_tokens") || b.contains("max_completion_tokens") || b.contains("context") || b.contains("too large") || b.contains("too long") || b.contains("exceed")
        if (!sizeRelated) return null
        var n: Int? = null
        if (p.ctx != null && p.prompt != null) n = p.ctx - p.prompt - 300
        if (p.limit != null && p.limit < sent) n = if (n == null) p.limit else Math.min(n, p.limit)
        if (n == null) n = sent / 2
        n = Math.max(512, n)
        if (n >= sent) n = sent / 2
        if (n < 512) return null
        return Pair(n, p)
    }

    /** Characters of history allowed in a request. About 3 chars per token (Arabic and JSON are token heavy), with a safety margin. */
    fun historyChars(ctx: Int, out: Int, fixedChars: Int): Int {
        val tokens = ctx - out - 1500
        val chars = (tokens * 3.0 * 0.8).toInt() - fixedChars
        return chars.coerceIn(6000, 1_500_000)
    }
}
