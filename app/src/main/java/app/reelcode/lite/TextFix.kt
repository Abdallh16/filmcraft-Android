package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject

/** Repairs escape artifacts the model leaves in text: a literal backslash-n instead of a line break, escaped quotes, tabs. Never touches code-like fields. */
object TextFix {
    private val SKIP = setOf("svg", "html", "css", "js", "code", "script", "path", "src", "url", "file", "regex", "json", "data", "id", "kind", "track", "to", "from", "svgText", "content")
    fun fix(s: String): String {
        if (s.indexOf('\\') < 0) return s
        var t = s
        t = t.replace("\\r\\n", "\n").replace("\\n", "\n").replace("\\r", "\n").replace("\\t", " ")
        t = t.replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
        return t
    }
    /** True when a backslash escape is still visible in text that should be plain. */
    fun hasArtifact(s: String): Boolean = Regex("\\\\[nrtu\"']").containsMatchIn(s)
    fun deep(o: Any?, key: String = ""): Any? = when (o) {
        is String -> if (key in SKIP) o else fix(o)
        is JSONObject -> { val ks = ArrayList<String>(); val it = o.keys(); while (it.hasNext()) ks.add(it.next()); for (k in ks) { val v = o.opt(k); val nv = deep(v, k); if (nv !== v) o.put(k, nv) }; o }
        is JSONArray -> { for (i in 0 until o.length()) { val v = o.opt(i); val nv = deep(v, key); if (nv !== v) o.put(i, nv) }; o }
        else -> o
    }
    fun args(a: JSONObject) { deep(a) }
}
