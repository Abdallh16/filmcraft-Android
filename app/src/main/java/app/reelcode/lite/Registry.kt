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
        try { seedCreative() } catch (_: Throwable) {}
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

    private val AR = mapOf("جذع" to "log wood sit", "مقعد" to "bench sit", "صخرة" to "rock stone", "شجرة" to "tree oak apple", "غيوم" to "cloud sky", "سحابة" to "cloud sky", "شمس" to "sun day", "مسجد" to "mosque islamic", "هلال" to "crescent moon islamic", "فانوس" to "lantern ramadan", "مصحف" to "quran book rehal", "قرآن" to "quran book rehal", "نخلة" to "palm date", "مسبحة" to "tasbih beads", "صحراء" to "desert sand", "بحر" to "sea ocean", "مدينة" to "city street", "مكتب" to "office desk", "غرفة" to "room interior", "مسرح" to "stage theatre", "مختبر" to "lab science", "دماغ" to "brain mind", "عقل" to "brain mind", "باب" to "door", "ساعة" to "clock time", "ميزان" to "scale balance", "خريطة" to "map pin globe", "جريدة" to "newspaper", "عدسة" to "magnifier", "تفاح" to "apple fruit newton", "تفاحة" to "apple fruit newton", "نيوتن" to "newton scientist apple", "جاذبية" to "gravity arrows orbit", "قمر" to "moon orbit", "كوكب" to "earth orbit planet", "أرض" to "earth", "فيزياء" to "atom equation physics", "علم" to "flask atom science", "تلسكوب" to "telescope", "مسرح" to "curtain theatre masks", "قناع" to "mask smile masks", "دمية" to "puppet strings", "تحكم" to "puppet strings control chain", "مرآة" to "broken mirror", "متاهة" to "maze lost", "سلسلة" to "chain bound", "مراقبة" to "eye watching", "ظل" to "shadow figure", "دموع" to "tear cry", "حزن" to "tear broken heart sad", "قلب" to "heart broken", "لولب" to "spiral hypnosis", "تنويم" to "spiral hypnosis", "مانيبيوليشن" to "puppet strings mask manipulation", "تلاعب" to "puppet strings mask manipulation", "نرجسي" to "broken mirror mask", "عقل باطن" to "keyhole head", "بيت" to "cottage house", "مزرعة" to "cottage apple tree", "ريشة" to "quill", "كتاب" to "book principia", "مسجد" to "mosque islam", "هلال" to "crescent star", "قرآن" to "book open quran", "كتاب" to "book open read", "قفل" to "lock shield key", "أمان" to "security shield lock", "حماية" to "shield protect", "ذكاء" to "robot ai brain", "روبوت" to "robot ai", "برمجة" to "code programming", "كود" to "code programming", "خطر" to "warning danger skull", "تحذير" to "warning alert", "سؤال" to "question", "صح" to "check done tick", "خطأ" to "cross wrong error", "شمس" to "sun", "قمر" to "moon night", "نار" to "flame fire", "برق" to "lightning bolt", "ماء" to "drop water", "شجرة" to "tree nature", "ورقة" to "leaf", "وقت" to "hourglass time clock", "تاريخ" to "calendar date", "موقع" to "pin location", "خريطة" to "pin map", "علم" to "flag globe", "تاج" to "crown king", "ميدالية" to "medal award", "جائزة" to "medal trophy award", "ميكروفون" to "microphone voice podcast", "سماعة" to "headphones music", "صوت" to "speaker sound volume", "كتم" to "mute silent", "رسم" to "chart bars", "إحصائيات" to "bars chart data", "ارتفاع" to "chart growth up", "انخفاض" to "chart decline down", "تعليم" to "graduation education", "مدرسة" to "graduation school", "قلم" to "pencil write", "لغز" to "puzzle", "حل" to "puzzle solution", "اتفاق" to "deal handshake agreement", "رسالة" to "chat message", "محادثة" to "chat talk", "إعجاب" to "thumbs up like", "عين" to "eye see", "بصمة" to "fingerprint identity", "هاتف" to "phone smartphone", "لابتوب" to "laptop computer", "انترنت" to "wifi internet", "بطارية" to "battery power", "سحابة" to "cloud", "بيت" to "home house", "فكرة" to "idea lightbulb", "فكر" to "idea brain think", "عقل" to "brain mind", "مخ" to "brain", "مال" to "money coin dollar", "فلوس" to "money coin", "نمو" to "growth chart up bars", "ارتفاع" to "up growth", "هبوط" to "down decline", "خسارة" to "down loss", "هدف" to "target goal", "وقت" to "clock time hourglass", "ساعة" to "clock", "قفل" to "lock", "أمان" to "shield lock safe", "حماية" to "shield", "مفتاح" to "key", "حل" to "key solution", "مشكلة" to "warning problem question", "سؤال" to "question", "خطر" to "warning", "تحذير" to "warning", "قلب" to "heart", "صحة" to "heart health", "كتاب" to "book", "تعلم" to "book graduation learn", "علم" to "science flask atom", "تعليم" to "graduation book", "نجاح" to "trophy star success flag", "فوز" to "trophy", "عالم" to "globe world", "العالم" to "globe world", "أرض" to "globe", "شمس" to "sun", "قمر" to "moon", "نجمة" to "star", "نار" to "fire flame", "ماء" to "water drop", "شجرة" to "tree plant", "نبات" to "plant sprout", "بيت" to "house home", "مسجد" to "mosque islamic", "صلاة" to "mosque islamic", "إسلام" to "islamic moon mosque", "قرآن" to "book open islamic", "تسبيح" to "beads islamic", "دعاء" to "hands islamic", "سيارة" to "car", "هاتف" to "phone mobile", "موبايل" to "phone", "كمبيوتر" to "laptop computer", "إنترنت" to "wifi globe cloud", "بريد" to "mail envelope", "رسالة" to "mail message chat", "كلام" to "speech chat", "حوار" to "chat speech", "ناس" to "people group", "شخص" to "person", "فريق" to "team people", "عين" to "eye see", "رؤية" to "eye", "أذن" to "ear listen", "سمع" to "ear headphones", "ميزان" to "scale balance", "عدل" to "scale", "مقارنة" to "compare scale vs", "خطوات" to "steps stairs ladder", "سلم" to "ladder stairs", "دائرة" to "cycle circle", "دورة" to "cycle", "هرم" to "pyramid levels", "مستويات" to "pyramid levels", "قمع" to "funnel", "جدول" to "calendar timeline", "تاريخ" to "calendar timeline", "رحلة" to "mountain path flag", "جبل" to "mountain", "صاروخ" to "rocket launch", "إطلاق" to "rocket", "بحث" to "magnifier search", "فحص" to "magnifier", "اختيار" to "check tick", "صح" to "tick check", "خطأ" to "cross x wrong", "لا" to "cross", "تفكير" to "thought cloud brain", "صوت" to "mic megaphone", "إعلان" to "megaphone", "تسويق" to "megaphone target", "عمل" to "gear work briefcase", "شغل" to "gear work", "إعدادات" to "gear", "نظام" to "gear system", "طاقة" to "lightning energy", "سرعة" to "lightning fast", "ثقة" to "handshake", "اتفاق" to "handshake", "ذكاء" to "brain robot ai", "تقنية" to "laptop gear tech", "بيانات" to "chart data database", "إحصائية" to "chart pie bars", "نسبة" to "pie chart percent", "دواء" to "pill medicine", "طبيب" to "heart health medicine", "هدية" to "gift", "مفاجأة" to "gift", "جائزة" to "trophy medal", "شهادة" to "graduation medal", "سلسلة" to "chain link", "ارتباط" to "link chain", "سر" to "lock key", "غموض" to "question maze", "متاهة" to "maze", "تحدي" to "mountain flag", "علم النفس" to "brain mask", "قناع" to "mask", "مشاعر" to "heart mask", "ضحك" to "mask smile", "قوة" to "lightning fist star", "قيادة" to "crown flag", "ملك" to "crown")
    /** All element names, optionally by prefix (used by the variety dice). */
    fun names(prefix: String): List<String> {
        val out = ArrayList<String>()
        for ((_, o) in items("elements")) { val nm = o.optString("name"); if (nm.isNotEmpty() && (prefix.isEmpty() || nm.startsWith(prefix))) out.add(nm) }
        return out
    }

    /** Best-fit elements for a line of text (Arabic or English), by name and tag word matches. Returns names only, best first. */
    fun suggest(query: String, prefix: String, count: Int): List<String> {
        val q = query.lowercase()
        val words = HashSet<String>()
        for ((k, v) in AR) if (q.contains(k)) words.addAll(v.split(' '))
        q.split(Regex("[^\\p{L}0-9]+")).filter { it.length > 2 }.forEach { words.add(it) }
        if (words.isEmpty()) return emptyList()
        val sc = ArrayList<Pair<String, Int>>()
        for ((_, o) in items("elements")) {
            val nm = o.optString("name"); if (nm.isEmpty() || (prefix.isNotEmpty() && !nm.startsWith(prefix))) continue
            val hay = (nm.replace('-', ' ') + " " + o.optString("tags")).lowercase().split(Regex("[^a-z0-9]+")).toSet()
            var n = 0; for (w in words) if (w in hay) n += 2 else if (hay.any { it.length > 3 && w.length > 3 && (it.startsWith(w) || w.startsWith(it)) }) n += 1
            if (n > 0) sc.add(nm to n)
        }
        return sc.sortedByDescending { it.second }.take(count).map { it.first }
    }
    /** Quality gate + registration for an agent-written or fetched SVG element. Returns "ok: ..." or "error: ...". */
    fun addCustomElement(name: String, svgText: String, tags: String, wFrac: Double): String {
        val nm = name.trim(); if (!nm.matches(Regex("[A-Za-z0-9_\\- ]{1,40}"))) return "error: name must be letters, digits, - _ and space (max 40)"
        if (svgText.length > 150_000) return "error: svg too large (max 150 KB): simplify it"
        if (Regex("<foreignObject|<image\\b|<script|<animate|<iframe", RegexOption.IGNORE_CASE).containsMatchIn(svgText)) return "error: svg must be plain vector shapes (no image, foreignObject, script or animation tags)"
        if (Regex("<use\\b").findAll(svgText).count() > 100) return "error: too many <use> elements"
        var clean = Svg.sanitize(svgText)
        if (!clean.contains("<svg")) return "error: not an svg"
        val tag = Regex("<svg\\b[^>]*>").find(clean)!!.value
        if (!tag.contains("viewBox")) {
            val w = Regex("\\bwidth=[\"']([0-9.]+)").find(tag)?.groupValues?.get(1); val h = Regex("\\bheight=[\"']([0-9.]+)").find(tag)?.groupValues?.get(1)
            clean = clean.replaceFirst(tag, tag.replaceFirst("<svg", "<svg viewBox=\"0 0 ${w ?: "100"} ${h ?: "100"}\""))
        }
        // size placeholders so the engine can scale it: width/height become {w}/{h}
        val t2 = Regex("<svg\\b[^>]*>").find(clean)!!.value
        val t3 = t2.replace(Regex("\\s(width|height)=[\"'][^\"']*[\"']"), "").replaceFirst("<svg", "<svg width='{w}' height='{h}'")
        clean = clean.replaceFirst(t2, t3)
        val vb = Regex("viewBox=[\"']([^\"']+)").find(t3)?.groupValues?.get(1)?.trim()?.split(Regex("[ ,]+"))?.mapNotNull { it.toDoubleOrNull() }
        val aspect = if (vb != null && vb.size == 4 && vb[2] > 0 && vb[3] > 0) vb[3] / vb[2] else 1.0
        // render test on a worker thread with a time limit: must parse, must draw something, must not be a solid block
        val tmp = File.createTempFile("elt", ".png"); var res = "error: render test timed out (svg too heavy)"
        val th = Thread { res = try {
            val r = Svg.render(clean.replace("{c1}", "#222222").replace("{c2}", "#3377cc").replace("{w}", "96").replace("{h}", (96 * aspect).toInt().coerceIn(8, 400).toString()), tmp, 96, (96 * aspect).toInt().coerceIn(8, 400))
            if (r.startsWith("error")) r else {
                val bm = android.graphics.BitmapFactory.decodeFile(tmp.path)
                if (bm == null) "error: render produced no image" else {
                    var on = 0; val px = IntArray(bm.width * bm.height); bm.getPixels(px, 0, bm.width, 0, 0, bm.width, bm.height)
                    for (p in px) if ((p ushr 24) > 40) on++
                    val f = on.toDouble() / px.size; bm.recycle()
                    if (f < 0.012) "error: the drawing is empty or nearly invisible (${(f * 100).toInt()}% covered): check coordinates and viewBox"
                    else if (f > 0.985) "error: the drawing is a solid block, not a shape: draw an outline or a recognisable object"
                    else "ok"
                }
            }
        } catch (e: Throwable) { "error: render failed (${e.message})" } }
        th.isDaemon = true; th.start(); th.join(8000); tmp.delete()
        if (res != "ok") return res
        val w = wFrac.coerceIn(0.05, 1.0)
        val o = JSONObject().put("name", nm).put("w", w).put("h", w * aspect).put("svg", clean).put("tags", ("custom " + tags).trim())
        val r = register("elements", o)
        return if (r.startsWith("ok")) "ok: element '$nm' saved and checked (renders, ${(aspect * 100).toInt()}% aspect). Use add_element name=$nm. It stays in the catalog for future videos." else r
    }

    fun elementNames(): List<String> = items("elements").map { it.second.optString("name") }.filter { it.isNotEmpty() }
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
        val r = items("recipes"); if (r.isNotEmpty()) sb.append("Recipes (add_recipe name + params; assemble scenes from these instead of drawing): ").append(r.joinToString("; ") { val o = it.second; o.optString("name") + " [" + (o.optJSONObject("params")?.keys()?.asSequence()?.filter { k -> k !in setOf("c1", "c2", "bg", "bg2", "bgel", "start", "dur") }?.joinToString(",") ?: "") + "]" }).append('\n')
        return if (sb.isEmpty()) "(no packs installed; the agent can create items with register_item, the user can import a pack from the Packs button)" else sb.toString()
    }

    /** kind transitions|elements|sounds|captionStyles; item is the JSON object. Saved in the "user" pack, replacing the same name. */
    @Synchronized fun register(kind: String, item: JSONObject): String {
        if (kind !in listOf("transitions", "elements", "sounds", "captionStyles", "recipes")) return "error: kind must be transitions, elements, sounds, captionStyles or recipes"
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
    fun packList(): List<Triple<String, String, String>> = packs().map { (f, p) -> Triple(f.name, p.optString("name", f.name), KINDS.joinToString(" ") { k -> "${p.optJSONArray(k)?.length() ?: 0} ${k.take(5)}" }) }

    private val KINDS = listOf("transitions", "elements", "sounds", "captionStyles", "recipes")

    /** (kind, name) of every item in a pack. */
    fun itemsOfPack(id: String): List<Pair<String, String>> {
        val p = packs().firstOrNull { it.first.name == id }?.second ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (k in KINDS) { val a = p.optJSONArray(k) ?: continue; for (i in 0 until a.length()) out.add(Pair(k, a.optJSONObject(i)?.optString("name") ?: "?")) }
        return out
    }
    fun itemJson(id: String, kind: String, name: String): JSONObject? {
        val a = packs().firstOrNull { it.first.name == id }?.second?.optJSONArray(kind) ?: return null
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("name") == name) return a.getJSONObject(i)
        return null
    }
    private fun writePack(id: String, p: JSONObject) { File(File(dir(), id), "pack.json").writeText(p.toString()); cache = null }
    private fun readPack(id: String): JSONObject? = try { JSONObject(File(File(dir(), id), "pack.json").readText()) } catch (_: Throwable) { null }

    /** Removes one item (its files are kept if another item uses them; unused files are deleted). */
    @Synchronized fun removeItem(id: String, kind: String, name: String): String {
        val p = readPack(id) ?: return "error: pack not found"
        val a = p.optJSONArray(kind) ?: return "error: no such item"; val out = JSONArray(); var found: JSONObject? = null
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("name") == name && found == null) found = o else out.put(o) }
        if (found == null) return "error: no such item"
        p.put(kind, out); writePack(id, p)
        for (k in listOf("file", "image", "lottie")) { val fn = found.optString(k); if (fn.isNotEmpty() && !p.toString().contains("\"" + fn + "\"")) try { File(File(dir(), id), fn).delete() } catch (_: Throwable) {} }
        return "ok: removed $kind '$name'"
    }

    /** Replaces an item with edited JSON text (validated). */
    @Synchronized fun editItem(id: String, kind: String, oldName: String, text: String): String {
        val n = try { JSONObject(text) } catch (e: Throwable) { return "error: not valid JSON (${e.message})" }
        val name = n.optString("name").trim(); if (!name.matches(Regex("[A-Za-z0-9_\\- ]{1,40}"))) return "error: name must be letters, digits, - _ and space (max 40)"
        if (kind == "elements" && n.optString("svg").isNotEmpty()) { try { com.caverock.androidsvg.SVG.getFromString(Svg.sanitize(n.optString("svg").replace("{c1}", "#fff").replace("{c2}", "#fff").replace("{w}", "100").replace("{h}", "100"))) } catch (e: Throwable) { return "error: svg does not parse (${e.message})" } }
        val p = readPack(id) ?: return "error: pack not found"
        val a = p.optJSONArray(kind) ?: JSONArray(); val out = JSONArray(); var done = false
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("name") == oldName && !done) { out.put(n); done = true } else out.put(o) }
        if (!done) return "error: item not found"
        p.put(kind, out); writePack(id, p); return "ok: saved '$name'"
    }

    /** Adds a user file (sound, image or lottie json) to the user pack as a named item. kind: sound|image|lottie */
    @Synchronized fun registerFile(kind: String, name: String, src: File, role: String = "sfx"): String {
        if (!src.isFile) return "error: file not found"
        val nm = name.trim(); if (!nm.matches(Regex("[A-Za-z0-9_\\- ]{1,40}"))) return "error: name must be letters, digits, - _ and space (max 40)"
        val d = File(dir(), "user").apply { mkdirs() }
        val fn = nm.replace(' ', '_') + "_" + (System.currentTimeMillis() % 10000) + "." + (src.extension.ifEmpty { "bin" }.lowercase().replace(Regex("[^a-z0-9]"), ""))
        src.copyTo(File(d, fn), true)
        return when (kind) {
            "sound" -> register("sounds", JSONObject().put("name", nm).put("file", fn).put("role", role).put("volume", 0.8))
            "image" -> register("elements", JSONObject().put("name", nm).put("image", fn).put("w", 0.3).put("h", 0.3))
            "lottie" -> register("elements", JSONObject().put("name", nm).put("lottie", fn).put("w", 0.4).put("h", 0.4))
            else -> { File(d, fn).delete(); "error: kind must be sound, image or lottie" }
        }
    }

    /** Downloads a pack (json or zip) from an https URL and installs it. */
    fun installUrl(url: String): String {
        if (!url.startsWith("https://")) return "error: only https:// links"
        val tmp = File(Session.app.cacheDir, "pack_url.tmp"); tmp.delete()
        return try {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 30000; c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "ReelCode")
            if (c.responseCode !in 200..299) return "error: http ${c.responseCode}"
            var total = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o -> val buf = ByteArray(65536); while (true) { val r = i.read(buf); if (r < 0) break; total += r; if (total > 100_000_000L) throw RuntimeException("larger than 100 MB"); o.write(buf, 0, r) } } }
            c.disconnect()
            if (total < 10) return "error: empty download"
            val nm = url.substringBefore('?').substringAfterLast('/').ifEmpty { "pack" }
            install(tmp, nm)
        } catch (e: Throwable) { "error: ${e.message}" } finally { tmp.delete() }
    }

    /** Writes a pack as a zip (pack.json + files) to the stream. */
    fun exportPack(id: String, out: java.io.OutputStream): Boolean = try {
        val d = File(dir(), id)
        java.util.zip.ZipOutputStream(out).use { z -> for (f in (d.listFiles() ?: emptyArray())) if (f.isFile) { z.putNextEntry(java.util.zip.ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
        true
    } catch (_: Throwable) { false }

    /** Renders an SVG element to a small bitmap for the browser; null for non-svg items. */
    fun previewBitmap(e: JSONObject): android.graphics.Bitmap? = try {
        val svg = e.optString("svg"); if (svg.isEmpty()) null else {
            val f = File(Session.app.cacheDir, "pv.png")
            Svg.render(svg.replace("{c1}", "#FFFFFF").replace("{c2}", "#FFD60A").replace("{w}", "256").replace("{h}", "256"), f, 256, 0)
            android.graphics.BitmapFactory.decodeFile(f.path)
        }
    } catch (_: Throwable) { null }

    // ---------------------------------------------------------------- creative library (bundled data, written once per version)
    private const val CREATIVE_VERSION = 10
    private var seeded = false
    private fun seedCreative() {
        if (seeded) return
        val d = File(dir(), "creative").apply { mkdirs() }
        val pf = File(d, "pack.json")
        val cur = try { if (pf.exists()) JSONObject(pf.readText()).optInt("version", 0) else 0 } catch (_: Throwable) { 0 }
        if (cur >= CREATIVE_VERSION) { seeded = true; return }
        val am = Session.app.assets
        val out = JSONObject().put("name", "Creative library").put("version", CREATIVE_VERSION)
        for (f in listOf("creative_elements.json", "creative_elements2.json", "creative_elements3.json", "creative_misc.json", "creative_recipes.json")) {
            val j = JSONObject(am.open("packs/$f").bufferedReader().use { it.readText() })
            for (k in j.keys()) { val v = j.get(k); val ex = out.opt(k); if (ex is JSONArray && v is JSONArray) { for (i in 0 until v.length()) ex.put(v.get(i)) } else out.put(k, v) }
        }
        val snd = JSONArray()
        for ((n, role) in SfxSynth.NAMES) { SfxSynth.write(n, File(d, "$n.wav")); snd.put(JSONObject().put("name", n).put("file", "$n.wav").put("role", role).put("volume", 0.7)) }
        out.put("sounds", snd)
        pf.writeText(out.toString()); seeded = true
    }

    fun recipe(name: String): JSONObject? = items("recipes").firstOrNull { it.second.optString("name").equals(name, true) }?.second

    private class Ex(val s: String, val v: Map<String, Double>) {
        var i = 0
        fun ws() { while (i < s.length && s[i] == ' ') i++ }
        fun expr(): Double { var a = term(); while (true) { ws(); if (i < s.length && (s[i] == '+' || s[i] == '-')) { val o = s[i++]; val b = term(); a = if (o == '+') a + b else a - b } else return a } }
        fun term(): Double { var a = atom(); while (true) { ws(); if (i < s.length && (s[i] == '*' || s[i] == '/')) { val o = s[i++]; val b = atom(); a = if (o == '*') a * b else a / b } else return a } }
        fun atom(): Double {
            ws(); if (i >= s.length) throw RuntimeException("bad expression")
            if (s[i] == '(') { i++; val a = expr(); ws(); if (i < s.length && s[i] == ')') i++; return a }
            if (s[i] == '-') { i++; return -atom() }
            val st = i
            if (s[i].isDigit() || s[i] == '.') { while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++; return s.substring(st, i).toDouble() }
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
            val k = s.substring(st, i); return v[k] ?: throw RuntimeException("unknown name '$k'")
        }
    }

    private val NUMKEYS = setOf("start", "dur", "x", "y", "w", "h", "size", "opacity", "rot", "layer", "step", "hold", "yStep", "strokeW", "radius", "transDur", "volume", "kbz0", "kbz1")

    /** Expands a recipe into (tool, args) steps. Placeholders {name}; strings starting with = are arithmetic over the params plus S (short side px), W, H. */
    fun expandRecipe(name: String, given: JSONObject, cw: Int, ch: Int): Pair<String, List<Pair<String, JSONObject>>> {
        val r = recipe(name) ?: return Pair("error: no recipe '$name'. " + describe(), emptyList())
        val params = HashMap<String, String>()
        val def = r.optJSONObject("params") ?: JSONObject()
        for (k in def.keys()) params[k] = def.get(k).toString()
        for (k in given.keys()) { val v = given.get(k); if (k != "name" && v.toString().isNotEmpty()) params[k] = v.toString() }
        val nums = HashMap<String, Double>(); nums["S"] = Math.min(cw, ch).toDouble(); nums["W"] = cw.toDouble(); nums["H"] = ch.toDouble()
        for ((k, v) in params) v.toDoubleOrNull()?.let { nums[k] = it }
        fun sub(t: String): String { var o = t; for ((k, v) in params) o = o.replace("{$k}", v); return o }
        fun conv(key: String, v: Any?): Any? = when (v) {
            is String -> {
                if (v.startsWith("=")) Ex(v.substring(1), nums).expr()
                else { val t = sub(v); if (key in NUMKEYS) (t.toDoubleOrNull() ?: t) else if (key == "verbatim" || key == "dup_ok") t.equals("true", true) else t }
            }
            is JSONArray -> { val a = JSONArray(); for (n in 0 until v.length()) { val e = conv(key, v.get(n)); if (e is String && e.isEmpty()) continue; a.put(e) }; a }
            else -> v
        }
        val steps = ArrayList<Pair<String, JSONObject>>()
        val arr = r.optJSONArray("steps") ?: JSONArray()
        for (n in 0 until arr.length()) {
            val st = arr.getJSONObject(n)
            val cond = st.optString("if"); if (cond.isNotEmpty() && (params[cond] ?: "").isEmpty()) continue
            val tool = st.optString("tool"); val a = JSONObject()
            var skip = false
            for (k in st.keys()) { if (k == "tool" || k == "if") continue
                val c = conv(k, st.get(k))
                if (k == "text" && c is String && c.isEmpty()) { skip = true }
                if (k == "lines" && c is JSONArray && c.length() == 0) skip = true
                if (k == "items" && c is JSONArray && c.length() == 0) skip = true
                a.put(k, c) }
            if (!skip) steps.add(Pair(tool, a))
        }
        return Pair("ok", steps)
    }
}
