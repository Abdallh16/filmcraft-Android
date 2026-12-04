package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Cut-rhythm engine: the pacing side of editing, enforced at render time instead of described in the prompt.
 *
 * It reads the timeline's visual shots (video and image clips), the transcript segments and the music beat grid,
 * then answers three questions a professional editor answers before a cut is locked:
 *   1. Is the average shot length inside the band that fits this video's length? (a 40 s reel cut at 7 s a shot is dead)
 *   2. Does the rhythm vary, or does it tick like a metronome? (three shots of the same length in a row is a machine)
 *   3. Do the cuts land where the sound says they should - on the end of a spoken phrase, or on a beat?
 *
 * Nothing here changes how frames are encoded. It only measures the timeline and blocks a render whose rhythm is flat.
 */
object Pace {

    class Shot(val id: String, val start: Double, val dur: Double, val kind: String, val trans: String, val moving: Boolean) {
        val end: Double get() = start + dur
    }

    /** Visual shots in timeline order: video and image clips, longest track wins when they overlap. */
    fun shots(root: JSONObject): List<Shot> {
        val out = ArrayList<Shot>()
        val tracks = root.optJSONArray("tracks") ?: return out
        for (i in 0 until tracks.length()) {
            val tr = tracks.getJSONObject(i)
            val type = tr.optString("type")
            if (type != "video" && type != "image") continue
            val clips = tr.optJSONArray("clips") ?: continue
            for (j in 0 until clips.length()) {
                val c = clips.getJSONObject(j)
                val kind = clipKind(tr, c)
                if (kind != "video" && kind != "image") continue
                val d = c.optDouble("dur", 0.0)
                if (d < 0.05) continue
                val moving = c.optString("anim", "none") != "none" || c.has("kf") ||
                    c.optDouble("kbz1", 1.0) != c.optDouble("kbz0", 1.0) || c.optString("kb", "").isNotEmpty()
                out.add(Shot(c.optString("id", "s$j"), c.optDouble("start", 0.0), d, kind, c.optString("trans", "none"), moving))
            }
        }
        return out.sortedBy { it.start }
    }

    private fun transcriptEnds(dir: File): List<Double> = try {
        val f = File(dir, "transcript.json")
        if (!f.exists()) emptyList() else {
            val segs = JSONObject(f.readText()).optJSONArray("segments") ?: JSONArray()
            (0 until segs.length()).mapNotNull { i ->
                val o = segs.optJSONObject(i) ?: return@mapNotNull null
                o.optDouble("start", 0.0) + o.optDouble("dur", 0.0)
            }.sorted()
        }
    } catch (_: Throwable) { emptyList() }

    /** Beats per minute the agent set on the music clip, 0 when unknown (we do not decode audio to guess it). */
    private fun bpm(root: JSONObject): Double {
        val tracks = root.optJSONArray("tracks") ?: return 0.0
        for (i in 0 until tracks.length()) {
            val tr = tracks.getJSONObject(i)
            if (tr.optString("type") != "audio") continue
            val clips = tr.optJSONArray("clips") ?: continue
            for (j in 0 until clips.length()) {
                val c = clips.getJSONObject(j)
                if (c.optString("role", "music") == "music") {
                    val b = c.optDouble("bpm", 0.0)
                    if (b in 40.0..220.0) return b
                }
            }
        }
        return 0.0
    }

