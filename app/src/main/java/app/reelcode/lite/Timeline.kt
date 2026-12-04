package app.reelcode.lite

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Source of truth for the edit: canvas + tracks + clips. Mutated on the UI thread only. */
fun clipKind(tr: JSONObject, c: JSONObject): String = c.optString("kind").ifEmpty { tr.optString("type") }

/** Detects image/video/audio from the first bytes of the file (names may have no or a wrong extension), falling back to the extension. */
fun sniffKind(f: File?, src: String): String {
    try {
        if (f != null && f.exists() && f.length() > 12) {
            val b = ByteArray(16)
            val n = f.inputStream().use { it.read(b) }
            fun at(i: Int, s: String) = n >= i + s.length && String(b, i, s.length, Charsets.ISO_8859_1) == s
            val u = { i: Int -> b[i].toInt() and 0xFF }
            if (u(0) == 0xFF && u(1) == 0xD8) return "image"
            if (u(0) == 0x89 && at(1, "PNG")) return "image"
            if (at(0, "GIF8") || at(0, "BM")) return "image"
            if (at(0, "RIFF") && at(8, "WEBP")) return "image"
            if (at(0, "RIFF") && at(8, "WAVE")) return "audio"
            if (at(0, "ID3") || at(0, "OggS") || at(0, "fLaC")) return "audio"
            if (u(0) == 0xFF && (u(1) and 0xE0) == 0xE0) return "audio"
            if (at(4, "ftyp")) { return if (at(8, "M4A") || at(8, "M4B")) "audio" else "video" }
            if (u(0) == 0x1A && u(1) == 0x45) return "video"
            if (at(0, "<svg") || at(0, "<?xml")) return "svg"
        }
    } catch (_: Throwable) {}
    return extKind(src)
}

fun extKind(src: String): String {
    val n = src.lowercase()
    return when {
        n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".bmp") || n.endsWith(".gif") -> "image"
        n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".aac") || n.endsWith(".wav") || n.endsWith(".ogg") || n.endsWith(".flac") || n.endsWith(".opus") -> "audio"
        else -> "video"
    }
}

/** Source seconds needed vs available: clamp video/audio duration to the source length. */
fun clampMediaDur(c: JSONObject) {
    val src = c.optDouble("srcDur", 0.0)
    if (src > 0) {
        val sp = Math.max(0.1, c.optDouble("speed", 1.0))
        val max = Math.max(0.2, (src - c.optDouble("in", 0.0)) / sp)
        if (c.optDouble("dur", 0.0) > max) c.put("dur", max)
    }
}

class Timeline(val project: Project) {
    var root = JSONObject()
    private val file = File(project.dir.parentFile, "timeline.json")

    init { load() }

