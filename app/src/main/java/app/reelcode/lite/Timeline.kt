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

    /** Check files and ranges. Returns a human/agent readable report. */
    fun check(): String {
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
                if (c.optDouble("dur", 0.0) < 0.1) problems.add("$id: duration too short")
                if (c.optDouble("start", 0.0) < 0.0) problems.add("$id: negative start")
            }
        }
        val warns = lint()
        val head = "canvas ${width}x$height @${fps}fps, ${"%.1f".format(duration())}s, ${a.length()} tracks, $clips clips"
        val sb = StringBuilder()
        if (problems.isEmpty()) sb.append("ok: $head") else sb.append("problems: $head\n" + problems.joinToString("\n"))
        if (warns.isNotEmpty()) sb.append("\nREVIEW (fix these, then check again):\n- " + warns.take(25).joinToString("\n- "))
        else if (problems.isEmpty()) sb.append("\nREVIEW: no layout, pacing or coverage issues found.")
        return sb.toString()
    }

    /** Design checks the agent can act on: size, overlap, coverage, pacing, sound. */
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
        return w
    }
}

object Media {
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
    "kbz0", "kbz1", "kbx0", "kbx1", "kby0", "kby1", "trans", "transDur", "bright", "contrast", "sat",
    "align", "stroke", "strokeColor", "kf", "filter", "role", "fadeIn", "fadeOut", "duck", "layer", "shape", "radius", "color2", "angle", "typing", "wordAnim", "font", "name", "hidden", "locked")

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

private val MUTATING = listOf("ripple_delete", "set_font", "add_track", "set_canvas", "add_clip", "update_clip", "delete_clip", "set_keyframes", "split_clip", "duplicate_clip")

fun Timeline.tool(name: String, a: JSONObject): String {
    if (name in MUTATING) snapshot()
    return when (name) {
        "get_timeline" -> root.toString()
        "check_timeline" -> check()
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
            val kind = if (src.isNotEmpty()) (a.optString("kind").takeIf { it in listOf("image", "video", "audio") } ?: sniffKind(project.resolve(src), src))
                else if (a.optString("text").isNotEmpty()) "text" else (track(key)?.optString("type") ?: key)
            if (kind == "svg") return "error: $src is an SVG text file, not media. Use add_svg to place a graphic."
            var tr = track(key)
            if (tr == null || tr.optString("type") != kind) tr = firstTrackOfType(kind) ?: (if (kind in listOf("video", "image", "text", "audio")) addTrack(kind) else null)
            if (tr == null) return "error: unknown track '$key'"
            val f = JSONObject()
            for (k in CLIP_KEYS) if (a.has(k) && !a.isNull(k)) f.put(k, a.get(k))
            f.put("kind", kind)
            if (kind == "text" && f.optString("text").isEmpty()) return "error: text clip needs text"
            if (kind == "text" && !f.has("font") && root.optString("font").isNotEmpty()) f.put("font", root.optString("font"))
            if (kind != "text" && f.optString("src").isEmpty()) return "error: $kind clip needs src"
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
            if (prop !in listOf("x", "y", "scale", "rot", "opacity")) return "error: prop must be x, y, scale, rot or opacity"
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
        "split_clip" -> {
            val id = split(a.optString("id"), a.optDouble("at", -1.0)) ?: return "error: cannot split there (at must be inside the clip, absolute timeline seconds)"
            "ok: new clip $id"
        }
        "duplicate_clip" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            val n = JSONObject(p.second.toString())
            n.put("id", nextId("c"))
            n.put("start", if (a.has("start")) a.optDouble("start") else p.second.optDouble("start") + p.second.optDouble("dur"))
            p.first.getJSONArray("clips").put(n); save()
            "ok: clip ${n.optString("id")}"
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
