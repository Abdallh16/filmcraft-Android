package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Multi-agent: the main agent delegates focused jobs to sub-agents, each with its own role prompt, own history and a limited toolset.
 * Calls are rate-limit safe: at most MAX_PAR run at once, every model request goes through the Agent's throttled() gate (min gap + 429/5xx backoff with Retry-After).
 * State is journaled to subagents.json so a resumed turn does not repeat finished sub-agents; status is shown live through host.progress.
 */
class Sub(
    private val file: File,
    private val allTools: () -> JSONArray,
    private val call: (JSONArray, JSONArray) -> JSONObject,
    private val runTool: (String, JSONObject) -> String,
    private val progress: (String) -> Unit,
    private val cancelled: () -> Boolean
) {
    companion object {
        const val MAX_PAR = 2
        val ROLES = mapOf(
            "planner" to "You are the PLANNER sub-agent of a video editor. Decide the look and structure only: call plan_style, then plan_scenes (names, durations, goals). Do not build clips. Finish with a 3-5 line summary of the style and scene list.",
            "scene_builder" to "You are a SCENE BUILDER sub-agent. Build exactly the scene you are given with tool calls (backgrounds, text, images, animation, captions). Use the project style. Send several tool calls per reply. When done call set_scene built and reply with a 2-line summary of clip ids you made.",
            "qa_reviewer" to "You are the QA / VISION REVIEWER sub-agent. Call use_skill vision-qa once, then check_timeline and inspect_frames (2-3 times across the given time range: start, middle, end). Fix EVERY finding with update_clip/delete_clip (contrast: change colour or add a dark overlay; legibility, cropping, overlap, safe areas, blank frames, fake imagery), then re-inspect the same times until OK (max 3 rounds). Do not redesign. If clean call set_scene verified. Reply with the findings, the fixes and anything you could not fix in 4 lines.",
            "asset_finder" to "You are the ASSET FINDER sub-agent. Use search_media / download_media to find and download images, video or audio that fit the brief. Validate with media_info. Reply with the exact file paths and what each shows. Do not add clips unless told to.",
            "graphics" to "You are the SVG / GRAPHICS DESIGNER sub-agent. Create vector graphics, charts, counters, progress bars, steps, lottie and maps with add_svg, svg_template, add_chart, add_counter, add_progress, add_steps, add_lottie, add_map, add_shape. Keep them inside the canvas and consistent with the project palette. Reply with the clip ids you made.",
            "audio" to "You are the AUDIO sub-agent. Find or place music, voice and sfx (search_media, download_media, add_clip on an audio track), set volume, fadeIn/fadeOut and duck for music under speech, and keyframe volume when needed. Reply with what you placed."
        )
        private val DENY = setOf("delegate", "render_video", "set_canvas", "save_plan", "update_plan")
        private val ONLY = mapOf(
            "planner" to setOf("get_timeline", "plan_style", "plan_scenes", "check_timeline", "list_files", "set_font"),
            "qa_reviewer" to setOf("review_video", "use_skill", "get_timeline", "check_timeline", "inspect_frames", "clip_info", "update_clip", "delete_clip", "set_scene", "split_clip", "set_keyframes"),
            "asset_finder" to setOf("wiki_search", "wiki_article", "wiki_images", "use_skill", "search_media", "download_media", "media_info", "list_files", "get_timeline"),
            "audio" to setOf("search_media", "download_media", "media_info", "list_files", "get_timeline", "add_track", "add_clip", "update_clip", "set_keyframes", "delete_clip", "check_timeline")
        )
    }

    class St(val id: String, val role: String, val task: String) { @Volatile var status = "queued"; @Volatile var step = 0; @Volatile var result = ""; @Volatile var last = "" }
    private val sem = Semaphore(MAX_PAR)
    private val states = LinkedHashMap<String, St>()

    private fun toolsFor(role: String): JSONArray {
        val only = ONLY[role]; val out = JSONArray(); val all = allTools()
        for (i in 0 until all.length()) { val n = all.getJSONObject(i).getJSONObject("function").optString("name"); if (n in DENY) continue; if (only != null && n !in only) continue; out.put(all.getJSONObject(i)) }
        return out
    }

    private fun saved(): JSONObject = try { JSONObject(file.readText()) } catch (_: Throwable) { JSONObject() }
    private fun persist() {
        try { val o = JSONObject(); for ((k, v) in states) o.put(k, JSONObject().put("role", v.role).put("task", v.task).put("status", v.status).put("result", v.result)); file.writeText(o.toString()) } catch (_: Throwable) {}
    }
    private fun statusLine(): String = "\uD83E\uDD16 " + states.values.joinToString(" \u00B7 ") { s -> s.role + (when (s.status) { "done" -> " \u2713"; "failed" -> " \u2717"; "queued" -> " \u23F3 queued"; else -> " \u25B6 step ${s.step}" }) }

    /** tasks: [{id?, role, task}]. Runs them (parallel up to MAX_PAR) and returns their summaries. */
    fun delegate(args: JSONObject): String {
        val arr = args.optJSONArray("tasks") ?: return "error: tasks must be an array of {role, task}. Roles: " + ROLES.keys.joinToString(", ")
        if (arr.length() == 0 || arr.length() > 6) return "error: give 1 to 6 tasks"
        val old = saved()
        val list = ArrayList<St>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i); val role = o.optString("role")
            if (!ROLES.containsKey(role)) return "error: unknown role '$role'. Roles: " + ROLES.keys.joinToString(", ")
            val task = o.optString("task"); if (task.isBlank()) return "error: task text required for $role"
            val id = o.optString("id").ifEmpty { "${role}${i + 1}" }
            val s = St(id, role, task)
            val prev = old.optJSONObject(id)
            if (prev != null && prev.optString("status") == "done" && prev.optString("task") == task) { s.status = "done"; s.result = prev.optString("result") + " (reused from before the interruption)" }
            states[id] = s; list.add(s)
        }
        persist(); progress(statusLine())
        val parallel = args.optBoolean("parallel", true)
        val pool = Executors.newFixedThreadPool(if (parallel) MAX_PAR else 1)
        val futures = list.filter { it.status != "done" }.map { s -> pool.submit(Callable { runOne(s) }) }
        try { for (f in futures) { while (!f.isDone) { if (cancelled()) { pool.shutdownNow(); throw Agent.CancelledException() }; Thread.sleep(500) } } } finally { pool.shutdown() }
        return list.joinToString("\n") { "[${it.id} ${it.role}] ${it.status}: ${it.result.take(900)}" }
    }

    private fun runOne(s: St) {
        sem.acquire()
        try {
            s.status = "running"; persist(); progress(statusLine())
            val msgs = ArrayList<JSONObject>()
            val sys = ROLES[s.role]!! + "\nYou work for a main editor agent on a shared timeline; other sub-agents may be editing other scenes at the same time, so touch only what your task names. Reply in short plain text when finished."
            msgs.add(JSONObject().put("role", "user").put("content", s.task))
            val tl = toolsFor(s.role)
            var steps = 0
            while (steps < 25) {
                if (cancelled()) { s.status = "failed"; s.result = "cancelled"; return }
                steps++; s.step = steps; progress(statusLine())
                val timeline = try { runTool("get_timeline", JSONObject()).take(6000) } catch (_: Throwable) { "" }
                val arr = JSONArray(); arr.put(JSONObject().put("role", "system").put("content", sys + "\n\nTIMELINE NOW:\n" + timeline))
                val keep = if (msgs.size > 24) msgs.subList(msgs.size - 24, msgs.size) else msgs
                var startIdx = 0; while (startIdx < keep.size && keep[startIdx].optString("role") == "tool") startIdx++
                for (k in startIdx until keep.size) arr.put(keep[k])
                val m = try { call(arr, tl) } catch (e: Throwable) { s.status = "failed"; s.result = "model call failed: ${e.message}"; persist(); progress(statusLine()); return }
                val content = if (m.isNull("content")) "" else m.optString("content", "")
                val calls = m.optJSONArray("tool_calls")
                val am = JSONObject().put("role", "assistant").put("content", content); if (calls != null && calls.length() > 0) am.put("tool_calls", calls)
                msgs.add(am)
                if (calls == null || calls.length() == 0) {
                    if (content.isBlank() && steps < 3) { msgs.add(JSONObject().put("role", "user").put("content", "Act now with tool calls or reply with your summary.")); continue }
                    s.status = "done"; s.result = content.ifBlank { "(finished without a summary)" }; persist(); progress(statusLine()); return
                }
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i); val f = c.getJSONObject("function"); val nm = f.optString("name")
                    val parsed = try { JSONObject(f.optString("arguments", "{}").ifBlank { "{}" }) } catch (_: Throwable) { null }
                    val res = if (parsed == null) "error: arguments were not valid JSON" else if (tl.let { t -> (0 until t.length()).none { t.getJSONObject(it).getJSONObject("function").optString("name") == nm } }) "error: tool $nm is not available to this role" else try { runTool(nm, parsed) } catch (e: Throwable) { "error: ${e.message}" }
                    s.last = nm
                    msgs.add(JSONObject().put("role", "tool").put("tool_call_id", c.optString("id")).put("content", res.take(4000)))
                }
            }
            s.status = "done"; s.result = "(stopped after 25 steps; work done so far is in the timeline)"; persist(); progress(statusLine())
        } catch (e: Throwable) { s.status = "failed"; s.result = "error: ${e.message}"; persist() } finally { sem.release() }
    }
}