    fun load() {
        root = try { if (file.exists()) JSONObject(file.readText()) else fresh() } catch (_: Throwable) { fresh() }
        if (!root.has("tracks")) root = fresh()
        try { val tr = root.getJSONArray("tracks"); for (i in 0 until tr.length()) { val cs = tr.getJSONObject(i).getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j)
            for (k in listOf("text", "name")) if (c.has(k) && c.optString(k).indexOf('\\') >= 0) c.put(k, TextFix.fix(c.optString(k))) } } } catch (_: Throwable) {}
    }

    fun fresh(): JSONObject {
        val r = JSONObject().put("width", 720).put("height", 1280).put("fps", 30).put("seq", 0)
        val t = JSONArray()
        for ((type, name) in listOf("text" to "Text", "image" to "Image", "video" to "Video", "audio" to "Audio")) {
            t.put(JSONObject().put("id", "t_$type").put("type", type).put("name", name).put("muted", false).put("clips", JSONArray()))
        }
        r.put("tracks", t)
        return r
    }

    private val undoStack = ArrayList<String>()
    private val redoStack = ArrayList<String>()
    fun snapshot() { undoStack.add(root.toString()); if (undoStack.size > 40) undoStack.removeAt(0); redoStack.clear() }
    fun canUndo() = undoStack.isNotEmpty()
    fun canRedo() = redoStack.isNotEmpty()
    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        redoStack.add(root.toString())
        root = JSONObject(undoStack.removeAt(undoStack.size - 1)); save(); return true
    }
    fun redo(): Boolean {
        if (redoStack.isEmpty()) return false
        undoStack.add(root.toString())
        root = JSONObject(redoStack.removeAt(redoStack.size - 1)); save(); return true
    }
    fun reset() { snapshot(); root = fresh(); save() }
    fun save() { try { file.writeText(root.toString()) } catch (_: Throwable) {} }

    val width: Int get() = root.optInt("width", 720)
    val height: Int get() = root.optInt("height", 1280)
    val fps: Int get() = root.optInt("fps", 30).coerceIn(5, 30)
    fun tracks(): JSONArray = root.getJSONArray("tracks")

    /**
     * Re-lays out every clip for a new canvas so nothing leaves the frame. Positions (x,y) are fractions and follow the canvas.
     * Text size and the size of contained graphics are scaled by min(newW/baseW, newH/baseH), measured from the canvas they were first authored on,
     * so going back to that canvas restores them exactly. Full-canvas graphics switch to cover so they fill any aspect.
     */
    fun relayoutForCanvas(ow: Int, oh: Int, nw: Int, nh: Int) {
        if (ow <= 0 || oh <= 0 || (ow == nw && oh == nh)) return
        val a = tracks()
        for (i in 0 until a.length()) {
            val tr = a.getJSONObject(i)
            val cs = tr.optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                val kind = clipKind(tr, c)
                if (kind == "text") {
                    if (!c.has("sz0")) { c.put("sz0", c.optDouble("size", 64.0)); c.put("cw0", ow); c.put("ch0", oh) }
                    val s = Math.min(nw.toDouble() / c.optInt("cw0", ow), nh.toDouble() / c.optInt("ch0", oh))
                    c.put("size", Math.max(8L, Math.round(c.optDouble("sz0") * s)).toInt())
                } else if (kind == "image" || kind == "video") {
                    val w = c.optDouble("w", 1.0); val h = c.optDouble("h", 1.0)
                    if (c.optString("fit", "cover") != "contain") continue
                    if (w >= 0.98 && h >= 0.98 && !c.has("w0")) { c.put("fit", "cover"); continue }
                    if (!c.has("w0")) { c.put("w0", w); c.put("h0", h); c.put("cw0", ow); c.put("ch0", oh) }
                    val cw0 = c.optInt("cw0", ow); val ch0 = c.optInt("ch0", oh)
                    val s = Math.min(nw.toDouble() / cw0, nh.toDouble() / ch0)
                    c.put("w", c.optDouble("w0") * cw0 * s / nw); c.put("h", c.optDouble("h0") * ch0 * s / nh)
                }
            }
        }
    }

    fun scaleTextForCanvas(oldShort: Int, newShort: Int) {
        if (oldShort <= 0 || oldShort == newShort) return
        val k = newShort.toDouble() / oldShort
        val a = tracks()
        for (i in 0 until a.length()) {
            val cs = a.getJSONObject(i).optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (c.optString("kind") == "text" && c.has("size")) c.put("size", Math.round(c.optDouble("size") * k).toInt()) }
        }
    }

    fun setCanvas(w: Int, h: Int, fps: Int? = null) {
        root.put("width", w).put("height", h)
        if (fps != null) root.put("fps", fps.coerceIn(5, 30))
        save()
    }

    fun track(id: String): JSONObject? {
        val a = tracks()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) return a.getJSONObject(i)
        return null
    }

    fun firstTrackOfType(type: String): JSONObject? {
        val a = tracks()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("type") == type) return a.getJSONObject(i)
        return null
    }

    fun findClip(id: String): Pair<JSONObject, JSONObject>? {
        val a = tracks()
        for (i in 0 until a.length()) {
            val tr = a.getJSONObject(i)
            val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) if (cs.getJSONObject(j).optString("id") == id) return Pair(tr, cs.getJSONObject(j))
        }
        return null
    }

    fun nextId(prefix: String): String {
        val n = root.optInt("seq", 0) + 1
        root.put("seq", n)
        return "$prefix$n"
    }

    fun addTrack(type: String, name: String? = null): JSONObject {
        val cnt = (0 until tracks().length()).count { tracks().getJSONObject(it).optString("type") == type } + 1
        val label = name ?: (type.replaceFirstChar { it.uppercase() } + " " + cnt)
        val t = JSONObject().put("id", nextId("t")).put("type", type).put("name", label).put("muted", false).put("clips", JSONArray())
        // keep video tracks below everything else, audio last
        val a = tracks()
        val out = JSONArray()
        var inserted = false
        val rank = mapOf("text" to 0, "image" to 1, "video" to 2, "audio" to 3)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (!inserted && (rank[o.optString("type")] ?: 0) > (rank[type] ?: 0)) { out.put(t); inserted = true }
            out.put(o)
        }
        if (!inserted) out.put(t)
        root.put("tracks", out)
        save()
        return t
    }

    fun addClip(trackId: String, f: JSONObject): JSONObject? {
        val tr = track(trackId) ?: return null
        val c = JSONObject(f.toString())
        c.put("id", nextId("c"))
        if (!c.has("start")) c.put("start", 0.0)
        if (!c.has("dur") || c.optDouble("dur", 0.0) <= 0.0) c.put("dur", 3.0)
        tr.getJSONArray("clips").put(c)
        save()
        return c
    }

    fun deleteClip(id: String): Boolean {
        val p = findClip(id) ?: return false
        val cs = p.first.getJSONArray("clips")
        val out = JSONArray()
        for (i in 0 until cs.length()) if (cs.getJSONObject(i).optString("id") != id) out.put(cs.getJSONObject(i))
        p.first.put("clips", out)
        save()
        return true
    }

    fun split(id: String, t: Double): String? {
        val p = findClip(id) ?: return null
        val c = p.second
        val s = c.optDouble("start")
        val d = c.optDouble("dur")
        if (t <= s + 0.1 || t >= s + d - 0.1) return null
        val n = JSONObject(c.toString())
        n.put("id", nextId("c"))
        n.put("start", t)
        n.put("dur", s + d - t)
        if (c.has("src") && (p.first.optString("type") == "video" || p.first.optString("type") == "audio"))
            n.put("in", c.optDouble("in", 0.0) + (t - s) * c.optDouble("speed", 1.0))
        val kf = c.optJSONObject("kf")
        if (kf != null) {
            val nk = JSONObject(); val ok = JSONObject()
            for (p in kf.keys()) {
                val arr = kf.getJSONArray(p); val a1 = JSONArray(); val a2 = JSONArray()
                for (i in 0 until arr.length()) {
                    val k = arr.getJSONObject(i)
                    if (k.optDouble("t") <= t - s) a1.put(k)
                    val k2 = JSONObject(k.toString()); k2.put("t", Math.max(0.0, k.optDouble("t") - (t - s))); a2.put(k2)
                }
                ok.put(p, a1); nk.put(p, a2)
            }
            c.put("kf", ok); n.put("kf", nk)
        }
        c.put("dur", t - s)
        p.first.getJSONArray("clips").put(n)
        save()
        return n.optString("id")
    }

    fun duration(): Double {
        var m = 0.0
        val a = tracks()
        for (i in 0 until a.length()) {
            val cs = a.getJSONObject(i).getJSONArray("clips")
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                m = Math.max(m, c.optDouble("start", 0.0) + c.optDouble("dur", 0.0))
            }
        }
        return m
    }

    fun hasVideo(): Boolean {
        val a = tracks()
        for (i in 0 until a.length()) {
            val tr = a.getJSONObject(i)
            if (tr.optString("type") == "video" && tr.getJSONArray("clips").length() > 0) return true
        }
        return false
    }



    /** STRICT scene judge (code, deterministic): returns "ok" or a REJECTED list. Sparse scene, empty background, floating character, no motion. */
    fun sceneCheck(s0: Double, e0: Double): String {
        try { separateTexts() } catch (_: Throwable) {}
        val iss = ArrayList<String>(); val a = tracks()
        var backdrop = 0; var flat = 0; var rich = 0; var ground = 0; var chars = 0; var props = 0; var moving = 0; var photoFull = false; var texts = 0
        val names = ArrayList<String>()
        val re = Regex("^assets/svg_(.*)_\\d+\\.png$")
        for (i in 0 until a.length()) { val tr = a.getJSONObject(i); val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(tr, c); if (k == "audio") continue
                val st = c.optDouble("start", 0.0); val en = st + c.optDouble("dur", 0.0)
                val ov = Math.min(en, e0) - Math.max(st, s0); if (ov < 0.4 * Math.min(e0 - s0, Math.max(0.1, en - st))) continue
                if (c.optBoolean("hidden", false)) continue
                if (k == "text") { texts++; continue }
                val src = c.optString("src"); val m = re.find(src); val nm = (m?.groupValues?.get(1) ?: "").lowercase()
                val full = c.optDouble("w", 1.0) >= 0.9 && c.optDouble("h", 1.0) >= 0.9
                if (m == null) { if (full) { photoFull = true; backdrop++; rich++ } else props++; if (c.optString("anim", "none") != "none" || c.has("kf") || c.optDouble("kbz1", 1.0) != c.optDouble("kbz0", 1.0)) moving++; continue }
                names.add(nm)
                if (c.optString("anim", "none") != "none" || c.has("kf") || c.optDouble("kbz1", 1.0) != c.optDouble("kbz0", 1.0)) moving++
                val isGround = Regex("ground|hill|floor|grass|bench|log|rock|stage|road|desk|table|street|sc_|stump|rug|platform|street|shore|dune").containsMatchIn(nm)
                if (nm == "bg" || nm == "shape") { backdrop++; flat++ }
                else if (nm.startsWith("bg_") || nm.startsWith("sc_") || nm.contains("sky") || (full && !nm.startsWith("ic_"))) { backdrop++; rich++ }
                else if (isGround) { ground++; props++ }
                else if (nm.startsWith("stk_") || nm.contains("newton") || nm.contains("person") || nm.contains("man_") || nm.contains("woman") || nm.startsWith("fg_")) { chars++; props++ }
                else props++
                if (nm.startsWith("sc_")) ground++ } }
        if (backdrop == 0) iss.add("EMPTY BACKGROUND: no backdrop (add a bg-* pattern, a sky, a scenic backdrop sc-* or a real photo as the back layer)")
        if (!photoFull && rich == 0 && flat > 0) iss.add("FLAT BACKGROUND: only a plain colour behind the scene. Use a scenic backdrop sc-* (sc-orchard, sc-room, sc-night-hill, sc-city-night, sc-stage-dark, sc-dark-room ...) or a bg-* pattern or sky, never a flat colour")
        if (!photoFull) {
            if (props < 4) iss.add("SPARSE SCENE: only $props foreground elements, need at least 4 (ground + character or main subject + 2 props or details). A scene with 1-2 floating elements on a flat colour is rejected")
            if (chars > 0 && ground == 0) iss.add("FLOATING CHARACTER: a figure with nothing under it. Add a ground/floor/hill/bench/log/rock element beneath the feet or use a sc-* scenic backdrop")
        }
        if (moving == 0) iss.add("NO MOTION: nothing in the scene animates; give each element an anim (pop, slide, fade, draw) or a ken-burns")
        if (texts == 0) iss.add("NO TEXT: add the headline or caption for this scene")
        return if (iss.isEmpty()) "ok: scene ${"%.1f".format(s0)}-${"%.1f".format(e0)}s passes the strict check ($backdrop backdrop, $props foreground, $moving animated, ${names.size} kit elements)" else "REJECTED scene ${"%.1f".format(s0)}-${"%.1f".format(e0)}s, rebuild it, do not mark it done:\n- " + iss.joinToString("\n- ")
    }

    /** Moves overlapping texts apart (title up, caption down) so lines never collide. Returns how many were moved. */
    fun separateTexts(): Int {
        class T(val c: JSONObject, val s: Double, val e: Double, val y: Double, val h: Double, val x: Double, val w: Double)
        val list = ArrayList<T>(); val a = tracks()
        for (i in 0 until a.length()) { val tr = a.getJSONObject(i); val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (clipKind(tr, c) != "text" || c.optBoolean("hidden", false)) continue
                val size = c.optDouble("size", 64.0); val tw = Math.min(0.94, if (c.has("w")) c.optDouble("w") else c.optString("text").split("\n").maxOf { it.length } * size * 0.55 / width)
                val per = Math.max(1.0, tw * width / (size * 0.55)); var lines = 0.0
                for (l in c.optString("text").split("\n")) lines += Math.max(1.0, Math.ceil(l.length / per))
                val st = c.optDouble("start", 0.0)
                list.add(T(c, st, st + c.optDouble("dur", 1.0), c.optDouble("y", 0.5), Math.min(0.9, lines * size * 1.3 / height), c.optDouble("x", 0.5), tw)) } }
        var moved = 0
        for (i in 0 until list.size) for (j in 0 until list.size) { if (i == j) continue
            val u = list[i]; val l = list[j]
            if (!(u.y < l.y || (u.y == l.y && i < j))) continue
            if (Math.min(u.e, l.e) - Math.max(u.s, l.s) < 0.2) continue
            if (Math.abs(u.x - l.x) > (u.w + l.w) / 2) continue
            val need = (u.h + l.h) / 2 + 0.015
            val gap = l.y - u.y
            if (gap >= need) continue
            val push = need - gap
            val lowRoom = 0.97 - l.h / 2 - l.y
            val dl = Math.min(push, Math.max(0.0, lowRoom)); val du = push - dl
            if (dl > 0) l.c.put("y", l.y + dl)
            if (du > 0) u.c.put("y", Math.max(u.h / 2 + 0.02, u.y - du))
            moved++
        }
        if (moved > 0) save()
        return moved
    }

    /** Check files and ranges. Returns a human/agent readable report. */
    fun check(): String {
        try { separateTexts() } catch (_: Throwable) {}
        val problems = ArrayList<String>()
        val a = tracks()
        var clips = 0
        for (i in 0 until a.length()) {
            val tr = a.getJSONObject(i)
            val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) {
                clips++
                val c = cs.getJSONObject(j)
                val id = c.optString("id")
                val type = clipKind(tr, c)
                if (type != "text") {
                    val src = c.optString("src")
                    val f = project.resolve(src)
                    if (src.isEmpty() || f == null || !f.exists()) problems.add("$id: file missing ($src)")
                } else if (c.optString("text").isEmpty()) problems.add("$id: empty text")
                else if (TextFix.hasArtifact(c.optString("text"))) problems.add("$id: text shows a literal backslash escape (\\n or similar): \"${c.optString("text").take(40).replace("\n", " ")}\". Rewrite it with real line breaks")
                if (c.optDouble("dur", 0.0) < 0.1) problems.add("$id: duration too short")
                if (c.optDouble("start", 0.0) < 0.0) problems.add("$id: negative start")
            }
        }
        val warns = lint()
        val head = "canvas ${width}x$height @${fps}fps, ${"%.1f".format(duration())}s, ${a.length()} tracks, $clips clips"
        val sb = StringBuilder()
        if (problems.isEmpty()) sb.append("ok: $head") else sb.append("BLOCKING problems: $head\n" + problems.joinToString("\n"))
        if (warns.isNotEmpty()) sb.append("\nREVIEW (fix these, then check again):\n- " + warns.take(25).joinToString("\n- "))
        else if (problems.isEmpty()) sb.append("\nREVIEW: no layout, pacing or coverage issues found.")
        return sb.toString()
    }

    /** Design checks the agent can act on: size, overlap, coverage, pacing, sound. */
    /** Whole-video assembly metrics: pacing, transitions, consistency, audio coverage, repeats, hook and ending. Pure data, no model. */
    fun assemblyReport(): String {
        val dur = duration(); val sb = StringBuilder(); val issues = ArrayList<String>()
        class V(val s: Double, val e: Double, val src: String, val trans: String, val anim: String, val layer: Double, val id: String)
        val vis = ArrayList<V>(); val textFonts = HashMap<String, Int>(); val textCols = HashMap<String, Int>(); val anims = HashMap<String, Int>(); val titleY = ArrayList<Double>()
        var audioCover = 0.0; val aSeg = ArrayList<Pair<Double, Double>>(); var musicVol = 0.0; var voice = false; val texts = ArrayList<Triple<Double, String, String>>()
        val a = tracks()
        for (i in 0 until a.length()) { val tr = a.getJSONObject(i); val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(tr, c); val s = c.optDouble("start", 0.0); val d = c.optDouble("dur", 0.0)
                if (k == "image" || k == "video") { if (c.optDouble("layer", 0.0) > -5 || c.optDouble("w", 1.0) >= 0.9) vis.add(V(s, s + d, c.optString("src"), c.optString("trans", "none"), c.optString("anim", "none"), c.optDouble("layer", 0.0), c.optString("id"))) }
                if (k == "text") { val f = c.optString("font").ifEmpty { "default" }; textFonts[f] = (textFonts[f] ?: 0) + 1; val col = c.optString("color").ifEmpty { "#FFFFFF" }.lowercase(); textCols[col] = (textCols[col] ?: 0) + 1
                    val an = c.optString("anim", "none"); anims[an] = (anims[an] ?: 0) + 1; if (c.optDouble("size", 64.0) >= Math.min(width, height) * 0.07) titleY.add(c.optDouble("y", 0.5)); texts.add(Triple(s, c.optString("id"), c.optString("text").take(50).replace("\n", " "))) }
                if (k == "audio") { aSeg.add(s to (s + d)); if (c.optString("role") == "voice") voice = true else musicVol = Math.max(musicVol, c.optDouble("volume", 1.0)) }
            } }
        // pacing: visual starts of the main (non-background) visuals
        val main = vis.filter { it.layer > -5 }.sortedBy { it.s }
        val starts = main.map { it.s }.distinct()
        val gaps = ArrayList<Double>(); for (i in 1 until starts.size) gaps.add(starts[i] - starts[i - 1])
        if (gaps.isNotEmpty()) {
            val avg = gaps.average(); val mn = gaps.min(); val mx = gaps.max(); val sd = Math.sqrt(gaps.map { (it - avg) * (it - avg) }.average())
            sb.append("PACING: ${starts.size} visual cuts, interval avg ${"%.1f".format(avg)}s (min ${"%.1f".format(mn)}, max ${"%.1f".format(mx)}, spread ${"%.1f".format(sd)})\n")
            if (gaps.size >= 6 && sd < avg * 0.12) issues.add("pacing is monotone (every cut about ${"%.1f".format(avg)}s); vary shot lengths (short hits, longer holds on key moments)")
            if (mx > Math.max(7.0, avg * 2.5)) issues.add("one visual lasts ${"%.1f".format(mx)}s while the average is ${"%.1f".format(avg)}s: a dead spot, add a cut, ken-burns or a second visual")
            if (mn < 0.6 && gaps.size > 3) issues.add("a cut lasts only ${"%.1f".format(mn)}s; too fast to read")
        }
        val trs = main.map { it.trans }.filter { it != "none" && it.isNotEmpty() }
        sb.append("TRANSITIONS: ${trs.size} of ${main.size} visuals have one; kinds: ${trs.groupingBy { it }.eachCount().entries.joinToString(", ") { it.key + " x" + it.value }.ifEmpty { "none" }}\n")
        if (main.size > 5 && trs.isEmpty()) issues.add("no transitions at all between ${main.size} visuals: every scene change is a hard cut; add trans (fade, slide, wipe) on scene changes")
        if (trs.size >= 5 && trs.distinct().size > 4) issues.add("${trs.distinct().size} different transition kinds: inconsistent; use one main family plus one accent")
        sb.append("TEXT STYLE: fonts ${textFonts.entries.joinToString(", ") { it.key + " x" + it.value }}; colours ${textCols.size}; entrance animations ${anims.entries.joinToString(", ") { it.key + " x" + it.value }}\n")
        if (textFonts.size > 3) issues.add("${textFonts.size} different fonts in the video; limit to 2 (title + body)")
        if (textCols.size > 5) issues.add("${textCols.size} different text colours; stick to the style bible palette")
        if (titleY.size >= 4) { val ys = titleY.map { Math.round(it * 10).toInt() }.groupingBy { it }.eachCount(); if (ys.size > 3) issues.add("title position jumps around (${ys.size} different heights); keep headlines at one consistent y") }
        // repeats
        val rep = main.groupingBy { it.src }.eachCount().filter { it.value > 2 && it.key.isNotEmpty() }
        if (rep.isNotEmpty()) issues.add("same media used more than twice: " + rep.entries.joinToString(", ") { it.key.substringAfterLast('/') + " x" + it.value })
        for (i in 1 until main.size) if (main[i].src.isNotEmpty() && main[i].src == main[i - 1].src && main[i].s - main[i - 1].e < 0.3) { issues.add("the same media appears twice in a row at ${"%.1f".format(main[i].s)}s; use a different visual"); break }
        // audio
        aSeg.sortBy { it.first }; var cur = 0.0; for ((s, e) in aSeg) { if (e > cur) { audioCover += e - Math.max(s, cur); cur = e } }
        sb.append("AUDIO: ${aSeg.size} clips, covering ${"%.0f".format(if (dur > 0) 100 * audioCover / dur else 0.0)}% of the video; voice ${if (voice) "yes" else "no"}; music volume ${"%.2f".format(musicVol)}\n")
        if (dur > 12 && audioCover < dur * 0.75) issues.add("audio covers only ${"%.0f".format(100 * audioCover / dur)}% of the video; silence in the middle or at the end")
        if (voice && musicVol > 0.5) issues.add("music volume ${"%.2f".format(musicVol)} is too loud under a voice-over; use 0.25-0.4 with duck")
        // hook and ending
        val firstVisible = (main.minOfOrNull { it.s } ?: 99.0); val firstText = texts.minOfOrNull { it.first } ?: 99.0
        if (dur > 15 && Math.min(firstVisible, firstText) > 1.2) issues.add("nothing meaningful on screen in the first 1.2 s; add a hook (bold text or striking visual) at 0 s")
        val lastEnd = main.maxOfOrNull { it.e } ?: 0.0
        if (dur > 15 && lastEnd < dur - 0.5) issues.add("visuals end at ${"%.1f".format(lastEnd)}s but the video lasts ${"%.1f".format(dur)}s (black ending)")
        if (dur > 20 && texts.none { it.first > dur - 6 }) issues.add("no closing text in the last 6 s (takeaway, call to action or credits)")
        sb.append("\nSTORYBOARD (text in time order, for narrative flow):\n")
        for (x in texts.sortedBy { it.first }.take(40)) sb.append("  ${"%.1f".format(x.first)}s ${x.third}\n")
        sb.append("\nASSEMBLY ISSUES (code): " + (if (issues.isEmpty()) "none found\n" else "\n" + issues.joinToString("\n") { "- $it" } + "\n"))
        return sb.toString()
    }

    /** Times for whole-video review: first frame, 3 evenly spaced cut boundaries (before and after), last frame. */
    fun reviewTimes(): List<Double> {
        val d = duration(); if (d <= 0) return listOf(0.0)
        val st = ArrayList<Double>(); val a = tracks()
        for (i in 0 until a.length()) { val tr = a.getJSONObject(i); val cs = tr.getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(tr, c); if ((k == "image" || k == "video") && c.optDouble("layer", 0.0) > -5) st.add(c.optDouble("start", 0.0)) } }
        val u = st.filter { it > 0.5 && it < d - 0.5 }.distinct().sorted()
        val out = ArrayList<Double>(); out.add(Math.min(0.3, d / 2))
        if (u.isNotEmpty()) { val n = Math.min(3, u.size); for (q in 0 until n) { val b = u[((q + 0.5) * u.size / n).toInt().coerceIn(0, u.size - 1)]; out.add(Math.max(0.0, b - 0.3)); out.add(Math.min(d - 0.05, b + 0.3)) } }
        out.add(Math.max(0.0, d - 0.3))
        return out.sorted().distinct()
    }

    /** Programmatic text contrast: composites the image clips behind each text clip into a tiny bitmap and compares the WCAG ratio with the text colour. Video clips are not sampled. */
    private fun contrastLint(w: MutableList<String>) {
        val cw = 96; val chh = Math.max(16, (96.0 * height / width).toInt())
        val cache = HashMap<String, android.graphics.Bitmap?>()
        fun load(src: String): android.graphics.Bitmap? = cache.getOrPut(src) {
            val f = project.resolve(src); if (f == null || !f.exists()) return@getOrPut null
            val op = BitmapFactory.Options(); op.inJustDecodeBounds = true; BitmapFactory.decodeFile(f.absolutePath, op)
            if (op.outWidth <= 0) return@getOrPut null
            val o2 = BitmapFactory.Options(); o2.inSampleSize = Math.max(1, Math.max(op.outWidth, op.outHeight) / 128); BitmapFactory.decodeFile(f.absolutePath, o2)
        }
        class C(val c: JSONObject, val kind: String, val layer: Double, val order: Int)
        val all = ArrayList<C>(); var ord = 0
        val a = tracks()
        for (i in 0 until a.length()) { val tr = a.getJSONObject(i); val cs = tr.getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); all.add(C(c, clipKind(tr, c), c.optDouble("layer", 0.0), ord++)) } }
        var checked = 0; var flagged = 0
        for (t in all) {
            if (t.kind != "text" || checked >= 40 || flagged >= 6) continue
            val c = t.c; if (c.optBoolean("hidden", false)) continue
            if (c.optString("bg").isNotEmpty() && c.optString("bg") != "none") continue
            if (c.optDouble("opacity", 1.0) < 0.3) continue
            val s0 = c.optDouble("start", 0.0); val mid = s0 + c.optDouble("dur", 1.0) / 2
            val tcol = Wiki.parse(c.optString("color").ifEmpty { "#FFFFFF" }) ?: continue
            val x = c.optDouble("x", 0.5); val y = c.optDouble("y", 0.5)
            val size = c.optDouble("size", 64.0)
            val txt = c.optString("text"); val lines = txt.split("\n"); val longest = lines.maxOf { it.length }
            val tw = Math.min(0.94, if (c.has("w")) c.optDouble("w") else longest * size * 0.55 / width)
            val th = Math.min(0.9, lines.size * size * 1.25 / height)
            val bmp = android.graphics.Bitmap.createBitmap(cw, chh, android.graphics.Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(bmp); cv.drawColor(android.graphics.Color.BLACK)
            var covered = false; var videoBehind = false
            val under = all.filter { it.kind == "image" || it.kind == "video" }.filter { u -> val us = u.c.optDouble("start", 0.0); mid >= us && mid <= us + u.c.optDouble("dur", 0.0) && u.layer <= t.layer && !u.c.optBoolean("hidden", false) }.sortedWith(compareBy({ it.layer }, { it.order }))
            val p = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            for (u in under) {
                val uc = u.c; val ux = uc.optDouble("x", 0.5); val uy = uc.optDouble("y", 0.5); val uw = uc.optDouble("w", 1.0); val uh = uc.optDouble("h", 1.0)
                if (u.kind == "video") { if (uw >= 0.8 && uh >= 0.8) videoBehind = true; continue }
                val b = load(uc.optString("src")) ?: continue
                p.alpha = (255 * uc.optDouble("opacity", 1.0).coerceIn(0.0, 1.0)).toInt()
                val r = android.graphics.RectF(((ux - uw / 2) * cw).toFloat(), ((uy - uh / 2) * chh).toFloat(), ((ux + uw / 2) * cw).toFloat(), ((uy + uh / 2) * chh).toFloat())
                cv.drawBitmap(b, null, r, p)
                if (uw >= 0.8 && uh >= 0.8) covered = true
            }
            if (videoBehind || !covered) { bmp.recycle(); continue }
            val x0 = ((x - tw / 2) * cw).toInt().coerceIn(0, cw - 1); val x1 = ((x + tw / 2) * cw).toInt().coerceIn(x0 + 1, cw)
            val y0 = ((y - th / 2) * chh).toInt().coerceIn(0, chh - 1); val y1 = ((y + th / 2) * chh).toInt().coerceIn(y0 + 1, chh)
            var rs = 0.0; var gs = 0.0; var bs = 0.0; var n = 0
            val lums = ArrayList<Double>()
            for (yy in y0 until y1) for (xx in x0 until x1) { val px = bmp.getPixel(xx, yy); rs += (px shr 16) and 255; gs += (px shr 8) and 255; bs += px and 255; n++; lums.add(Wiki.lum(px and 0xFFFFFF)) }
            bmp.recycle(); if (n == 0) continue
            checked++
            val avg = ((rs / n).toInt() shl 16) or ((gs / n).toInt() shl 8) or (bs / n).toInt()
            val tl = Wiki.lum(tcol)
            val ratioMean = Wiki.ratio(tl, Wiki.lum(avg))
            lums.sort(); val worst = Wiki.ratio(tl, lums[(lums.size * if (tl > 0.4) 0.9 else 0.1).toInt().coerceIn(0, lums.size - 1)])
            val ratio = Math.min(ratioMean, worst + 0.5)
            val shadowed = c.optDouble("stroke", 0.0) > 0 || c.optString("bg").isNotEmpty()
            val id = c.optString("id")
            val bgHex = "#%06X".format(avg and 0xFFFFFF)
            val sug = if (Wiki.ratio(Wiki.lum(0xF8FAFC), Wiki.lum(avg)) >= Wiki.ratio(Wiki.lum(0x0F172A), Wiki.lum(avg))) "#F8FAFC" else "#0F172A"
            if (ratio < 2.0 && !shadowed) { w.add("BLOCKING $id: text colour ${c.optString("color").ifEmpty { "#FFFFFF" }} on the background behind it (about $bgHex) has contrast ${"%.1f".format(ratio)}:1, the text is practically invisible at ${"%.1f".format(mid)}s. Fix: update_clip color to $sug, or put a dark overlay shape (opacity 0.45) / a text box (bg) behind it."); flagged++ }
            else if (ratio < 3.0 && !shadowed) { w.add("$id: low contrast ${"%.1f".format(ratio)}:1 against the background (about $bgHex) at ${"%.1f".format(mid)}s; use colour $sug or add an overlay shape behind the text"); flagged++ }
            else if (ratio < 4.5 && size < Math.min(width, height) * 0.07 && !shadowed) { w.add("$id: contrast ${"%.1f".format(ratio)}:1 is under 4.5 for normal-size text; prefer $sug"); flagged++ }
        }
    }

    fun lint(): List<String> {
        val w = ArrayList<String>()
        val short = Math.min(width, height).toDouble()
        val dur = duration()
        class Seg(val s: Double, val e: Double)
        val vis = ArrayList<Seg>()
        var audioClips = 0
        var videoAudio = false
        val a = tracks()
        for (i in 0 until a.length()) {
            val tr = a.getJSONObject(i)
            val cs = tr.getJSONArray("clips")
            val texts = ArrayList<JSONObject>()
            for (j in 0 until cs.length()) for (q in j + 1 until cs.length()) {
                val p1 = cs.getJSONObject(j); val p2 = cs.getJSONObject(q)
                val g = JSONObject(p2.toString()); g.remove("id")
                if (sameClip(p1, g)) w.add("possible accidental duplicate: ${p1.optString("id")} and ${p2.optString("id")} are identical (same content, position, size and time). Delete one unless it is intentional layering")
            }
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                val kind = clipKind(tr, c)
                val s = c.optDouble("start", 0.0); val d = c.optDouble("dur", 0.0)
                val id = c.optString("id")
                if (kind == "image" || kind == "video") vis.add(Seg(s, s + d))
                if (kind == "audio") audioClips++
                if (kind == "video" && c.optBoolean("hasAudio", false) && c.optDouble("volume", 1.0) > 0) videoAudio = true
                if (kind == "text") {
                    texts.add(c)
                    val size = c.optDouble("size", 64.0)
                    val txt = c.optString("text")
                    if (size < short * 0.035) w.add("$id: text size ${size.toInt()}px is too small for a ${short.toInt()}px canvas (use at least ${(short * 0.045).toInt()})")
                    val words = txt.trim().split(Regex("\\s+")).size
                    if (words > 22) w.add("$id: $words words in one text clip is too much for a slide; split it")
                    val x = c.optDouble("x", 0.5); val y = c.optDouble("y", 0.5)
                    if (x < 0.02 || x > 0.98 || y < 0.02 || y > 0.98) w.add("$id: text centre is at the canvas edge (x $x, y $y)")
                    val lines = txt.split("\n").size
                    val est = size * 1.25 * lines
                    if (y * height - est / 2 < 0 || y * height + est / 2 > height) w.add("$id: text block may run outside the canvas vertically")
                    if (c.optString("anim", "none") == "none" && c.optString("trans", "none") == "none" && !c.has("kf") && d > 2.5) w.add("$id: text has no entrance animation (anim or trans)")
                }
                if (kind == "image" && d > 6.0 && !c.has("kf") && c.optString("anim", "none") == "none" && c.optDouble("kbz1", 1.0) == 1.0 && c.optDouble("kbz0", 1.0) == 1.0 && c.optDouble("w", 1.0) >= 0.9 && c.optDouble("h", 1.0) >= 0.9)
                    w.add("$id: full-frame image is static for ${"%.1f".format(d)}s; add ken-burns (kbz1 1.15) or cut shorter")
                if (kind == "image" && c.optDouble("opacity", 1.0) <= 0.02) w.add("$id: opacity is 0, the clip is invisible")
            }
            for (x in 0 until texts.size) for (y in x + 1 until texts.size) {
                val p = texts[x]; val q = texts[y]
                val ps = p.optDouble("start"); val pe = ps + p.optDouble("dur"); val qs = q.optDouble("start"); val qe = qs + q.optDouble("dur")
                if (Math.min(pe, qe) - Math.max(ps, qs) > 0.3 && Math.abs(p.optDouble("y", 0.5) - q.optDouble("y", 0.5)) < 0.06 && Math.abs(p.optDouble("x", 0.5) - q.optDouble("x", 0.5)) < 0.3)
                    w.add("${p.optString("id")} and ${q.optString("id")}: texts overlap in time and position (change y or timing)")
            }
        }
        if (dur > 0 && vis.isNotEmpty()) {
            vis.sortBy { it.s }
            var cur = 0.0
            for (sg in vis) { if (sg.s - cur > 0.4) w.add("no image or video from ${"%.1f".format(cur)}s to ${"%.1f".format(sg.s)}s (black background; add_background or media)"); cur = Math.max(cur, sg.e) }
            if (dur - cur > 0.4) w.add("no image or video from ${"%.1f".format(cur)}s to ${"%.1f".format(dur)}s (black background)")
        } else if (dur > 0 && vis.isEmpty()) w.add("nothing but text on a black background; add backgrounds (add_background) and graphics")
        if (dur > 8 && audioClips == 0 && !videoAudio) w.add("no sound at all; add a music bed (search_media type audio, then add_clip audio with fadeIn, fadeOut, duck)")
        if (dur > 20 && vis.size < dur / 8) w.add("only ${vis.size} visual clips in ${"%.0f".format(dur)}s; change the visual at least every 6 s")
        // ---- sacred text lock, style bible, voice length
        try {
            val base = project.dir.parentFile
            val ut = File(base, "usertext.txt"); val vt = File(base, "verified.txt"); val userRaw = (if (ut.exists()) ut.readText() else "") + "\n" + (if (vt.exists()) vt.readText() else "")
            fun norm(t: String) = t.replace("\u0640", "").replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E]"), "").replace(Regex("\\s+"), " ").trim()
            fun nodia(t: String) = t.replace(Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]"), "")
            val userN = norm(userRaw); val userND = nodia(userN)
            val sty = File(base, "style.json"); val sj = if (sty.exists()) try { JSONObject(sty.readText()) } catch (_: Throwable) { null } else null
            val pal = HashSet<String>(); sj?.optJSONArray("palette")?.let { for (i in 0 until it.length()) pal.add(it.optString(i).trim().lowercase().removePrefix("#").takeLast(6)) }
            val fonts = HashSet<String>(); sj?.let { listOf("titleFont", "bodyFont").forEach { k -> if (it.optString(k).isNotEmpty()) fonts.add(it.optString(k).lowercase()) } }
            val a2 = tracks(); var warnedStyle = 0
            for (i in 0 until a2.length()) { val tr = a2.getJSONObject(i); val cs = tr.getJSONArray("clips")
                for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (clipKind(tr, c) != "text") continue
                    val txt = c.optString("text"); val id = c.optString("id"); val tn = norm(txt)
                    if (c.optBoolean("verbatim", false)) {
                        if (tn.isNotEmpty() && !userN.contains(tn)) {
                            if (userND.contains(nodia(tn))) w.add("BLOCKING $id: verbatim text differs from the user's text only in diacritics (tashkeel). Use the user's exact characters.")
                            else w.add("BLOCKING $id: verbatim text is not found in anything the user typed or attached. Remove it or ask the user for the exact text; never write sacred text from memory.")
                        }
                    } else if (Regex("[\\uFD3E\\uFD3F]|قال (?:الله )?تعالى|قال رسول الله|صلى الله عليه وسلم|\\u06DD").containsMatchIn(txt) && !userN.contains(tn)) {
                        w.add("$id: looks like a verse, hadith or quotation that the user did not provide. Ask for the exact text and set verbatim true, or remove it.")
                    }
                    if (sj != null && warnedStyle < 4) {
                        val col = c.optString("color").lowercase().removePrefix("#").takeLast(6)
                        if (pal.isNotEmpty() && col.length == 6 && col !in pal && col !in setOf("ffffff", "000000", "111111")) { w.add("$id: text colour #$col is outside the style bible palette"); warnedStyle++ }
                        val fnt = c.optString("font").lowercase()
                        if (fonts.isNotEmpty() && fnt.isNotEmpty() && fnt !in fonts) { w.add("$id: font '${c.optString("font")}' is outside the style bible fonts"); warnedStyle++ }
                    }
                } }
            // real-media requirement
            if (File(base, "needsreal.txt").exists() && dur > 8) {
                val cf = File(project.dir, "assets/credits.txt"); val credited = HashSet<String>()
                if (cf.exists()) cf.readLines().forEach { l -> credited.add(l.substringBefore(" | ").trim()) }
                var real = 0
                for (i in 0 until a2.length()) { val tr = a2.getJSONObject(i); val cs = tr.getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (clipKind(tr, c) in setOf("image", "video") && c.optString("src") in credited) real++ } }
                if (real == 0) w.add("BLOCKING real media: the user asked for real photos/footage but no fetched real media is used in the timeline. Call use_skill documentary, then wiki_search, wiki_images and search_media (source wikimedia), and use the saved files. If nothing can be found, tell the user and ask before continuing; never substitute drawn images.")
                else if (dur > 30 && real < dur / 12) w.add("only $real real photo/video clips in ${"%.0f".format(dur)}s; the user asked for real media, add more with wiki_images / search_media")
            }
            try { contrastLint(w) } catch (_: Throwable) {}
            val tf = File(base, "transcript.json")
            if (tf.exists()) { val ja = JSONArray(tf.readText()); if (ja.length() > 0) { val last = ja.getJSONObject(ja.length() - 1); val end = last.optDouble("start") + last.optDouble("dur")
                if (dur > 0 && Math.abs(dur - end) > 1.5) w.add("video is ${"%.1f".format(dur)}s but the transcript/voice ends at ${"%.1f".format(end)}s; the length should follow the voice") } }
        } catch (_: Throwable) {}
        return w
    }
}

