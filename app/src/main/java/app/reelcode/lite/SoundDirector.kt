package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject

/**
 * Third model slot: the "sound director". It only DECIDES (mood, tempo, instruments, sound-effect cues, ranking and rejection of tracks that already exist).
 * It never generates or hears audio; the audio itself always comes from the fetched libraries, pack sounds and the app's own synthesised effects.
 */
object SoundDirector {
    const val DEFAULT_MODEL = "nvidia/nemotron-3.5-super-vl-120b-a12b"

    private const val SYS = "You are the sound director of a video editor. You do not make audio. You read the script/plan and DECIDE: music mood and genre, tempo in BPM, instruments, how loud it should sit, where sound effects belong, and which of the listed existing tracks fit. " +
        "Music must fit the content: war/history = solemn cinematic strings or low drums, no happy pop; psychology/dark = ambient drones, minimal piano, tension; religious = calm, no instruments with strong beats for sacred recitation (nasheed-style voice-only or very soft pads only if the user wants music; otherwise none); explainer = light upbeat; anime = energetic. " +
        "Answer ONLY with compact JSON, no prose, no markdown."

    fun configured(p: Prefs): Boolean = p.audioOn && (p.audioKey.ifEmpty { p.visionKey.ifEmpty { p.apiKey } }).isNotEmpty()

    private fun ask(p: Prefs, user: String): String {
        val base = p.audioBase.ifEmpty { p.visionBase.ifEmpty { p.baseUrl } }
        val key = p.audioKey.ifEmpty { p.visionKey.ifEmpty { p.apiKey } }
        val model = p.audioModel.ifEmpty { DEFAULT_MODEL }
        if (!p.audioOn) return "error: sound director is switched off in Settings."
        if (key.isEmpty() || base.isEmpty()) return "error: no key for the sound director (Settings > Sound director)."
        fun body(opt: Boolean): String { val b = JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", SYS)).put(JSONObject().put("role", "user").put("content", user))); if (opt) b.put("max_tokens", 700).put("temperature", 0.3); return b.toString() }
        for (opt in listOf(true, false)) {
            try {
                val (code, text) = Http.request("$base/chat/completions", key, body(opt), 90000)
                if (code in 200..299) return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim().take(2500)
                DebugLog.log("sound director HTTP $code ${text.take(200)}")
                if (code == 400 && opt) continue
                return "error: sound director HTTP $code (${text.take(120)})"
            } catch (e: Throwable) { if (!opt) return "error: sound director call failed (${e.javaClass.simpleName}: ${e.message})" }
        }
        return "error: sound director failed"
    }

    /** Offline fallback when no key is set: keyword mood so the agent still gets something sensible. */
    private fun heuristic(text: String): String {
        val t = text.lowercase()
        fun has(vararg w: String) = w.any { t.contains(it) }
        val (mood, q, bpm) = when {
            has("حرب", "war", "battle", "معركة", "اكتوبر", "أكتوبر", "history", "تاريخ") -> Triple("solemn cinematic", listOf("cinematic orchestral strings", "war documentary ambient", "epic drums low"), 70)
            has("نفس", "psycholog", "dark", "مظلم", "قلق", "anxiety", "narcis", "trauma") -> Triple("dark ambient tension", listOf("dark ambient drone", "minimal piano sad", "suspense atmosphere"), 60)
            has("قرآن", "quran", "دين", "islam", "صلاة", "الله", "سيرة", "faith") -> Triple("calm, spiritual, minimal", listOf("soft ambient pad calm", "peaceful drone spiritual"), 60)
            has("anime", "أنمي") -> Triple("energetic", listOf("energetic japanese rock instrumental", "anime opening style"), 140)
            else -> Triple("light upbeat", listOf("corporate upbeat light", "inspiring background acoustic"), 105)
        }
        return JSONObject().put("source", "offline keyword fallback (no sound-director key)").put("mood", mood).put("tempo_bpm", bpm).put("music_queries", JSONArray(q)).toString()
    }

    fun run(p: Prefs, a: JSONObject): String {
        val mode = a.optString("mode", "plan")
        if (mode == "rank") {
            val cands = a.optString("candidates"); if (cands.isBlank()) return "error: give candidates (one track per line: title, creator, length)."
            val u = "Video topic/mood: ${a.optString("script").take(1500)}\nCandidate tracks (existing, not generated):\n${cands.take(2500)}\nReturn JSON {\"ranking\":[{\"n\":<line number>,\"fit\":0-10,\"why\":\"short\"}],\"reject\":[line numbers that clash with the topic or mood or have vocals that fight the voice-over]}"
            val r = ask(p, u); return if (r.startsWith("error")) r + " Choose by title and mood yourself and say it is unverified." else "SOUND DIRECTOR RANKING (decision only): $r"
        }
        val u = "Script / plan:\n${a.optString("script").take(4000)}\nStyle: ${a.optString("style")}. Length seconds: ${a.optString("seconds")}. Has voice-over: ${a.optString("voice", "unknown")}.\n" +
            "Return JSON {\"mood\":\"\",\"genre\":\"\",\"tempo_bpm\":0,\"instruments\":[],\"music_volume\":0.0-1.0,\"duck\":0.0-1.0,\"avoid\":[],\"music_queries\":[3 short English search queries for search_media type audio],\"sfx_cues\":[{\"t\":seconds,\"what\":\"\",\"query\":\"English freesound query\"}],\"no_music\":false}"
        val r = ask(p, u)
        return if (r.startsWith("error")) r + "\nOFFLINE FALLBACK: " + heuristic(a.optString("script") + " " + a.optString("style")) else "SOUND DIRECTOR PLAN (decision only, audio still comes from search_media / pack sounds): $r"
    }
}
