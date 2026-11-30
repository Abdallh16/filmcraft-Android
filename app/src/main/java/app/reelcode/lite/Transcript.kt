package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject

/** Parses a transcript with timings in seconds (SRT, VTT, "start end text", "start text", JSON) into segments. */
object Transcript {
    class Seg(val start: Double, val end: Double, val text: String)

    private const val T = "(?:\\d+:)?\\d{1,2}:\\d{2}(?:[.,]\\d+)?|\\d+(?:[.,]\\d+)?"
    private val two = Regex("^\\[?\\s*($T)\\s*(?:-->|-|\\u2013|\\u2014|to|\\u2192|,|\\s)\\s*($T)\\s*\\]?\\s*[:\\-\\u2013]?\\s*(.+)$")
    private val one = Regex("^\\[?\\s*($T)\\s*\\]?\\s*[:\\-\\u2013]?\\s+(.+)$")
    private val srtTime = Regex("^\\s*($T)\\s*-->\\s*($T)")

    fun sec(t: String): Double {
        val p = t.replace(',', '.').split(':')
        var v = 0.0; for (x in p) v = v * 60 + x.toDouble(); return v
    }

    fun parse(raw: String): List<Seg> {
        val text = raw.trim().removePrefix("\uFEFF")
        if (text.startsWith("[") || text.startsWith("{")) try {
            val a = if (text.startsWith("[")) JSONArray(text) else JSONObject(text).optJSONArray("segments") ?: JSONArray()
            val out = ArrayList<Seg>()
            for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue; val s = o.optDouble("start", Double.NaN); val e = if (o.has("end")) o.optDouble("end") else s + o.optDouble("dur", 2.0); val t = o.optString("text"); if (!s.isNaN() && t.isNotBlank()) out.add(Seg(s, e, t.trim())) }
            if (out.isNotEmpty()) return fix(out)
        } catch (_: Throwable) {}
        val lines = text.lines().map { it.trim() }
        val out = ArrayList<Seg>()
        // SRT / VTT blocks
        if (lines.any { it.contains("-->") }) {
            var i = 0
            while (i < lines.size) {
                val m = srtTime.find(lines[i])
                if (m != null) {
                    val sb = StringBuilder(); var j = i + 1
                    while (j < lines.size && lines[j].isNotEmpty() && !lines[j].contains("-->")) { if (sb.isNotEmpty()) sb.append(' '); sb.append(lines[j].replace(Regex("<[^>]+>"), "")); j++ }
                    if (sb.isNotBlank()) out.add(Seg(sec(m.groupValues[1]), sec(m.groupValues[2]), sb.toString().trim()))
                    i = j
                } else i++
            }
            if (out.isNotEmpty()) return fix(out)
        }
        val starts = ArrayList<Pair<Double, String>>()
        for (l in lines) {
            if (l.isEmpty()) continue
            val m2 = two.find(l)
            if (m2 != null) { val s = sec(m2.groupValues[1]); val e = sec(m2.groupValues[2]); if (e > s && e - s < 120) { out.add(Seg(s, e, m2.groupValues[3].trim())); continue } }
            val m1 = one.find(l)
            if (m1 != null) starts.add(Pair(sec(m1.groupValues[1]), m1.groupValues[2].trim()))
        }
        if (out.isEmpty() && starts.isNotEmpty()) {
            for (i in starts.indices) { val s = starts[i].first; val e = if (i + 1 < starts.size) starts[i + 1].first else s + Math.max(2.0, starts[i].second.length / 13.0); out.add(Seg(s, e, starts[i].second)) }
        }
        return fix(out)
    }

    private fun fix(l: List<Seg>): List<Seg> {
        val s = l.sortedBy { it.start }
        return s.mapIndexed { i, g -> var e = g.end; if (e <= g.start) e = g.start + 2.0; if (i + 1 < s.size && e > s[i + 1].start + 0.01 && s[i + 1].start > g.start) e = s[i + 1].start; Seg(g.start, e, g.text) }
    }

    fun toJson(l: List<Seg>): JSONArray { val a = JSONArray(); for (g in l) a.put(JSONObject().put("start", Math.round(g.start * 100) / 100.0).put("dur", Math.round((g.end - g.start) * 100) / 100.0).put("text", g.text)); return a }
}
