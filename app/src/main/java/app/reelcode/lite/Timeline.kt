package app.reelcode.lite

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Source of truth for the edit: canvas + tracks + clips. Mutated on the UI thread only. */
class Timeline(private val project: Project) {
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
    fun snapshot() { undoStack.add(root.toString()); if (undoStack.size > 40) undoStack.removeAt(0) }
    fun canUndo() = undoStack.isNotEmpty()
    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        root = JSONObject(undoStack.removeAt(undoStack.size - 1)); save(); return true
    }
    fun reset() { snapshot(); root = fresh(); save() }
    fun save() { try { file.writeText(root.toString()) } catch (_: Throwable) {} }

    val width: Int get() = root.optInt("width", 720)
    val height: Int get() = root.optInt("height", 1280)
    val fps: Int get() = root.optInt("fps", 30).coerceIn(5, 30)
    fun tracks(): JSONArray = root.getJSONArray("tracks")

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
            n.put("in", c.optDouble("in", 0.0) + (t - s))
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
                val type = tr.optString("type")
                if (type != "text") {
                    val src = c.optString("src")
                    val f = project.resolve(src)
                    if (src.isEmpty() || f == null || !f.exists()) problems.add("$id: file missing ($src)")
                } else if (c.optString("text").isEmpty()) problems.add("$id: empty text")
                if (c.optDouble("dur", 0.0) < 0.1) problems.add("$id: duration too short")
                if (c.optDouble("start", 0.0) < 0.0) problems.add("$id: negative start")
            }
        }
        val head = "canvas ${width}x$height @${fps}fps, ${"%.1f".format(duration())}s, ${a.length()} tracks, $clips clips"
        return if (problems.isEmpty()) "ok: $head" else "problems: $head\n" + problems.joinToString("\n")
    }
}

object Media {
    /** width/height already corrected for rotation. */
    fun info(f: File): JSONObject {
        val o = JSONObject()
        val name = f.name.lowercase()
        val isImg = name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".bmp") || name.endsWith(".gif")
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
    "fit", "anim", "color", "bg", "size", "weight", "volume")

fun Timeline.tool(name: String, a: JSONObject): String {
    if (name in listOf("add_track", "set_canvas", "add_clip", "update_clip", "delete_clip")) snapshot()
    return when (name) {
        "get_timeline" -> root.toString()
        "check_timeline" -> check()
        "add_track" -> {
            val type = a.optString("type")
            if (type !in listOf("video", "image", "text", "audio")) "error: type must be video, image, text or audio"
            else "ok: track " + addTrack(type, a.optString("name").ifBlank { null }).optString("id")
        }
        "set_canvas" -> {
            val (w, h) = when (a.optString("aspect")) {
                "16:9" -> 1280 to 720; "1:1" -> 720 to 720; "4:5" -> 720 to 900; "9:16" -> 720 to 1280
                else -> return "error: aspect must be 9:16, 16:9, 1:1 or 4:5"
            }
            setCanvas(w, h, if (a.has("fps")) a.optInt("fps", 30) else null)
            "ok: canvas ${w}x$h @${fps}fps"
        }
        "add_clip" -> {
            val key = a.optString("track")
            val tr = track(key) ?: firstTrackOfType(key) ?: (if (key in listOf("video", "image", "text", "audio")) addTrack(key) else null)
                ?: return "error: unknown track '$key'"
            val type = tr.optString("type")
            val f = JSONObject()
            for (k in CLIP_KEYS) if (a.has(k) && !a.isNull(k)) f.put(k, a.get(k))
            if (type == "text" && f.optString("text").isEmpty()) return "error: text clip needs text"
            if (type != "text" && f.optString("src").isEmpty()) return "error: $type clip needs src"
            if (!f.has("start")) {
                var end = 0.0
                val cs = tr.getJSONArray("clips")
                for (i in 0 until cs.length()) end = Math.max(end, cs.getJSONObject(i).optDouble("start") + cs.getJSONObject(i).optDouble("dur"))
                f.put("start", end)
            }
            val c = addClip(tr.optString("id"), f) ?: return "error: add failed"
            "ok: clip ${c.optString("id")} on ${tr.optString("name")} start ${c.optDouble("start")} dur ${c.optDouble("dur")}"
        }
        "update_clip" -> {
            val p = findClip(a.optString("id")) ?: return "error: clip not found"
            val fields = a.optJSONObject("fields") ?: return "error: fields missing"
            for (k in CLIP_KEYS) if (fields.has(k) && !fields.isNull(k)) p.second.put(k, fields.get(k))
            save()
            "ok: updated ${a.optString("id")}"
        }
        "delete_clip" -> if (deleteClip(a.optString("id"))) "ok: deleted" else "error: clip not found"
        else -> "error: unknown tool $name"
    }
}
