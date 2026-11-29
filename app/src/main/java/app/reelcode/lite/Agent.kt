package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

interface Host {
    /** Runs a timeline/preview/render tool on the UI thread and returns its text result. */
    fun exec(name: String, args: JSONObject): String
    fun say(text: String)
    fun progress(text: String)
}

class HttpStatusException(val code: Int, val retryAfter: Double?, val body: String) : java.io.IOException("HTTP $code: $body")

object Http {
    fun request(url: String, key: String, body: String?, readMs: Int = 120000): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = readMs
        if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Accept", "application/json")
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        c.disconnect()
        return Pair(code, text)
    }

    /** Streaming chat completion (SSE). Falls back to plain JSON if the server ignores stream. Returns the assembled message. */
    fun streamChat(url: String, key: String, body: String, progress: (String) -> Unit): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 120000
        if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Accept", "text/event-stream")
        c.setRequestProperty("Content-Type", "application/json")
        c.requestMethod = "POST"
        c.doOutput = true
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        if (code !in 200..299) {
            val t = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            c.disconnect()
            throw HttpStatusException(code, c.getHeaderField("Retry-After")?.trim()?.toDoubleOrNull(), t.take(400))
        }
        val content = StringBuilder()
        val calls = java.util.TreeMap<Int, JSONObject>()
        var plain: JSONObject? = null
        val sb = StringBuilder()
        var n = 0
        c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                if (line.startsWith("data:")) {
                    val d = line.substring(5).trim()
                    if (d == "[DONE]") break
                    if (d.isEmpty()) continue
                    val ch = try { JSONObject(d).optJSONArray("choices")?.optJSONObject(0) } catch (_: Throwable) { null } ?: continue
                    val delta = ch.optJSONObject("delta") ?: ch.optJSONObject("message") ?: continue
                    if (!delta.isNull("content")) content.append(delta.optString("content", ""))
                    val tcs = delta.optJSONArray("tool_calls")
                    if (tcs != null) for (i in 0 until tcs.length()) {
                        val tc = tcs.getJSONObject(i)
                        val idx = tc.optInt("index", i)
                        val cur = calls.getOrPut(idx) { JSONObject().put("type", "function").put("id", "").put("function", JSONObject().put("name", "").put("arguments", "")) }
                        if (tc.has("id") && !tc.isNull("id")) cur.put("id", tc.optString("id"))
                        val f = tc.optJSONObject("function")
                        if (f != null) {
                            val cf = cur.getJSONObject("function")
                            if (f.has("name") && !f.isNull("name")) cf.put("name", cf.optString("name") + f.optString("name"))
                            if (f.has("arguments") && !f.isNull("arguments")) cf.put("arguments", cf.optString("arguments") + f.optString("arguments"))
                        }
                    }
                    n++
                    if (n % 8 == 0) progress("… ${content.length + 1} chars")
                } else if (line.isNotBlank()) {
                    sb.append(line)
                }
            }
        }
        c.disconnect()
        if (content.isEmpty() && calls.isEmpty() && sb.isNotEmpty()) {
            try { plain = JSONObject(sb.toString()).getJSONArray("choices").getJSONObject(0).getJSONObject("message") } catch (_: Throwable) {}
            if (plain != null) return plain
            throw RuntimeException("Unexpected response: ${sb.toString().take(300)}")
        }
        val m = JSONObject().put("role", "assistant").put("content", content.toString())
        if (calls.isNotEmpty()) { val arr = JSONArray(); for (v in calls.values) { if (v.optString("id").isEmpty()) v.put("id", "call_" + arr.length()); arr.put(v) }; m.put("tool_calls", arr) }
        return m
    }

    fun download(url: String, dest: File, maxBytes: Long = 60_000_000L): String {
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return "error: only http/https urls"
        dest.parentFile?.mkdirs()
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 60000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9) ReelCode")
        val code = c.responseCode
        if (code !in 200..299) { c.disconnect(); return "error: http $code" }
        var total = 0L
        c.inputStream.use { ins ->
            dest.outputStream().use { out ->
                val buf = ByteArray(32768)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) { out.close(); dest.delete(); c.disconnect(); return "error: file larger than limit" }
                    out.write(buf, 0, n)
                }
            }
        }
        c.disconnect()
        return "ok: saved $total bytes"
    }

    fun listModels(base: String, key: String): List<String> {
        val (code, text) = request("$base/models", key, null, 60000)
        if (code !in 200..299) throw RuntimeException("HTTP $code: ${text.take(300)}")
        val arr = JSONObject(text).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("id")?.let { if (it.isNotEmpty()) out.add(it) }
        out.sort()
        return out
    }
}

