package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Durable record of the current agent turn, written to disk after every step:
 * the goal, whether the turn is still unfinished, and a journal of completed tool steps.
 * It lets a turn continue after network loss, an error or the app being killed, without redoing finished work.
 */
class Journal(private val file: File) {
    var active = false; private set
    var goal = ""; private set
    var reason = ""; private set
    private val steps = ArrayList<String>()
    private var total = 0

    init { load() }

    private fun load() {
        try {
            if (!file.exists()) return
            val o = JSONObject(file.readText())
            active = o.optBoolean("active"); goal = o.optString("goal"); reason = o.optString("reason"); total = o.optInt("total")
            val a = o.optJSONArray("steps"); if (a != null) for (i in 0 until a.length()) steps.add(a.getString(i))
        } catch (_: Throwable) { active = false; steps.clear() }
    }

    private fun save() {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONObject().put("active", active).put("goal", goal).put("reason", reason).put("total", total).put("steps", JSONArray(steps)).toString())
            if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
        } catch (_: Throwable) {}
    }

    /** A new user request starts a fresh journal. */
    fun begin(goalText: String) { steps.clear(); total = 0; goal = goalText.take(600); active = true; reason = ""; save() }
    /** The turn ended with a final reply. */
    fun finish() { active = false; reason = ""; save() }
    /** The turn was interrupted (network, error, kill). Stays active so it can resume. */
    fun interrupted(why: String) { if (active) { reason = why.take(200); save() } }
    fun clear() { steps.clear(); total = 0; active = false; goal = ""; reason = ""; save() }

    fun add(tool: String, argsBrief: String, result: String) {
        if (tool == "get_timeline" || tool == "check_timeline") return
        val ok = !result.trimStart().startsWith("error")
        total++
        steps.add("#$total ${if (ok) "ok" else "FAILED"} $tool ${argsBrief.take(90)}" + (if (ok) "" else " -> " + result.take(100)))
        while (steps.size > 60) steps.removeAt(0)
        save()
    }

    fun count() = total

    /** Text injected into the system prompt so a resumed turn never repeats finished steps. */
    fun promptText(): String {
        if (!active || steps.isEmpty()) return ""
        val sb = StringBuilder("\n\nJOURNAL of this request (already DONE and saved in the timeline; do NOT redo these; continue with what remains):\n")
        sb.append("request: ").append(goal).append("\n")
        if (total > steps.size) sb.append("(").append(total - steps.size).append(" earlier steps omitted)\n")
        for (s in steps) sb.append(s).append("\n")
        if (reason.isNotEmpty()) sb.append("The turn was interrupted (").append(reason).append("). Check the timeline with get_timeline, then continue from where it stopped.\n")
        return sb.toString().take(6000)
    }
}