object Media {
    /** null = the image can be decoded; otherwise a short reason. Tries BitmapFactory, then ImageDecoder (API 28+). */
    fun imageProblem(f: File): String? {
        try {
            val op = BitmapFactory.Options(); op.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, op)
            if (op.outWidth > 0 && op.outHeight > 0) {
                // a truncated JPEG still reports its size: try a tiny real decode
                val o2 = BitmapFactory.Options(); o2.inSampleSize = Math.max(1, Math.max(op.outWidth, op.outHeight) / 64)
                if (BitmapFactory.decodeFile(f.absolutePath, o2) != null) return null
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                try { val bm = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(f)) { d, _, _ -> d.setTargetSampleSize(8) }; if (bm != null) return null } catch (_: Throwable) {}
            }
            val b = ByteArray(16); val n = f.inputStream().use { it.read(b) }
            val h = String(b, 0, Math.max(0, n), Charsets.ISO_8859_1)
            return if (h.contains("ftyp")) "HEIC/AVIF format this phone cannot decode" else if (h.startsWith("<")) "web page, not an image" else "corrupt, truncated or unsupported format"
        } catch (e: Throwable) { return "${e.javaClass.simpleName}" }
    }

    /** width/height already corrected for rotation. */
    fun info(f: File): JSONObject {
        val o = JSONObject()
        val name = f.name.lowercase()
        val sk = sniffKind(f, f.name)
        val isImg = sk == "image" || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".bmp") || name.endsWith(".gif")
        if (isImg) {
            val op = BitmapFactory.Options()
            op.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, op)
            return o.put("kind", "image").put("width", op.outWidth).put("height", op.outHeight)
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            val dur = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val hasVideo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            o.put("kind", if (hasVideo) "video" else if (hasAudio) "audio" else "unknown")
            o.put("duration", dur).put("width", w).put("height", h).put("hasAudio", hasAudio)
        } catch (e: Throwable) {
            o.put("kind", "unknown").put("error", e.message ?: "unreadable")
        } finally {
            try { r.release() } catch (_: Throwable) {}
        }
        return o
    }
}