class Agent(private val prefs: Prefs, private val project: Project, private val host: Host) {
    private val history = ArrayList<JSONObject>()
    private val historyFile = File(project.dir.parentFile, "chat.json")

    init {
        try {
            if (historyFile.exists()) {
                val a = JSONArray(historyFile.readText())
                for (i in 0 until a.length()) history.add(a.getJSONObject(i))
            }
        } catch (_: Throwable) { history.clear() }
    }

    fun displayHistory(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (m in history) {
            val role = m.optString("role")
            if (role == "user" || (role == "assistant" && m.optString("content").isNotEmpty() && m.optString("content") != "null"))
                out.add(Pair(role, m.optString("content")))
        }
        return out
    }

    fun clear() { history.clear(); save() }

    private fun save() {
        try { historyFile.writeText(JSONArray(history).toString()) } catch (_: Throwable) {}
    }

    private fun trimmed(): List<JSONObject> {
        var list: List<JSONObject> = history
        if (list.size > 36) {
            list = list.subList(list.size - 36, list.size)
            var i = 0
            while (i < list.size && list[i].optString("role") != "user") i++
            list = list.subList(i, list.size)
        }
        return list
    }

    private fun tools(): JSONArray {
        fun fn(name: String, desc: String, props: JSONObject, req: List<String>): JSONObject {
            val params = JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(req))
            return JSONObject().put("type", "function").put("function",
                JSONObject().put("name", name).put("description", desc).put("parameters", params))
        }
        fun s(d: String) = JSONObject().put("type", "string").put("description", d)
        fun n(d: String) = JSONObject().put("type", "number").put("description", d)
        val a = JSONArray()
        a.put(fn("get_timeline", "Return the current timeline JSON (canvas, tracks, clips with ids).", JSONObject(), emptyList()))
        a.put(fn("list_files", "List project files (media the user added or downloaded) with sizes.", JSONObject(), emptyList()))
        a.put(fn("media_info", "Duration, size and kind of a media file in the project.", JSONObject().put("path", s("e.g. assets/clip.mp4")), listOf("path")))
        a.put(fn("download_media", "Download an image, video or audio file from an http(s) URL into the project (max 60 MB).",
            JSONObject().put("url", s("direct file url")).put("path", s("destination, e.g. assets/bg.jpg")), listOf("url", "path")))
        a.put(fn("set_canvas", "Set the video canvas. Preview and export use exactly this aspect.",
            JSONObject().put("aspect", s("9:16, 16:9, 1:1 or 4:5")).put("fps", n("frames per second, 5-30, default 30")), listOf("aspect")))
        a.put(fn("add_track", "Add a track of a type: video, image, text or audio.", JSONObject().put("type", s("video|image|text|audio")).put("name", s("optional name")), listOf("type")))
        a.put(fn("add_clip", "Add a clip. The clip kind is detected from the file (image, video, audio) or text; it is always placed on a track of its own kind. track may be a track id or a type. Text clips need text; other clips need src (project path). start defaults to the end of the track. dur defaults to 3s for image/text and the file length for video/audio.",
            JSONObject().put("track", s("track id or type"))
                .put("src", s("project file path for image/video/audio")).put("text", s("text for text clips (Arabic ok)"))
                .put("start", n("seconds on the timeline")).put("dur", n("seconds shown"))
                .put("in", n("video/audio only: start offset inside the source file, seconds"))
                .put("x", n("center x as fraction of canvas width, default 0.5")).put("y", n("center y as fraction of canvas height, default 0.5"))
                .put("w", n("width as fraction of canvas: text wrap width (default 0.9) or media box (default 1)"))
                .put("h", n("media box height fraction, default 1"))
                .put("scale", n("extra scale, default 1")).put("fit", s("cover (fill, default) or contain (letterbox) for image/video"))
                .put("anim", s("none|fade|zoom|slide-up|slide-left|pop")).put("size", n("text size in canvas pixels, default 64"))
                .put("color", s("text color like #ffffff")).put("bg", s("optional text background like #99000000"))
                .put("weight", s("bold (default) or normal")).put("volume", n("video/audio volume 0..1"))
                .put("speed", n("VIDEO only: playback speed 0.25-4, default 1"))
                .put("kbz0", n("IMAGE only: ken-burns zoom at start, default 1")).put("kbz1", n("IMAGE only: ken-burns zoom at end, e.g. 1.2"))
                .put("kbx0", n("IMAGE: pan x at start as fraction of canvas width, e.g. -0.05")).put("kbx1", n("pan x at end"))
                .put("kby0", n("IMAGE: pan y at start")).put("kby1", n("pan y at end"))
                .put("rot", n("rotation degrees")).put("opacity", n("0..1"))
                .put("trans", s("transition in: none|fade|slide-left|slide-right|slide-up|slide-down|zoom-in|zoom-out|wipe-right|wipe-left|wipe-down|wipe-up|circle")).put("transDur", n("transition seconds, default 0.5"))
                .put("filter", s("colour look: none|bw|warm|cool|vivid|fade|cinema|sepia")).put("bright", n("brightness -1..1")).put("contrast", n("contrast 0..2, default 1")).put("sat", n("saturation 0..2, default 1"))
                .put("align", s("text: left|center|right")).put("stroke", n("text outline width px")).put("strokeColor", s("text outline color")), listOf("track")))
        a.put(fn("update_clip", "Change fields of an existing clip by id (same fields as add_clip).",
            JSONObject().put("id", s("clip id")).put("fields", JSONObject().put("type", "object").put("description", "fields to change")), listOf("id", "fields")))
        a.put(fn("delete_clip", "Delete a clip by id.", JSONObject().put("id", s("clip id")), listOf("id")))
        a.put(fn("split_clip", "Split a clip into two at an absolute timeline time (seconds). Returns the new second clip id.",
            JSONObject().put("id", s("clip id")).put("at", n("absolute timeline seconds inside the clip")), listOf("id", "at")))
        a.put(fn("duplicate_clip", "Copy a clip with all its settings; start defaults to right after the original.",
            JSONObject().put("id", s("clip id")).put("start", n("optional start seconds")), listOf("id")))
        a.put(fn("set_keyframes", "Animate one property of a clip over time. prop: x, y (center fraction of canvas), scale (multiplier), rot (degrees), opacity (0..1). keys: list of {t: seconds from the clip START, v: value, e: linear|in|out|inout|hold}. Replaces that prop's keys; empty list clears them. Example slide in from the left: prop x, keys [{t:0,v:-0.2},{t:0.6,v:0.5,e:out}].",
            JSONObject().put("clip", s("clip id")).put("prop", s("x|y|scale|rot|opacity"))
                .put("keys", JSONObject().put("type", "array").put("description", "[{t,v,e}]").put("items", JSONObject().put("type", "object"))), listOf("clip", "prop", "keys")))
        a.put(fn("add_svg", "Design a graphic: you write an SVG (shapes, icons, lower-thirds, title cards, stickers, badges, gradients; text in SVG works with system fonts). The app rasterises it once to a transparent PNG and adds it as an IMAGE clip on the image track so it overlays video. Give a viewBox. w/h = size as fractions of the canvas (default w 1, h from the SVG aspect). x,y = center fractions.",
            JSONObject().put("svg", s("complete <svg ...>...</svg> markup")).put("name", s("short file name, letters/digits/_"))
                .put("start", n("seconds on the timeline, default track end")).put("dur", n("seconds, default 3"))
                .put("x", n("center x fraction, default 0.5")).put("y", n("center y fraction, default 0.5"))
                .put("w", n("width fraction of canvas")).put("h", n("height fraction of canvas, optional"))
                .put("anim", s("none|fade|zoom|slide-up|slide-left|pop")), listOf("svg", "name")))
        a.put(fn("check_timeline", "Validate the timeline (files exist, sizes) and refresh the preview. Call after changes.", JSONObject(), emptyList()))
        a.put(fn("render_video", "Export the timeline to an MP4 saved in the gallery (Movies/ReelCode). Only when the user asks to export.",
            JSONObject().put("name", s("file name without extension")), listOf("name")))
        return a
    }

    private val system = """You are ReelCode, a video-editing agent inside an Android app on a weak phone. You edit a real timeline with tracks, exactly like the editor UI the user sees under the preview. The user can also edit the same timeline by hand.

MODEL
- Canvas: set with set_canvas (9:16 = 720x1280, 16:9 = 1280x720, 1:1 = 720x720, 4:5 = 720x900). Preview and export use exactly this size. Check get_timeline for the current canvas before placing things.
- Tracks: video, image, text, audio. Clips live on a track of their own kind; the kind is detected from the file. Video is drawn lowest, images above it, text on top.
- IMAGE clips: free duration (extend as long as you want). Fit cover (fill/crop) or contain (letterbox). Ken-burns: kbz0/kbz1 zoom, kbx0/kbx1/kby0/kby1 pan. Default for a new image is a slow 1.0 to 1.12 push-in.
- VIDEO clips: their length is limited by the source file (srcDur). Use "in" to trim the start, "dur" for how long, speed 0.25-4, volume 0-1. A video plays with its own sound.
- TEXT clips: text, size (canvas px), color, bg, stroke/strokeColor outline, align, weight, w wrap fraction, x,y center. Arabic and any language work. Title around y 0.5, lower third around y 0.8.
- All clips: x,y (center fractions), scale, rot (degrees), opacity, anim (none|fade|zoom|slide-up|slide-left|pop), trans (in-transition: fade, slide-left/right/up/down, zoom-in, zoom-out, wipe-right/left/down/up, circle) with transDur, filter (bw|warm|cool|vivid|fade|cinema|sepia) and bright/contrast/sat colour adjust.
- KEYFRAMES: set_keyframes(clip, prop, keys) animates x, y, scale, rot or opacity over time (t = seconds from clip start; ease linear|in|out|inout|hold). Use it for moves, pulses, spins, fades in and out.
- GRAPHICS: add_svg lets you design shapes, icons, lower-thirds, title cards, stickers and badges as SVG. Always include a viewBox. It becomes a transparent image clip you can animate with anim, trans and keyframes.
- Audio: one audio source is exported without re-encoding (the first audio-track clip, else the first video's audio, ignored for sped-up video); audio must be AAC (.m4a/.mp4). No mixing yet.

INCREMENTAL EDITS (important): every request adds to or changes the existing timeline. NEVER rebuild or clear it, never delete or overwrite clips the user did not ask you to touch. Several tasks in one message or across messages accumulate: use add_clip for new things, update_clip for changes, delete_clip only for what was asked. Each edit is undoable by the user.

BATCHING: the provider rate-limits requests. Make as many tool calls as you can in ONE reply (for example all add_clip calls together) instead of one call per reply, and finish with a short answer. If a turn was interrupted, the timeline already contains what was done: call get_timeline first and continue only what is missing; never re-add things that exist.

WORKFLOW: list_files and media_info to see media; use add_clip/update_clip/delete_clip; call check_timeline; then reply briefly in the user's language saying what you did. Media comes from the user (+Media button, they tell you the paths) or download_media from a direct URL. Do not export unless asked. Keep replies short and plain; do not paste JSON in chat."""

    private fun callModel(): JSONObject {
        val msgs = JSONArray()
        val cur = try { host.exec("get_timeline", JSONObject()) } catch (_: Throwable) { "{}" }
        msgs.put(JSONObject().put("role", "system").put("content", system +
            "\n\nCURRENT TIMELINE (authoritative and live: the user may have edited it by hand since your last turn; always build on it):\n" + cur))
        for (m in trimmed()) msgs.put(m)
        val body = JSONObject().put("model", prefs.model).put("messages", msgs)
            .put("tools", tools()).put("tool_choice", "auto").put("temperature", 0.3).put("max_tokens", 4096).put("stream", true)
        return throttled(body.toString())
    }

    private fun throttled(body: String): JSONObject {
        var attempt = 0
        while (true) {
            synchronized(gate) {
                val wait = lastCall + minGapMs - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                lastCall = System.currentTimeMillis()
            }
            try {
                return Http.streamChat(prefs.baseUrl + "/chat/completions", prefs.apiKey, body) { host.progress(it) }
            } catch (e: HttpStatusException) {
                val retryable = e.code == 429 || e.code in 500..599 || e.code == 408
                if (!retryable || attempt >= 5) throw e
                val secs = Math.max(1.0, Math.min(90.0, e.retryAfter ?: (3.0 * (1 shl attempt))))
                attempt++
                var left = secs.toInt()
                while (left > 0) { host.progress("⏳ ${e.code} rate limit, retry $attempt/5 in ${left}s"); Thread.sleep(1000); left-- }
            } catch (e: java.io.IOException) {
                if (attempt >= 2) throw e
                attempt++
                host.progress("connection problem, retry $attempt/2")
                Thread.sleep(2500)
            }
        }
    }

    private val done = HashMap<String, String>()
    private val gate = Any()
    private var lastCall = 0L
    var minGapMs = 1500L

    private fun runTool(name: String, args: JSONObject): String {
        return try {
            when (name) {
                "list_files" -> project.list()
                "media_info" -> {
                    val f = project.resolve(args.optString("path")) ?: return "error: bad path"
                    if (!f.exists()) "error: not found" else Media.info(f).toString()
                }
                "download_media" -> {
                    host.say("⬇️ ${args.optString("path")}")
                    val f = project.resolve(args.optString("path")) ?: return "error: bad path"
                    Http.download(args.optString("url"), f)
                }
                "add_svg" -> {
                    val svgText = args.optString("svg")
                    if (!svgText.contains("<svg")) return "error: svg must be complete <svg ...> markup"
                    val tl = try { JSONObject(host.exec("get_timeline", JSONObject())) } catch (_: Throwable) { JSONObject() }
                    val cw = tl.optInt("width", 720); val ch = tl.optInt("height", 1280)
                    val nm = args.optString("name", "svg").replace(Regex("[^A-Za-z0-9_]"), "_").ifEmpty { "svg" }
                    val rel = "assets/svg_$nm.png"
                    val f = project.resolve(rel) ?: return "error: bad name"
                    val wf = if (args.has("w")) args.optDouble("w") else 1.0
                    val hf = if (args.has("h")) args.optDouble("h") else 0.0
                    val px = try { Svg.render(svgText, f, (wf * cw).toInt(), (hf * ch).toInt()) } catch (e: Throwable) { return "error: SVG not valid: ${e.message}" }
                    val pw = px.substringBefore('x').toDouble(); val ph = px.substringAfter('x').toDouble()
                    val ca = JSONObject().put("track", "image").put("src", rel).put("fit", "contain").put("kbz0", 1.0).put("kbz1", 1.0)
                        .put("w", pw / cw).put("h", ph / ch).put("dur", if (args.has("dur")) args.optDouble("dur") else 3.0)
                    for (k in listOf("start", "x", "y", "anim")) if (args.has(k)) ca.put(k, args.get(k))
                    if (!ca.has("anim")) ca.put("anim", "none")
                    host.say("🎨 $nm")
                    host.exec("add_clip", ca) + " (svg rasterised ${px}px, file $rel)"
                }
                "add_clip" -> {
                    val src = args.optString("src")
                    if (src.isNotEmpty()) {
                        val f = project.resolve(src)
                        if (f == null || !f.exists()) return "error: file not found: $src"
                        val mi = Media.info(f)
                        val dur = mi.optDouble("duration", 0.0)
                        if (dur > 0) {
                            args.put("srcDur", dur)
                            if (!args.has("dur")) args.put("dur", Math.max(0.2, dur - args.optDouble("in", 0.0)))
                        }
                        if (mi.optBoolean("hasAudio", false)) args.put("hasAudio", true)
                        if (mi.optInt("width") > 0) { args.put("srcW", mi.optInt("width")); args.put("srcH", mi.optInt("height")) }
                    }
                    host.say("➕ ${args.optString("track")}")
                    host.exec(name, args)
                }
                "get_timeline", "set_canvas", "add_track", "update_clip", "delete_clip", "check_timeline", "render_video", "set_keyframes", "split_clip", "duplicate_clip" -> {
                    if (name == "render_video") host.say("🎬 render...")
                    host.exec(name, args)
                }
                else -> "error: unknown tool $name"
            }
        } catch (e: Throwable) {
            "error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** Runs on a background thread. Returns final assistant text. */
    /** Add a new user message and run the turn. On failure history is kept so resume() continues the same turn. */
    fun send(userText: String): String {
        history.add(JSONObject().put("role", "user").put("content", userText))
        save()
        return loop()
    }

    /** True when the saved history ends mid-turn (a user message or tool results without a final answer). */
    fun canResume(): Boolean {
        val last = history.lastOrNull() ?: return false
        val r = last.optString("role")
        return r == "user" || r == "tool"
    }

    /** Continue the same turn after an error: completed tool calls are in history and are never re-run. */
    fun resume(): String = loop()

    private fun loop(): String {
        var steps = 0
        while (steps < 20) {
            steps++
            val m = callModel()
            val content = if (m.isNull("content")) "" else m.optString("content", "")
            val calls = m.optJSONArray("tool_calls")
            val am = JSONObject().put("role", "assistant").put("content", content)
            if (calls != null && calls.length() > 0) am.put("tool_calls", calls)
            history.add(am)
            if (calls == null || calls.length() == 0) { save(); return content }
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val args = try { JSONObject(fn.optString("arguments", "{}").ifBlank { "{}" }) } catch (_: Throwable) { JSONObject() }
                val cid = call.optString("id")
                var res = if (cid.isNotEmpty() && done.containsKey(cid)) done[cid]!! else runTool(fn.getString("name"), args)
                if (cid.isNotEmpty()) done[cid] = res
                if (res.length > 6000) res = res.take(6000) + "\n...(truncated)"
                history.add(JSONObject().put("role", "tool").put("tool_call_id", call.optString("id")).put("content", res))
            }
            save()
        }
        save()
        return "(stopped after too many steps)"
    }
}
