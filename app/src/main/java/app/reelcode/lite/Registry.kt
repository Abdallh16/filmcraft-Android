package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Data-driven registry for transitions, elements, sounds and caption styles. Everything lives in pack folders
 * (files/packs/<pack>/pack.json plus its files). New items are added by importing a pack or by the agent calling register_item,
 * with no code change. Pack format (all keys optional):
 * {"name":"My pack","version":1,
 *  "transitions":[{"name":"quick-up","tx":0,"ty":1,"scale":1,"rot":0,"opacity":0,"blur":0,"mask":0,"ease":"out","dur":0.4}],
 *  "elements":[{"name":"star","svg":"<svg ...>{c1} {c2}</svg>","w":0.2,"h":0.2} | {"name":"logo","image":"logo.png"} | {"name":"burst","lottie":"burst.json"}],
 *  "sounds":[{"name":"whoosh","file":"whoosh.mp3","role":"sfx","volume":0.8}],
 *  "captionStyles":[{"name":"mine","options":{"mode":"karaoke","color":"#fff","hlColor":"#0f0","size":64}}]}
 * Transition fields: tx/ty = start offset as a fraction of the canvas width/height, scale/rot/opacity/blur = values at the start (they ease to normal),
 * mask 0 none, 1 wipe-right, 2 wipe-left, 3 wipe-down, 4 wipe-up, 5 circle, ease linear|out|inout|back.
 */
object Registry {
    private fun dir() = File(Session.app.filesDir, "packs").apply { mkdirs() }
    private var cache: List<Pair<File, JSONObject>>? = null
    private var stamp = 0L

    private const val STARTER = """{"name":"Starter pack","version":1,
"transitions":[{"name":"rise","ty":0.25,"opacity":0,"ease":"out","dur":0.5},{"name":"drop-soft","ty":-0.25,"opacity":0,"ease":"back","dur":0.6},{"name":"zoom-spin","scale":0.2,"rot":-180,"opacity":0,"ease":"out","dur":0.5},
{"name":"slide-long","tx":1.4,"opacity":0.2,"ease":"inout","dur":0.7},{"name":"iris-slow","mask":5,"ease":"inout","dur":0.9},{"name":"pop-blur","scale":1.4,"blur":0.1,"opacity":0,"ease":"out","dur":0.5},{"name":"tilt-in","rot":25,"tx":0.3,"opacity":0,"ease":"back","dur":0.6}],
"elements":[{"name":"star","w":0.18,"h":0.18,"svg":"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 100 100'><path d='M50 6 L61 38 L95 38 L67 58 L78 92 L50 71 L22 92 L33 58 L5 38 L39 38 Z' fill='{c1}'/></svg>"},
{"name":"heart","w":0.18,"h":0.18,"svg":"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 100 100'><path d='M50 88 C10 58 6 30 26 20 C38 14 48 22 50 30 C52 22 62 14 74 20 C94 30 90 58 50 88 Z' fill='{c1}'/></svg>"},
{"name":"arrow-down","w":0.15,"h":0.15,"svg":"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 100 100'><path d='M38 8 H62 V54 H82 L50 92 L18 54 H38 Z' fill='{c1}'/></svg>"},
{"name":"sparkle","w":0.16,"h":0.16,"svg":"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 100 100'><path d='M50 4 C54 34 66 46 96 50 C66 54 54 66 50 96 C46 66 34 54 4 50 C34 46 46 34 50 4 Z' fill='{c1}'/></svg>"},
{"name":"ring","w":0.25,"h":0.25,"svg":"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 100 100'><circle cx='50' cy='50' r='42' fill='none' stroke='{c1}' stroke-width='8'/></svg>"}],
"captionStyles":[{"name":"yellow-box","options":{"mode":"line","size":58,"color":"#111111","bg":"#FFD60A","stroke":0,"upper":false,"anim":"pop","y":0.78}}]}"""

