package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Global media library shared by every project. Every fetched photo, clip and track is hashed (sha256), copied once into app storage and indexed with
 * its source URL, licence and topic words. Searches look here FIRST so the same files are never downloaded twice, and a track or photo that was rejected for
 * a topic is never offered again for that topic.
 */
object MediaLib {
    private val STOP = setOf("the", "a", "an", "of", "and", "or", "in", "on", "for", "to", "with", "free", "royalty", "photo", "image", "video", "music", "sound", "audio", "no", "copyright", "hd", "4k", "background")
    private val lock = Any()
    private var cache: JSONArray? = null

    private fun dir(): File = File(Session.app.filesDir, "medialib").also { it.mkdirs() }
    private fun idxFile() = File(dir(), "index.json")
    private fun load(): JSONArray {
        cache?.let { return it }
        val a = try { if (idxFile().exists()) JSONArray(idxFile().readText()) else JSONArray() } catch (_: Throwable) { JSONArray() }
        cache = a; return a
    }
    private fun save() { try { idxFile().writeText(load().toString()) } catch (_: Throwable) {} }

    fun tokens(s: String): Set<String> = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }.toSet()

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins -> val b = ByteArray(65536); while (true) { val r = ins.read(b); if (r < 0) break; md.update(b, 0, r) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun file(e: JSONObject): File = File(dir(), e.optString("file"))
    private fun rejectedFor(e: JSONObject, qt: Set<String>): Boolean {
        val rj = e.optJSONArray("rejected") ?: return false
        for (i in 0 until rj.length()) { val t = tokens(rj.optString(i)); if (t.isNotEmpty() && qt.count { it in t } * 2 >= t.size && qt.any { it in t }) return true }
        return false
    }

    fun byUrl(url: String): JSONObject? = synchronized(lock) {
        val a = load(); for (i in 0 until a.length()) { val e = a.getJSONObject(i); val us = e.optJSONArray("urls") ?: continue; for (j in 0 until us.length()) if (us.optString(j) == url && file(e).exists()) return e }; null
    }

    /** Stores a fetched file once (by hash) and adds the topic words. Returns the library id. */
    fun record(f: File, kind: String, url: String, title: String, creator: String, license: String, page: String, query: String, w: Int, h: Int, dur: Double): String? = synchronized(lock) {
        try {
            if (!f.exists() || f.length() < 16) return null
            val id = sha256(f); val a = load()
            var e: JSONObject? = null
            for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) { e = a.getJSONObject(i); break }
            if (e == null || !file(e).exists()) {
                if (e != null) { for (i in 0 until a.length()) if (a.getJSONObject(i) === e) { a.remove(i); break } }
                val ext = f.extension.ifEmpty { "bin" }
                val name = id.take(16) + "." + ext
                f.copyTo(File(dir(), name), true)
                e = JSONObject().put("id", id).put("file", name).put("kind", kind).put("title", title).put("creator", creator).put("license", license).put("page", page)
                    .put("w", w).put("h", h).put("dur", dur).put("added", System.currentTimeMillis()).put("uses", 0).put("tags", JSONArray()).put("urls", JSONArray()).put("rejected", JSONArray())
                a.put(e)
            }
            val ent: JSONObject = e!!
            val tags = ent.getJSONArray("tags"); val have = HashSet<String>(); for (i in 0 until tags.length()) have.add(tags.getString(i))
            for (t in tokens(query) + tokens(title)) if (t !in have && have.size < 60) { tags.put(t); have.add(t) }
            if (url.isNotEmpty()) { val us = ent.getJSONArray("urls"); var has = false; for (i in 0 until us.length()) if (us.optString(i) == url) has = true; if (!has && us.length() < 6) us.put(url) }
            save(); id
        } catch (_: Throwable) { null }
    }

    /** Library entries of this kind whose topic words cover the query, best first. */
    fun find(kind: String, query: String, n: Int): List<JSONObject> = synchronized(lock) {
        val qt = tokens(query); if (qt.isEmpty()) return emptyList()
        val a = load(); val out = ArrayList<Pair<Double, JSONObject>>()
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i); if (e.optString("kind") != kind || !file(e).exists() || rejectedFor(e, qt)) continue
            val tg = HashSet<String>(); val ta = e.getJSONArray("tags"); for (j in 0 until ta.length()) tg.add(ta.getString(j))
            val hit = qt.count { it in tg }; val cover = hit.toDouble() / qt.size
            if (hit >= 1 && cover >= 0.6) out.add(Pair(cover + Math.min(0.2, e.optInt("uses") * 0.02), e))
        }
        out.sortedByDescending { it.first }.take(n).map { it.second }
    }

    /** Copies a library entry into the project's assets and writes the credit line. Returns the project path. */
    fun copyInto(project: Project, e: JSONObject): String? = try {
        val ext = file(e).extension.ifEmpty { "bin" }
        val base = e.optString("kind") + "_lib_" + e.optString("id").take(8) + "." + ext
        val rel = "assets/$base"; val dst = project.resolve(rel)!!
        dst.parentFile?.mkdirs(); if (!dst.exists()) file(e).copyTo(dst, true)
        val cr = File(project.dir, "assets/credits.txt")
        if (!(cr.exists() && cr.readText().contains(rel))) cr.appendText("$rel | ${e.optString("title")} | ${e.optString("creator")} | ${e.optString("license")} | ${e.optString("page")}\n")
        synchronized(lock) { e.put("uses", e.optInt("uses") + 1); save() }
        rel
    } catch (_: Throwable) { null }

    fun describe(e: JSONObject): String = "\"${e.optString("title")}\" by ${e.optString("creator")}, ${e.optString("license")}" + (if (e.optInt("w") > 0) ", ${e.optInt("w")}x${e.optInt("h")}" else "") + (if (e.optDouble("dur") > 0) ", ${"%.1f".format(java.util.Locale.US, e.optDouble("dur"))}s" else "")

    fun findByFile(f: File): JSONObject? = try { val id = sha256(f); synchronized(lock) { val a = load(); (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == id } } } catch (_: Throwable) { null }

    /** Marks an item as unrelated for a topic (never offered again for matching queries). */
    fun reject(id: String, topic: String): Boolean = synchronized(lock) {
        val a = load()
        for (i in 0 until a.length()) { val e = a.getJSONObject(i); if (e.optString("id") == id) { e.getJSONArray("rejected").put(topic.ifBlank { (0 until e.getJSONArray("tags").length()).take(6).joinToString(" ") { e.getJSONArray("tags").getString(it) } }); save(); return true } }
        false
    }
    fun unreject(id: String) = synchronized(lock) { val a = load(); for (i in 0 until a.length()) { val e = a.getJSONObject(i); if (e.optString("id") == id) { e.put("rejected", JSONArray()); save() } } }
    fun delete(id: String) = synchronized(lock) { val a = load(); for (i in 0 until a.length()) { val e = a.getJSONObject(i); if (e.optString("id") == id) { try { file(e).delete() } catch (_: Throwable) {}; a.remove(i); save(); break } } }
    fun all(): List<JSONObject> = synchronized(lock) { val a = load(); (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optLong("added") } }
    fun totalBytes(): Long = all().sumOf { try { file(it).length() } catch (_: Throwable) { 0L } }

    /** Keeps the library under capBytes: evicts the least used, then oldest, entries. Returns how many were removed. */
    fun trim(capBytes: Long): Int {
        var removed = 0
        var total = totalBytes()
        if (total <= capBytes) return 0
        val order = all().sortedWith(compareBy({ it.optInt("uses") }, { it.optLong("added") }))
        for (e in order) { if (total <= capBytes) break; val sz = try { file(e).length() } catch (_: Throwable) { 0L }; delete(e.optString("id")); total -= sz; removed++ }
        return removed
    }
}
