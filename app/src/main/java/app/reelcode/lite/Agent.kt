package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

interface Host {
    fun previewCheck(): String
    fun render(args: JSONObject): String
    fun say(text: String)
}

object Http {
    fun request(url: String, key: String, body: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
        c.readTimeout = 180000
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

    fun download(url: String, dest: File, maxBytes: Long = 60_000_000L): String {
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return "error: only http/https urls"
        dest.parentFile?.mkdirs()
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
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
        val (code, text) = request("$base/models", key, null)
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
        a.put(fn("write_file", "Create or overwrite a project file (e.g. composition.html, styles.css, data.json). Always send the full file content.",
            JSONObject().put("path", s("relative path, e.g. composition.html")).put("content", s("full file text")), listOf("path", "content")))
        a.put(fn("read_file", "Read a text project file.", JSONObject().put("path", s("relative path")), listOf("path")))
        a.put(fn("list_files", "List project files with sizes (includes media the user added).", JSONObject(), emptyList()))
        a.put(fn("download_media", "Download an image, audio or font file from an http(s) URL into the project (max 60 MB).",
            JSONObject().put("url", s("direct file url")).put("path", s("destination path, e.g. assets/bg.jpg")), listOf("url", "path")))
        a.put(fn("preview_check", "Reload the composition in the preview and report duration, size and any JavaScript errors. Call after every change.", JSONObject(), emptyList()))
        a.put(fn("render_video", "Render composition.html to an MP4 saved in the phone's Movies/ReelCode folder. Takes a while; only call when the preview check is clean and the user wants the video.",
            JSONObject().put("name", s("output file name without extension")).put("fps", n("frames per second, default from composition, max 30"))
                .put("audio", s("optional project path of an .m4a/.aac audio file to add")), listOf("name")))
        return a
    }

    private val system = """You are ReelCode, a video-editing agent inside an Android app running on a weak phone. You make videos by writing a web page (HTML/CSS/JS/JSON) that is shown in a WebView and rendered frame by frame to MP4.

COMPOSITION CONTRACT (composition.html in the project root):
- Fixed pixel size. Default 720x1280 (portrait). Set <meta name="viewport" content="width=WIDTH, initial-scale=1">, and html/body with exactly that width/height and overflow:hidden.
- Define globals: window.WIDTH, window.HEIGHT, window.FPS (<=30), window.DURATION (seconds).
- Define window.seek(t): put the page in the exact visual state for time t seconds. It must be deterministic and pure from t. Do NOT use setTimeout, setInterval, requestAnimationFrame, CSS animations or Date for animation; compute everything from t (opacity, transforms, positions, text, canvas drawing). The app calls seek(t) for each frame, both for preview and for rendering.
- Call window.seek(0) once at the end of the script.
- Media: images and fonts via relative paths (assets/x.jpg). No <video> elements in v1 (frames are not captured reliably): use images, canvas, CSS and text. Audio is added with render_video(audio=...) and only .m4a/.aac files work.
- No network at render time: if you want a JS library, download_media it into assets/ first and load it with a relative <script src>. Prefer plain JS and canvas to stay light.
- Keep it light: avoid huge images (downscale choice), heavy blur or shadows, thousands of DOM nodes.

WORKFLOW: list_files to see what the user added, write_file composition.html, preview_check, fix errors, then tell the user briefly in their language what you made. Call render_video only when the user asks to render/export. Reply in the user's language, short and plain. Do not paste code in chat replies."""

    private fun callModel(): JSONObject {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        for (m in trimmed()) msgs.put(m)
        val body = JSONObject().put("model", prefs.model).put("messages", msgs)
            .put("tools", tools()).put("tool_choice", "auto").put("temperature", 0.3).put("max_tokens", 8192)
        val (code, text) = Http.request(prefs.baseUrl + "/chat/completions", prefs.apiKey, body.toString())
        if (code !in 200..299) throw RuntimeException("HTTP $code: ${text.take(400)}")
        return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
    }

    private fun runTool(name: String, args: JSONObject): String {
        return try {
            when (name) {
                "write_file" -> { host.say("✏️ ${args.optString("path")}"); project.write(args.optString("path"), args.optString("content")) }
                "read_file" -> project.read(args.optString("path"))
                "list_files" -> project.list()
                "download_media" -> {
                    host.say("⬇️ ${args.optString("path")}")
                    val f = project.resolve(args.optString("path")) ?: return "error: bad path"
                    Http.download(args.optString("url"), f)
                }
                "preview_check" -> host.previewCheck()
                "render_video" -> { host.say("🎬 render..."); host.render(args) }
                else -> "error: unknown tool $name"
            }
        } catch (e: Throwable) {
            "error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** Runs on a background thread. Returns final assistant text. */
    fun send(userText: String): String {
        history.add(JSONObject().put("role", "user").put("content", userText))
        save()
        var steps = 0
        while (steps < 14) {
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
                var res = runTool(fn.getString("name"), args)
                if (res.length > 6000) res = res.take(6000) + "\n...(truncated)"
                history.add(JSONObject().put("role", "tool").put("tool_call_id", call.optString("id")).put("content", res))
            }
            save()
        }
        save()
        return "(stopped after too many steps)"
    }
}
