package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject

/**
 * Scored rubric instead of a plain PASS/REJECT. Five dimensions, 0-10 each, computed deterministically from the timeline and the
 * storyboard (no model needed), then blended with the vision model's own per-dimension scores when it gave them.
 * The per-scene PASS/REJECT gate stays; this is the quality number the app records, compares and feeds back to planning.
 */
object Judge {
    /** Last per-dimension scores the vision model reported (parsed from its SCORES line). */
    var vision: JSONObject? = null

    val DIMS = listOf("richness", "variety", "relevance", "motion", "captions")
    private val W = mapOf("richness" to 0.25, "variety" to 0.20, "relevance" to 0.20, "motion" to 0.15, "captions" to 0.20)

    fun visionFrom(text: String) {
        try {
            val m = Regex("(?i)SCORES:\\s*([^\\n]+)").find(text) ?: return
            val o = JSONObject()
            for (p in m.groupValues[1].split(',', ';')) {
                val kv = p.split('=', ':')
                if (kv.size < 2) continue
                val k = kv[0].trim().lowercase()
                val v = kv[1].trim().toDoubleOrNull() ?: continue
                if (k in DIMS) o.put(k, v.coerceIn(0.0, 10.0))
            }
            if (o.length() > 0) vision = o
        } catch (_: Throwable) {}
    }

    fun grade(total: Double): String = when {
        total >= 8.0 -> "A"
        total >= 6.5 -> "B"
        total >= 5.0 -> "C"
        else -> "D"
    }

    private fun totalOf(d: JSONObject): Double {
        var t = 0.0
        for (k in DIMS) t += (W[k] ?: 0.0) * d.optDouble(k, 0.0)
        return Math.round(t * 10) / 10.0
    }