private val CLIP_KEYS = listOf("src", "text", "start", "dur", "in", "srcDur", "hasAudio", "srcW", "srcH", "x", "y", "w", "h", "scale",
    "fit", "anim", "color", "bg", "size", "weight", "volume", "kind", "speed", "rot", "opacity",
    "bpm", "tin", "tout", "kb", "kbe", "transEase", "transOut", "transOutDur", "kbz0", "kbz1", "kbx0", "kbx1", "kby0", "kby1", "trans", "transDur", "bright", "contrast", "sat",
    "align", "stroke", "strokeColor", "kf", "filter", "role", "fadeIn", "fadeOut", "duck", "layer", "shape", "radius", "color2", "angle", "typing", "wordAnim", "font", "name", "hidden", "locked", "blend", "keyColor", "keySim", "mask", "maskSoft", "maskR", "maskInv", "cropL", "cropT", "cropR", "cropB", "blur", "counter", "hl", "hlColor", "emphColor", "glow", "upper", "noShadow", "frames", "fps", "pattern", "loop", "reverse", "cap", "capSet", "keyColor")

/** Pure size math: aspect "W:H" (or explicit width/height) + resolution = short side. Multiples of 16, short side 240..1080. */
fun canvasSize(aspect: String, w: Int, h: Int, res: Int, cur: Int): Pair<Int, Int>? {
    fun r16(x: Double) = (Math.round(x / 16.0) * 16).toInt().coerceAtLeast(16)
    if (aspect.isBlank() && w > 0 && h > 0) {
        val a = w.toDouble() / h
        if (a > 6 || a < 1.0 / 6) return null
        val ww = w.coerceIn(160, 1920); val hh = h.coerceIn(160, 1920)
        return r16(ww.toDouble()) to r16(hh.toDouble())
    }
    val m = Regex("""^\s*(\d+(?:\.\d+)?)\s*[:/xX]\s*(\d+(?:\.\d+)?)\s*$""").find(aspect) ?: return null
    val aw = m.groupValues[1].toDouble(); val ah = m.groupValues[2].toDouble()
    if (aw <= 0 || ah <= 0) return null
    val ratio = aw / ah
    if (ratio > 6 || ratio < 1.0 / 6) return null
    val short = (if (res > 0) res else if (cur in 240..1080) cur else 720).coerceIn(240, 1080)
    return if (ratio >= 1) r16(short * ratio) to r16(short.toDouble()) else r16(short.toDouble()) to r16(short / ratio)
}