    /** Target average shot length band (seconds) for a video this long. */
    private fun band(total: Double): Pair<Double, Double> = when {
        total <= 35.0 -> 1.2 to 3.2
        total <= 70.0 -> 1.6 to 4.2
        total <= 150.0 -> 2.2 to 6.0
        else -> 3.0 to 8.0
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

    /** Full rhythm analysis as text for the model: what the cuts are doing, and the exact fix for the worst offender. */
    fun report(dir: File, root: JSONObject): String {
        val sh = shots(root)
        if (sh.size < 2) return "PACE: fewer than two visual shots, nothing to measure yet."
        val total = sh.last().end
        val (lo, hi) = band(total)
        val asl = sh.sumOf { it.dur } / sh.size
        val sb = StringBuilder()
        sb.append("PACE (cut rhythm, ").append(sh.size).append(" shots, ").append(f1(total)).append("s)\n")
        sb.append("average shot ").append(f1(asl)).append("s, target for this length: ").append(f1(lo)).append("-").append(f1(hi)).append("s")
        sb.append(if (asl > hi) " -> CUT FASTER, your shots are too long\n" else if (asl < lo) " -> HOLD LONGER, the cuts are frantic\n" else " -> inside the band\n")

        // metronome: runs of near-identical lengths
        var run = 1; var runStart = 0; val flat = ArrayList<Pair<Int, Int>>()
        for (i in 1 until sh.size) {
            val a = sh[i - 1].dur; val b = sh[i].dur
            if (Math.abs(a - b) <= Math.max(0.08, 0.12 * Math.max(a, b))) { run++; if (run == 2) runStart = i - 1 } else { if (run >= 3) flat.add(runStart to run); run = 1 }
        }
        if (run >= 3) flat.add(runStart to run)
        if (flat.isEmpty()) sb.append("variation: good, no metronome runs\n")
        else for ((st, n) in flat) {
            sb.append("METRONOME: shots ").append(st + 1).append("-").append(st + n).append(" are all about ").append(f1(sh[st].dur)).append("s. ")
            val target = sh[st].start + Math.max(0.8, sh[st].dur * 0.65)
            sb.append("Shorten the first of them to about ").append(f1(Math.max(0.8, sh[st].dur * 0.65))).append("s (end it at ").append(f1(target)).append("s) and let the next one breathe longer.\n")
        }

        // transitions: repeated family
        val fam = sh.map { if (it.trans == "none") "none" else it.trans.substringBefore('-') }
        var trun = 1
        for (i in 1 until fam.size) {
            if (fam[i] == fam[i - 1] && fam[i] != "none") { trun++; if (trun == 3) sb.append("TRANSITIONS: the same '").append(fam[i]).append("' family three cuts in a row; vary it (at most 2 in a row).\n") } else trun = 1
        }

        // phrase ends
        val ends = transcriptEnds(dir)
        if (ends.isNotEmpty()) {
            var onPhrase = 0
            for (s in sh) if (ends.any { Math.abs(it - s.end) <= 0.35 }) onPhrase++
            val pct = onPhrase * 100 / sh.size
            sb.append("phrase ends: ").append(pct).append("% of cuts land on the end of a spoken phrase")
            sb.append(if (pct >= 60) " -> good\n" else " -> too few; a cut mid-sentence fights the voice. Move these cuts onto segment ends: " + sh.filter { s -> ends.none { Math.abs(it - s.end) <= 0.35 } }.take(4).joinToString(", ") { "shot at " + f1(it.start) + "s (ends " + f1(it.end) + "s)" } + "\n")
        }

        // beat grid
        val b = bpm(root)
        if (b > 0.0) {
            val step = 60.0 / b
            var onBeat = 0
            for (s in sh) { val k = Math.round(s.end / step); if (Math.abs(k * step - s.end) <= 0.12) onBeat++ }
            val pct = onBeat * 100 / sh.size
            sb.append("beat (").append(f1(b)).append(" bpm, ").append(f1(step)).append("s grid): ").append(pct).append("% of cuts on a beat")
            sb.append(if (pct >= 60) " -> good\n" else " -> snap the off-beat cuts to the nearest beat\n")
        }

        // the concrete worst offender
        val longest = sh.maxByOrNull { it.dur }
        if (longest != null && longest.dur > hi + 1.0) sb.append("LONGEST SHOT: ").append(f1(longest.dur)).append("s at ").append(f1(longest.start)).append("s").append(if (longest.moving) "" else " and it is completely static").append(". Cut it down to about ").append(f1(hi)).append("s or add motion.\n")
        return sb.toString().trim()
    }

    /** Hard gate for render_video: empty when the rhythm is acceptable, otherwise the blocking reason and the fix. */
    fun blocking(dir: File, root: JSONObject): String {
        val sh = shots(root)
        if (sh.size < 3) return ""
        val total = sh.last().end
        val (lo, hi) = band(total)
        val asl = sh.sumOf { it.dur } / sh.size
        val issues = ArrayList<String>()

        // a run of three shots of the same length: the machine rhythm
        var run = 1
        for (i in 1 until sh.size) {
            val a = sh[i - 1].dur; val b = sh[i].dur
            if (Math.abs(a - b) <= Math.max(0.08, 0.12 * Math.max(a, b))) { run++; if (run >= 3) { issues.add("shots ${i - 1}-${i + 1} are all about ${f1(b)}s long (a metronome)"); run = 2 } } else run = 1
        }
        // dead pacing: way over the band, and flat on top of it
        if (asl > hi * 1.5) issues.add("average shot is ${f1(asl)}s, the target for a ${f1(total)}s video is ${f1(lo)}-${f1(hi)}s")
        // cuts fighting the voice
        val ends = transcriptEnds(dir)
        if (ends.size >= 3 && total <= 150.0) {
            val onPhrase = sh.count { s -> ends.any { Math.abs(it - s.end) <= 0.35 } }
            if (onPhrase * 100 / sh.size < 40) issues.add("only ${onPhrase * 100 / sh.size}% of cuts land on the end of a spoken phrase; the voice-over has timings, use them")
        }
        if (issues.isEmpty()) return ""
        return "RENDER BLOCKED by the pace check (flat rhythm):\n- " + issues.joinToString("\n- ") +
            "\n\nThis is the difference between an edit and a slideshow. Fix it, then render again:\n" +
            report(dir, root) + "\n\nHow: change clip durations and starts (update_clip dur/start), split a long shot (split_clip), or trim (trim). Keep the total length, move the cut, do not just add more elements."
    }
}