    /** Scene windows from the storyboard; the whole video when there is no plan. */
    private fun windows(root: JSONObject, plan: JSONObject?): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        val sc = plan?.optJSONArray("scenes")
        if (sc != null && sc.length() > 0) {
            var t = 0.0
            for (i in 0 until sc.length()) {
                val o = sc.getJSONObject(i); val st = if (o.has("start")) o.optDouble("start") else t
                val d = o.optDouble("dur", 4.0)
                out.add(st to (st + Math.max(0.5, d))); t = st + Math.max(0.5, d)
            }
        } else {
            var d = 0.0
            val tr = root.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tr.length()) { val cs = tr.getJSONObject(i).optJSONArray("clips") ?: continue
                for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); d = Math.max(d, c.optDouble("start", 0.0) + c.optDouble("dur", 0.0)) } }
            if (d > 0.2) out.add(0.0 to d)
        }
        return out
    }

    /** Deterministic rubric from what is actually on the timeline. */
    fun score(root: JSONObject, plan: JSONObject?): JSONObject {
        val notes = ArrayList<String>()
        val wins = windows(root, plan)
        val tr = root.optJSONArray("tracks") ?: JSONArray()
        class C(val s: Double, val e: Double, val kind: String, val nm: String, val full: Boolean, val moving: Boolean, val text: String, val trans: String)
        val clips = ArrayList<C>()
        val re = Regex("^assets/svg_(.*)_\\d+\\.png$")
        for (i in 0 until tr.length()) {
            val t = tr.getJSONObject(i); val cs = t.optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j); val k = clipKind(t, c); if (k == "audio") continue
                val s = c.optDouble("start", 0.0)
                val m = re.find(c.optString("src"))
                val nm = (m?.groupValues?.get(1) ?: "").replace('_', '-').lowercase()
                val full = c.optDouble("w", 1.0) >= 0.9 && c.optDouble("h", 1.0) >= 0.9
                val moving = c.optString("anim", "none") != "none" || c.has("kf") || c.optDouble("kbz1", 1.0) != c.optDouble("kbz0", 1.0)
                clips.add(C(s, s + c.optDouble("dur", 0.0), k, nm, full, moving, c.optString("text"), c.optString("trans")))
            }
        }
        var items = 0; var richScenes = 0; var groundScenes = 0; var motionScenes = 0; var textScenes = 0; var longLines = 0; var textLines = 0
        val bgs = HashSet<String>(); val kinds = HashSet<String>()
        for ((s, e) in wins) {
            var n = 0; var g = 0; var mv = 0; var tx = 0; var bg = ""
            for (c in clips) {
                val ov = Math.min(c.e, e) - Math.max(c.s, s)
                if (ov < 0.35 * Math.min(e - s, Math.max(0.3, c.e - c.s))) continue
                if (c.kind == "text") {
                    tx++
                    val words = c.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
                    textLines += Math.max(1, c.text.count { it == '\n' } + 1)
                    if (words > 14) longLines++
                    continue
                }
                if (c.nm.startsWith("bg-") || c.nm.startsWith("sc-") || c.full) { bg = c.nm.ifEmpty { "photo" }; bgs.add(bg); continue }
                n++
                kinds.add(c.nm.substringBefore('-'))
                if (Regex("ground|hill|floor|grass|bench|log|rock|stage|road|desk|table|street|stump|rug|platform|shore|dune").containsMatchIn(c.nm)) g++
                if (c.moving) mv++
            }
            items += n
            if (n >= 5) richScenes++
            if (g > 0 || bg.startsWith("sc-")) groundScenes++
            if (mv > 0) motionScenes++
            if (tx > 0) textScenes++
        }
        val scenes = Math.max(1, wins.size)
        val avgItems = items.toDouble() / scenes
        val richness = (avgItems / 6.0 * 10.0).coerceIn(0.0, 10.0)
        if (richScenes < scenes) notes.add("${scenes - richScenes} scene(s) have fewer than 5 foreground items")
        // variety: backdrop changes, element reuse, transitions, family spread
        val distinctBg = bgs.size.toDouble() / scenes
        val reuse = if (items > 0) 1.0 - (kinds.size.toDouble() / Math.max(1, items)) else 0.0
        val trans = clips.map { it.trans }.filter { it.isNotEmpty() && it != "none" }.toSet()
        val variety = ((distinctBg * 5.0) + ((1.0 - reuse) * 2.5) + (Math.min(3, trans.size) / 3.0 * 2.5)).coerceIn(0.0, 10.0)
        if (distinctBg < 0.6) notes.add("backdrops repeat: ${bgs.size} different for $scenes scenes")
        if (trans.size < 2) notes.add("only ${trans.size} transition kind(s) in the whole video")
        // relevance: storyboard coverage and text on screen
        var cov = 0.0; var covN = 0
        val sc = plan?.optJSONArray("scenes")
        if (sc != null && sc.length() > 0) {
            for (i in 0 until sc.length()) {
                val o = sc.getJSONObject(i); covN++
                var p = 0.0
                if (o.optString("idea").isNotBlank()) p += 0.34
                if (o.optString("visual").isNotBlank()) p += 0.33
                val asset = o.optString("asset").lowercase()
                if (asset in listOf("photo", "footage", "kit")) { if (o.optString("query").isNotBlank()) p += 0.33 } else p += 0.33
                cov += p
            }
        }
        val coverage = if (covN > 0) cov / covN else 0.6
        val textCover = textScenes.toDouble() / scenes
        val relevance = ((coverage * 6.0) + (textCover * 4.0)).coerceIn(0.0, 10.0)
        if (textCover < 0.9) notes.add("${scenes - textScenes} scene(s) have no text at all")
        // motion
        val motion = (motionScenes.toDouble() / scenes * 10.0).coerceIn(0.0, 10.0)
        if (motionScenes < scenes) notes.add("${scenes - motionScenes} scene(s) have nothing animated")
        // captions
        var cap = 10.0
        if (textCover < 0.9) cap -= 3.0 * (1.0 - textCover)
        if (longLines > 0) cap -= Math.min(4.0, longLines * 0.7)
        if (textLines > 0 && textLines > scenes * 3) cap -= 1.5
        val captions = cap.coerceIn(0.0, 10.0)
        val d = JSONObject()
        d.put("richness", Math.round(richness * 10) / 10.0).put("variety", Math.round(variety * 10) / 10.0)
            .put("relevance", Math.round(relevance * 10) / 10.0).put("motion", Math.round(motion * 10) / 10.0)
            .put("captions", Math.round(captions * 10) / 10.0)
        val t = totalOf(d)
        d.put("total", t).put("grade", grade(t)).put("scenes", scenes).put("source", "code")
        val na = JSONArray(); notes.take(6).forEach { na.put(it) }; d.put("notes", na)
        return d
    }

    /** 60% code, 40% vision when the vision model gave its own scores. */
    fun blend(det: JSONObject, vis: JSONObject?): JSONObject {
        if (vis == null || vis.length() == 0) return det
        val out = JSONObject()
        for (k in DIMS) {
            val dv = det.optDouble(k, 0.0)
            val vv = vis.optDouble(k, -1.0)
            val f = if (vv < 0) dv else dv * 0.6 + vv * 0.4
            out.put(k, Math.round(f * 10) / 10.0)
        }
        val t = totalOf(out)
        out.put("total", t).put("grade", grade(t)).put("scenes", det.optInt("scenes", 0)).put("source", "code+vision")
        out.put("notes", det.optJSONArray("notes") ?: JSONArray())
        return out
    }

    /** Storyboard-only score, used to decide whether a second candidate plan is worth the turn. */
    fun planScore(plan: JSONObject): Double {
        val sc = plan.optJSONArray("scenes") ?: return 0.0
        if (sc.length() == 0) return 0.0
        var s = 0.0
        val assets = HashSet<String>()
        for (i in 0 until sc.length()) {
            val o = sc.getJSONObject(i)
            var p = 0.0
            if (o.optString("idea").isNotBlank()) p += 1.6
            if (o.optString("visual").isNotBlank()) p += 1.4
            if (o.optString("text").isNotBlank()) p += 1.2
            if (o.optString("motion").isNotBlank()) p += 1.2
            val asset = o.optString("asset").lowercase()
            if (asset in listOf("photo", "footage", "kit")) { if (o.optString("query").isNotBlank()) p += 1.6 } else if (asset in listOf("diagram", "drawn", "text")) p += 1.6
            if (asset.isNotEmpty()) assets.add(asset)
            s += p
        }
        var score = s / (sc.length() * 7.0) * 10.0
        if (sc.length() < 5) score -= 1.0
        if (assets.size < 2) score -= 0.5
        return Math.round(score.coerceIn(0.0, 10.0) * 10) / 10.0
    }
}