/** A track is off (not drawn, not heard) when hidden, or when some other track is soloed. */
fun trackOff(root: JSONObject, tr: JSONObject): Boolean {
    if (tr.optBoolean("hidden", false)) return true
    val a = root.optJSONArray("tracks") ?: return false
    var any = false
    for (i in 0 until a.length()) if (a.getJSONObject(i).optBoolean("solo", false)) any = true
    return any && !tr.optBoolean("solo", false)
}

/** True when every property given for the new clip equals the existing clip's (numbers within 0.02), so adding it would stack an identical copy. */
fun sameClip(o: JSONObject, f: JSONObject): Boolean {
    val keys = ArrayList<String>(); val it = f.keys(); while (it.hasNext()) keys.add(it.next())
    for (k in keys) {
        if (k == "id") continue
        val a = f.opt(k); val b = o.opt(k)
        if (a is Number && b is Number) { if (Math.abs(a.toDouble() - b.toDouble()) > 0.02) return false }
        else if (a.toString() != (b?.toString() ?: "")) return false
    }
    // defaults the new clip leaves out must also match the existing clip's defaults for it to be the same
    return true
}

private val MUTATING = listOf("replace_clip", "delete_by_cap", "copy_keyframes", "freeze_frame", "plan_scenes", "set_scene", "merge_scenes", "ripple_delete", "set_font", "add_track", "set_canvas", "add_clip", "update_clip", "delete_clip", "set_keyframes", "split_clip", "duplicate_clip")