    @Synchronized fun packs(): List<Pair<File, JSONObject>> {
        val d = dir()
        try { val sd = File(d, "starter").apply { mkdirs() }; val sf = File(sd, "pack.json"); if (!sf.exists()) sf.writeText(STARTER) } catch (_: Throwable) {}
        val st = d.walkTopDown().maxDepth(2).filter { it.name == "pack.json" }.sumOf { it.lastModified() + it.length() }
        if (cache == null || st != stamp) {
            stamp = st
            cache = (d.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { f ->
                try { val j = File(f, "pack.json"); if (j.exists()) Pair(f, JSONObject(j.readText())) else null } catch (_: Throwable) { null }
            }
        }
        return cache!!
    }

    private fun items(key: String): List<Pair<File, JSONObject>> {
        val out = ArrayList<Pair<File, JSONObject>>()
        for ((f, p) in packs()) { val a = p.optJSONArray(key) ?: continue; for (i in 0 until a.length()) a.optJSONObject(i)?.let { out.add(Pair(f, it)) } }
        return out
    }

    fun transitionNames(): List<String> = items("transitions").map { it.second.optString("name") }.filter { it.isNotEmpty() }
    fun transition(name: String): JSONObject? = items("transitions").firstOrNull { it.second.optString("name") == name }?.second
    fun element(name: String): Pair<File, JSONObject>? = items("elements").firstOrNull { it.second.optString("name").equals(name, true) }
    fun sound(name: String): Pair<File, JSONObject>? = items("sounds").firstOrNull { it.second.optString("name").equals(name, true) }
    fun captionStyle(name: String): JSONObject? = items("captionStyles").firstOrNull { it.second.optString("name").equals(name, true) }?.second?.optJSONObject("options")
    fun captionStyleNames(): List<String> = items("captionStyles").map { it.second.optString("name") }

    fun describe(): String {
        val sb = StringBuilder()
        val t = transitionNames(); if (t.isNotEmpty()) sb.append("Pack transitions (use as trans): ").append(t.joinToString(", ")).append('\n')
        val e = items("elements").map { it.second.optString("name") }; if (e.isNotEmpty()) sb.append("Pack elements (add_element): ").append(e.joinToString(", ")).append('\n')
        val s = items("sounds").map { it.second.optString("name") }; if (s.isNotEmpty()) sb.append("Pack sounds (add_sound): ").append(s.joinToString(", ")).append('\n')
        val c = captionStyleNames(); if (c.isNotEmpty()) sb.append("Pack caption styles (add_captions style): ").append(c.joinToString(", ")).append('\n')
        return if (sb.isEmpty()) "(no packs installed; the agent can create items with register_item, the user can import a pack from the Packs button)" else sb.toString()
    }

    /** kind transitions|elements|sounds|captionStyles; item is the JSON object. Saved in the "user" pack, replacing the same name. */
    @Synchronized fun register(kind: String, item: JSONObject): String {
        if (kind !in listOf("transitions", "elements", "sounds", "captionStyles")) return "error: kind must be transitions, elements, sounds or captionStyles"
        val name = item.optString("name").trim(); if (name.isEmpty() || !name.matches(Regex("[A-Za-z0-9_\\- ]{1,40}"))) return "error: name is required (letters, digits, - _ and space, max 40)"
        val d = File(dir(), "user").apply { mkdirs() }
        val f = File(d, "pack.json")
        val p = try { if (f.exists()) JSONObject(f.readText()) else JSONObject().put("name", "User items") } catch (_: Throwable) { JSONObject().put("name", "User items") }
        val a = p.optJSONArray(kind) ?: JSONArray(); val out = JSONArray()
        for (i in 0 until a.length()) if (!a.getJSONObject(i).optString("name").equals(name, true)) out.put(a.getJSONObject(i))
        if (kind == "elements" && item.optString("svg").isNotEmpty() && !item.optString("svg").contains("<svg")) return "error: svg must be complete <svg> markup"
        out.put(item); p.put(kind, out)
        f.writeText(p.toString()); cache = null
        return "ok: registered $kind '$name' in the user pack; it is kept for all future projects"
    }

    /** Imports a .json pack manifest or a .zip (pack.json + files). Returns a status text. */
    fun install(src: File, nameHint: String): String {
        val base = nameHint.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "pack" }
        var id = base; var k = 1
        while (File(dir(), id).exists() && id != "user") id = base + "_" + (k++)
        val d = File(dir(), id); d.mkdirs()
        try {
            val head = ByteArray(4).also { src.inputStream().use { s -> s.read(it) } }
            if (head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()) {
                var n = 0; var total = 0L
                java.util.zip.ZipFile(src).use { z -> for (e in z.entries()) {
                    if (e.isDirectory) continue; if (++n > 400) throw RuntimeException("too many files in the pack")
                    val nm = e.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.'); if (nm.isEmpty()) continue
                    val out = File(d, nm); if (!out.canonicalPath.startsWith(d.canonicalPath + File.separator)) continue
                    z.getInputStream(e).use { i -> out.outputStream().use { o -> val buf = ByteArray(65536); while (true) { val r = i.read(buf); if (r < 0) break; total += r; if (total > 120_000_000L) throw RuntimeException("pack larger than 120 MB"); o.write(buf, 0, r) } } }
                } }
            } else src.copyTo(File(d, "pack.json"), true)
            val j = JSONObject(File(d, "pack.json").readText())
            cache = null
            return "ok: pack '${j.optString("name", id)}' installed: " + listOf("transitions", "elements", "sounds", "captionStyles").joinToString(", ") { "$it ${j.optJSONArray(it)?.length() ?: 0}" }
        } catch (e: Throwable) { try { d.deleteRecursively() } catch (_: Throwable) {}; cache = null; return "error: pack not installed (${e.message}). A pack is a pack.json file, or a zip containing pack.json." }
    }

    fun removePack(id: String) { try { File(dir(), id).deleteRecursively() } catch (_: Throwable) {}; cache = null }
    fun packList(): List<Triple<String, String, String>> = packs().map { (f, p) -> Triple(f.name, p.optString("name", f.name), listOf("transitions", "elements", "sounds", "captionStyles").joinToString(" ") { k -> "${p.optJSONArray(k)?.length() ?: 0} ${k.take(5)}" }) }
}