fun Timeline.tool(name: String, a: JSONObject): String {
    if (name in MUTATING) snapshot()
    return when (name) {
        "get_timeline" -> root.toString()
        "check_timeline" -> check()
        "scene_check" -> sceneCheck(a.optDouble("start", 0.0), a.optDouble("end", duration()))
        "add_track" -> {
            val type = a.optString("type")
            if (type !in listOf("video", "image", "text", "audio")) "error: type must be video, image, text or audio"
            else "ok: track " + addTrack(type, a.optString("name").ifBlank { null }).optString("id")
        }
        "set_canvas" -> {
            val old = Math.min(width, height)
            val sz = canvasSize(a.optString("aspect"), a.optInt("width", 0), a.optInt("height", 0), a.optInt("resolution", 0), old)
                ?: return "error: aspect must look like W:H (9:16, 16:9, 1:1, 4:5, 4:3, 21:9 ...) or give width and height. resolution = short side in px (240-1080, default 720)"
            relayoutForCanvas(width, height, sz.first, sz.second)
            setCanvas(sz.first, sz.second, if (a.has("fps")) a.optInt("fps", 30) else null)
            "ok: canvas ${sz.first}x${sz.second} @${fps}fps (preview and export use exactly this size). Text sizes and contained graphics were rescaled to fit; check_timeline and look again."
        }
        "add_clip" -> {
            val key = a.optString("track")
            val src = a.optString("src")
            val kind = if (src.isNotEmpty()) (a.optString("kind").takeIf { it in listOf("image", "video", "audio", "seq") } ?: sniffKind(project.resolve(src), src))
                else if (a.optString("text").isNotEmpty()) "text" else (track(key)?.optString("type") ?: key)
            if (kind == "svg") return "error: $src is an SVG text file, not media. Use add_svg to place a graphic."
            val trKind = if (kind == "seq") "image" else kind
            var tr = track(key)
            if (tr == null || tr.optString("type") != trKind) tr = firstTrackOfType(trKind) ?: (if (trKind in listOf("video", "image", "text", "audio")) addTrack(trKind) else null)
            if (tr == null) return "error: unknown track '$key'"
            val f = JSONObject()
            for (k in CLIP_KEYS) if (a.has(k) && !a.isNull(k)) f.put(k, a.get(k))
            f.put("kind", kind)
            if (kind == "text" && f.optString("text").isEmpty()) return "error: text clip needs text"
            if (kind == "text" && !f.has("font") && root.optString("font").isNotEmpty()) f.put("font", root.optString("font"))
            if (kind != "text" && f.optString("src").isEmpty()) return "error: $kind clip needs src"
            if (kind == "image") { val ff = project.resolve(f.optString("src")); if (ff == null || !ff.exists()) return "error: image file not found: ${f.optString("src")}"; Media.imageProblem(ff)?.let { return "error: image ${f.optString("src")} is invalid ($it). Not added. Choose another image (search_media again or a different URL)." } }
            if (f.has("start")) {
                // accidental duplicate = same track, same media/text AND same position, size, start and length. Intentional layering passes (different position/size/effect, or dup_ok=true).
                if (!a.optBoolean("dup_ok", false)) for (j in 0 until tr.getJSONArray("clips").length()) {
                    val o = tr.getJSONArray("clips").getJSONObject(j)
                    if (sameClip(o, f))
                        return "ok: NOT added. Clip ${o.optString("id")} on this track already has identical content, position, size and timing (looks like an accidental duplicate). To change it use update_clip. If you really want a second identical layer (glow, shadow, echo, loop), call add_clip again with dup_ok=true or change its position, size, opacity or timing."
                }
            } else {
                var end = 0.0
                val cs = tr.getJSONArray("clips")
                for (i in 0 until cs.length()) end = Math.max(end, cs.getJSONObject(i).optDouble("start") + cs.getJSONObject(i).optDouble("dur"))
                f.put("start", end)
            }
            if (kind == "video" || kind == "audio") clampMediaDur(f)
            val c = addClip(tr.optString("id"), f) ?: return "error: add failed"
            "ok: clip ${c.optString("id")} (${kind}) on ${tr.optString("name")} start ${c.optDouble("start")} dur ${c.optDouble("dur")}"
        }
        "update_clip" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            if (p.second.optBoolean("locked", false) || p.first.optBoolean("locked", false)) return "error: clip ${a.optString("id")} is locked by the user. Do not change it; tell the user or work around it."
            val fields = a.optJSONObject("fields") ?: return "error: fields missing"
            for (k in CLIP_KEYS) if (fields.has(k) && !fields.isNull(k) && k != "kind") p.second.put(k, fields.get(k))
            // the agent set a size itself: it becomes the new base for canvas changes
            if (fields.has("size")) { p.second.remove("sz0") }
            if (fields.has("w") || fields.has("h")) { p.second.remove("w0") }
            val kd = clipKind(p.first, p.second)
            if (kd == "video" || kd == "audio") clampMediaDur(p.second)
            if (p.second.optDouble("dur", 1.0) < 0.1) p.second.put("dur", 0.1)
            save()
            "ok: updated ${a.optString("id")}"
        }
        "set_keyframes" -> {
            val p = findClip(a.optString("clip")) ?: return "error: clip not found"
            val prop = a.optString("prop")
            if (prop !in listOf("x", "y", "scale", "rot", "opacity", "volume", "blur", "bright", "contrast", "sat", "cropL", "cropR", "cropT", "cropB", "speed")) return "error: prop must be x, y, scale, rot, opacity, volume, blur, bright, contrast, sat, cropL, cropR, cropT, cropB or speed"
            val keys = a.optJSONArray("keys") ?: return "error: keys missing"
            val list = ArrayList<JSONObject>()
            for (i in 0 until keys.length()) {
                val k = keys.optJSONObject(i) ?: continue
                if (!k.has("t") || !k.has("v")) continue
                list.add(JSONObject().put("t", k.optDouble("t")).put("v", k.optDouble("v")).put("e", k.optString("e", k.optString("ease", "inout"))))
            }
            list.sortBy { it.optDouble("t") }
            val kf = p.second.optJSONObject("kf") ?: JSONObject()
            if (list.isEmpty()) kf.remove(prop) else kf.put(prop, JSONArray(list))
            p.second.put("kf", kf)
            save()
            "ok: ${list.size} keyframes on $prop of ${a.optString("clip")} (t = seconds from the clip start)"
        }
        "delete_by_cap" -> {
            var n = 0; val ts = tracks()
            for (i in 0 until ts.length()) { val cs = ts.getJSONObject(i).getJSONArray("clips"); val keep = JSONArray()
                for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (c.optString("cap") == a.optString("cap") && !c.optBoolean("locked", false)) n++ else keep.put(c) }
                ts.getJSONObject(i).put("clips", keep) }
            save(); "ok: removed $n caption clips"
        }
        "copy_keyframes" -> {
            val from = findClip(a.optString("from")) ?: return "error: source clip not found"
            val to = findClip(a.optString("to")) ?: return "error: target clip not found"
            val skf = from.second.optJSONObject("kf") ?: return "error: source clip has no keyframes"
            val props = a.optJSONArray("props")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: skf.keys().asSequence().toList()
            val off = a.optDouble("offset", 0.0)
            val tkf = to.second.optJSONObject("kf") ?: JSONObject()
            var n = 0
            for (pr in props) { val arr = skf.optJSONArray(pr) ?: continue
                val out = JSONArray(); for (i in 0 until arr.length()) { val k = JSONObject(arr.getJSONObject(i).toString()); k.put("t", Math.max(0.0, k.optDouble("t") + off)); out.put(k) }
                tkf.put(pr, out); n++ }
            to.second.put("kf", tkf); save()
            "ok: copied keyframes for $n properties"
        }
        "clip_info" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            JSONObject(p.second.toString()).put("trackType", p.first.optString("type")).toString()
        }
        "freeze_frame" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            val c = p.second
            if (clipKind(p.first, c) != "video") return "error: freeze_frame needs a video clip"
            val at = if (a.has("at")) a.optDouble("at") else c.optDouble("start", 0.0)
            val dur = Math.max(0.3, a.optDouble("dur", 2.0))
            val rel = (at - c.optDouble("start", 0.0)).coerceIn(0.0, Math.max(0.0, c.optDouble("dur", 1.0) - 0.04))
            val srcT = c.optDouble("in", 0.0) + rel * c.optDouble("speed", 1.0)
            val f = project.resolve(c.optString("src")) ?: return "error: bad src"
            val r = android.media.MediaMetadataRetriever()
            val bmp = try { r.setDataSource(f.absolutePath); r.getFrameAtTime((srcT * 1_000_000).toLong(), android.media.MediaMetadataRetriever.OPTION_CLOSEST) } finally { try { r.release() } catch (_: Throwable) {} }
                ?: return "error: could not read that frame"
            val rel2 = "assets/freeze_${(System.currentTimeMillis() % 1000000)}.jpg"
            val out = project.resolve(rel2) ?: return "error: bad path"
            out.parentFile?.mkdirs(); out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
            val nf = JSONObject().put("src", rel2).put("kind", "image").put("start", at).put("dur", dur).put("fit", c.optString("fit", "cover"))
            for (k in listOf("x", "y", "w", "h", "scale", "rot", "filter", "bright", "contrast", "sat")) if (c.has(k)) nf.put(k, c.get(k))
            nf.put("srcW", bmp.width).put("srcH", bmp.height)
            val imgTrack = firstTrackOfType("image") ?: addTrack("image")
            val nc = addClip(imgTrack.optString("id"), nf) ?: return "error: add failed"
            // push the rest of the video later so the freeze holds, when asked (default true)
            if (a.optBoolean("ripple", true)) {
                val sp = split(c.optString("id"), at)
                val cs = p.first.getJSONArray("clips")
                for (j in 0 until cs.length()) { val o = cs.getJSONObject(j); if (o.optString("id") != c.optString("id") && o.optDouble("start", 0.0) >= at - 0.001 && (sp == null || true)) o.put("start", o.optDouble("start", 0.0) + dur) }
            }
            save()
            "ok: frozen frame ${nc.optString("id")} at ${"%.2f".format(at)}s for ${"%.1f".format(dur)}s" + (if (a.optBoolean("ripple", true)) "; the rest of the video moved ${"%.1f".format(dur)}s later" else "")
        }
        "split_clip" -> {
            val id = split(a.optString("id"), a.optDouble("at", -1.0)) ?: return "error: cannot split there (at must be inside the clip, absolute timeline seconds)"
            "ok: new clip $id"
        }
        "replace_clip" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            val c = p.second
            if (c.optBoolean("locked", false) || p.first.optBoolean("locked", false)) return "error: clip is locked by the user"
            val src = a.optString("src"); val f = project.resolve(src)
            if (src.isEmpty() || f == null || !f.exists()) return "error: src must be an existing project file (assets/...)"
            val old = clipKind(p.first, c); val nk = sniffKind(f, src)
            if (old == "text" || old == "shape") return "error: text and shape clips have no media to replace"
            if (nk != old && !(old == "image" && nk == "seq")) return "error: type mismatch: the clip is $old but the new file is $nk. Replace only with the same type."
            c.put("src", src)
            if (nk == "video" || nk == "audio") { val mi = Media.info(f); val d = mi.optDouble("duration", 0.0); if (d > 0) { c.put("srcDur", d); if (c.optDouble("dur", 0.0) > d / Math.max(0.25, c.optDouble("speed", 1.0)) + 0.01 && !c.optBoolean("loop", false)) c.put("dur", d / Math.max(0.25, c.optDouble("speed", 1.0))) }; if (mi.optBoolean("hasAudio", false)) c.put("hasAudio", true) }
            c.remove("srcIn"); save()
            "ok: clip ${c.optString("id")} now uses $src (position, size, timing and effects kept)"
        }
        "duplicate_clip" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            val n = JSONObject(p.second.toString())
            n.put("id", nextId("c"))
            n.put("start", if (a.has("start")) a.optDouble("start") else p.second.optDouble("start") + p.second.optDouble("dur"))
            p.first.getJSONArray("clips").put(n); save()
            "ok: clip ${n.optString("id")}"
        }
        "plan_scenes" -> {
            val sc = a.optJSONArray("scenes") ?: return "error: scenes array required"
            val out = JSONArray(); var t0 = 0.0
            for (i in 0 until sc.length()) { val s = sc.getJSONObject(i); val d = Math.max(0.5, s.optDouble("dur", 4.0))
                out.put(JSONObject().put("id", "s${i + 1}").put("name", s.optString("name", "scene ${i + 1}")).put("goal", s.optString("goal")).put("start", t0).put("dur", d).put("status", "planned")); t0 += d }
            root.put("scenes", out); save()
            "ok: ${out.length()} scenes planned, total ${"%.1f".format(t0)}s: " + (0 until out.length()).joinToString("; ") { val s = out.getJSONObject(it); "${s.getString("id")} '${s.getString("name")}' start ${"%.1f".format(s.getDouble("start"))} dur ${"%.1f".format(s.getDouble("dur"))}" } + ". Build s1 only, verify it, then continue."
        }
        "set_scene" -> {
            val sc = root.optJSONArray("scenes") ?: return "error: no scene plan, call plan_scenes first"
            val st = a.optString("status")
            if (st !in listOf("building", "built", "verified")) return "error: status must be building, built or verified"
            for (i in 0 until sc.length()) { val s = sc.getJSONObject(i); if (s.optString("id") == a.optString("id")) {
                if (st == "verified" && s.optString("status") == "planned") return "error: scene ${s.optString("id")} was never built; build it first"
                s.put("status", st); if (a.has("note")) s.put("note", a.optString("note")); save()
                val left = (0 until sc.length()).map { sc.getJSONObject(it) }.filter { it.optString("status") != "verified" && it.optString("status") != "merged" }
                return "ok: ${s.optString("id")} is $st. " + (if (left.isEmpty()) "All scenes verified: call merge_scenes." else "Next: ${left.first().optString("id")} (${left.first().optString("name")}) starts at ${"%.1f".format(left.first().optDouble("start"))}s.")
            } }
            "error: unknown scene id"
        }
        "merge_scenes" -> {
            val sc = root.optJSONArray("scenes") ?: return "error: no scene plan"
            val bad = (0 until sc.length()).map { sc.getJSONObject(it) }.filter { it.optString("status") != "verified" && it.optString("status") != "merged" }
            if (bad.isNotEmpty()) return "error: not verified yet: " + bad.joinToString(", ") { it.optString("id") + "(" + it.optString("status") + ")" }
            var end = 0.0; for (i in 0 until sc.length()) { val s = sc.getJSONObject(i); s.put("status", "merged"); end = Math.max(end, s.optDouble("start") + s.optDouble("dur")) }
            save()
            "ok: ${sc.length()} scenes merged. planned end ${"%.1f".format(end)}s, timeline ${"%.1f".format(duration())}s" + (if (Math.abs(end - duration()) > 1.0) " (MISMATCH over 1s: check for gaps or overruns)" else "") + "\n" + check()
        }
        "set_font" -> {
            val nm = a.optString("name")
            val fnt = Fonts.find(nm) ?: return "error: unknown font '$nm'. Available: " + Fonts.names().joinToString(", ")
            root.put("font", fnt.name)
            var n = 0
            if (a.optBoolean("apply_existing", true)) {
                val ts = tracks()
                for (i in 0 until ts.length()) { val cs = ts.getJSONObject(i).getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (clipKind(ts.getJSONObject(i), c) == "text" && !c.optBoolean("locked", false)) { c.put("font", fnt.name); n++ } } }
            }
            save(); "ok: project font ${fnt.name}, applied to $n existing texts; new texts use it automatically"
        }
        "ripple_delete" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            if (p.second.optBoolean("locked", false) || p.first.optBoolean("locked", false)) return "error: clip is locked"
            val s = p.second.optDouble("start", 0.0); val d = p.second.optDouble("dur", 0.0)
            deleteClip(a.optString("id"))
            val cs = p.first.getJSONArray("clips"); var moved = 0
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (c.optDouble("start", 0.0) >= s + d - 0.001) { c.put("start", Math.max(0.0, c.optDouble("start", 0.0) - d)); moved++ } }
            save(); "ok: deleted and closed the gap, $moved later clips on this track moved left by ${"%.2f".format(d)}s"
        }
        "delete_clip" -> if (findClip(a.optString("id"))?.let { it.second.optBoolean("locked", false) || it.first.optBoolean("locked", false) } == true) "error: clip is locked by the user, do not delete it" else if (deleteClip(a.optString("id"))) "ok: deleted" else "error: clip not found"
        else -> "error: unknown tool $name"
    }
}
