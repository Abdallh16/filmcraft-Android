package app.reelcode.lite

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Variety engine: remembers the composition of every rendered video (globally and per project) and the user's rating of it,
 * so the next video cannot silently repeat the last one. Liked patterns may come back, disliked ones are banned.
 *
 * Storage (new files only, nothing existing is rewritten):
 *  - files/render_history.json      last 80 renders, every project
 *  - files/projects/<id>/variety.json  last 40 renders of that project
 *  - files/projects/<id>/last_render.json  id of the newest render, so the UI can rate it
 */
object Variety {
    private const val GCAP = 80
    private const val PCAP = 40
    const val SIMILAR = 0.68
    private const val LIKED_LIMIT = 0.86
    private const val PLAN_SIMILAR = 0.72

    private val STOP = setOf("the", "a", "an", "of", "and", "or", "in", "on", "at", "to", "with", "for", "is", "are", "was", "were", "it", "its", "this", "that", "then", "one", "two", "his", "her", "their", "from", "by", "as", "into", "over", "after", "before", "في", "من", "على", "الى", "إلى", "عن", "مع", "هو", "هي", "ده", "دي", "اللي", "ثم", "و")

    private fun gfile(ctx: Context) = File(ctx.filesDir, "render_history.json")
    private fun pfile(dir: File) = File(dir, "variety.json")

    private fun arr(f: File): JSONArray = try { if (f.exists()) JSONArray(f.readText()) else JSONArray() } catch (_: Throwable) { JSONArray() }
    private fun put(f: File, a: JSONArray) { try { f.writeText(a.toString()) } catch (_: Throwable) {} }

    private fun objs(f: File): MutableList<JSONObject> {
        val a = arr(f); val out = ArrayList<JSONObject>()
        for (i in 0 until a.length()) try { out.add(a.getJSONObject(i)) } catch (_: Throwable) {}
        return out
    }

    fun global(ctx: Context): MutableList<JSONObject> = objs(gfile(ctx))
    fun project(dir: File): MutableList<JSONObject> = objs(pfile(dir))

    /** All renders, newest first, project copy first (they share ids). */
    fun history(ctx: Context, dir: File?): List<JSONObject> {
        val seen = HashSet<String>(); val out = ArrayList<JSONObject>()
        val all = ArrayList<JSONObject>()
        if (dir != null) all.addAll(project(dir))
        all.addAll(global(ctx))
        for (o in all) { val id = o.optString("id"); if (id.isNotEmpty() && !seen.add(id)) continue; out.add(o) }
        return out.sortedByDescending { it.optLong("t", 0L) }
    }

    private fun set(o: JSONObject, k: String): Set<String> {
        val a = o.optJSONArray(k) ?: return emptySet()
        val out = HashSet<String>()
        for (i in 0 until a.length()) { val s = a.optString(i); if (s.isNotEmpty()) out.add(s) }
        return out
    }

    private fun strSet(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 && it !in STOP }.toSet()

    /** What a video is made of: elements, transitions, motion, backdrops, music, text count, length. */
    fun composition(root: JSONObject, plan: JSONObject?): JSONObject {
        val els = LinkedHashSet<String>(); val trans = LinkedHashSet<String>(); val motion = LinkedHashSet<String>(); val bgs = LinkedHashSet<String>(); val photos = LinkedHashSet<String>()
        var texts = 0; var dur = 0.0; var music = ""; var musicQ = ""
        val re = Regex("^assets/svg_(.*)_\\d+\\.png$")
        val tr = root.optJSONArray("tracks") ?: JSONArray()
        for (i in 0 until tr.length()) {
            val t = tr.getJSONObject(i); val cs = t.optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j); val k = clipKind(t, c)
                dur = Math.max(dur, c.optDouble("start", 0.0) + c.optDouble("dur", 0.0))
                if (k == "text") { texts++; continue }
                if (k == "audio") {
                    if (c.optString("role", "music") == "music") { val n = c.optString("src").substringAfterLast('/'); if (n.isNotEmpty()) music = n }
                    continue
                }
                val m = re.find(c.optString("src"))
                if (m != null) {
                    val nm = m.groupValues[1].replace('_', '-').lowercase()
                    els.add(nm)
                    if (nm.startsWith("sc-") || nm.startsWith("bg-")) bgs.add(nm)
                } else {
                    val pn = c.optString("src").substringAfterLast('/')
                    if (pn.isNotEmpty() && (pn.endsWith(".jpg") || pn.endsWith(".jpeg") || pn.endsWith(".png") || pn.endsWith(".webp") || pn.endsWith(".mp4"))) photos.add(pn)
                    if (c.optDouble("w", 1.0) >= 0.9) bgs.add("photo")
                }
                val tx = c.optString("trans"); if (tx.isNotEmpty() && tx != "none") trans.add(tx)
                val an = c.optString("anim"); if (an.isNotEmpty() && an != "none") motion.add("anim-" + an)
                val k0 = c.optDouble("kbz0", 1.0); val k1 = c.optDouble("kbz1", 1.0)
                if (k0 != k1) motion.add(if (k1 > k0) "zoom-in" else "zoom-out")
                if (c.has("kf")) motion.add("keyframes")
            }
        }
        val sc = plan?.optJSONArray("scenes")
        if (sc != null) for (i in 0 until sc.length()) { val s = sc.getJSONObject(i).optString("sound"); if (s.isNotEmpty()) musicQ = s }
        return JSONObject().put("elements", JSONArray(els.toList())).put("transitions", JSONArray(trans.toList()))
            .put("motion", JSONArray(motion.toList())).put("backdrops", JSONArray(bgs.toList())).put("photos", JSONArray(photos.toList()))
            .put("music", music).put("musicQuery", musicQ).put("texts", texts).put("dur", Math.round(dur * 10) / 10.0)
    }

    private fun jac(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        return inter.toDouble() / (a.size + b.size - inter)
    }

    /** 0..1: how much two videos are made of the same things. */
    fun similarity(a: JSONObject, b: JSONObject): Double {
        var s = 0.34 * jac(set(a, "elements"), set(b, "elements"))
        s += 0.08 * jac(set(a, "photos"), set(b, "photos"))
        s += 0.26 * jac(set(a, "transitions"), set(b, "transitions"))
        s += 0.12 * jac(set(a, "motion"), set(b, "motion"))
        val ma = a.optString("music"); val mb = b.optString("music")
        s += 0.12 * (if (ma.isNotEmpty() && ma == mb) 1.0 else 0.0)
        val va = a.optString("variant"); val vb = b.optString("variant")
        s += 0.08 * (if (va.isNotEmpty() && va == vb) 1.0 else 0.0)
        return s
    }

    private fun shared(a: JSONObject, b: JSONObject, k: String, max: Int = 6): String {
        val common = set(a, k).filter { it in set(b, k) }
        return if (common.isEmpty()) "" else common.take(max).joinToString(", ")
    }

    private fun overlapText(a: JSONObject, b: JSONObject): String {
        val parts = ArrayList<String>()
        shared(a, b, "elements").let { if (it.isNotEmpty()) parts.add("elements: $it") }
        shared(a, b, "photos").let { if (it.isNotEmpty()) parts.add("same photos: $it") }
        shared(a, b, "transitions").let { if (it.isNotEmpty()) parts.add("transitions: $it") }
        shared(a, b, "motion").let { if (it.isNotEmpty()) parts.add("motion: $it") }
        if (a.optString("music").isNotEmpty() && a.optString("music") == b.optString("music")) parts.add("music: ${a.optString("music")}")
        if (a.optString("variant").isNotEmpty() && a.optString("variant") == b.optString("variant")) parts.add("variant: ${a.optString("variant")}")
        return if (parts.isEmpty()) "the same overall shape" else parts.joinToString("; ")
    }

    /** "" when the timeline is different enough, otherwise a REJECTED text the model must act on. */
    fun check(ctx: Context, dir: File, style: String, comp: JSONObject): String {
        val hits = ArrayList<String>()
        for (r in history(ctx, dir).take(24)) {
            if (style.isNotEmpty() && r.optString("style").isNotEmpty() && r.optString("style") != style) continue
            val rating = r.optInt("rating", 0)
            val liked = rating >= 4
            val picked = (direction(dir)?.optString("key") ?: "").let { it.startsWith("liked:") && it.substringAfter(':') == r.optString("id") }
            val s = similarity(comp, r)
            if (picked) continue
            if (s >= (if (liked) LIKED_LIMIT else SIMILAR)) {
                val tag = when {
                    liked -> ", you rated it $rating/5 (a liked look, but do not copy it shot for shot)"
                    rating in 1..2 -> ", you rated it $rating/5 (he did not like it: do not repeat it)"
                    else -> ""
                }
                hits.add("${r.optString("style")}/${r.optString("variant")} ${r.optString("date")}$tag: ${(s * 100).toInt()}% the same; repeated ${overlapText(comp, r)}")
            }
        }
        if (hits.isEmpty()) return ""
        return "REJECTED: TOO SIMILAR TO A PREVIOUS RENDER (his exact complaint: it made the same video again, but worse).\n- " +
            hits.take(3).joinToString("\n- ") +
            "\nChange it before you continue: use the variant the DICE gives you, a different backdrop family, at least half the elements different, a different transition set, a different music track and a different camera pattern. Then call check_variety again."
    }

    // ------------------------------------------------------------------ plans
    fun planSig(plan: JSONObject): String {
        val sb = StringBuilder()
        val sc = plan.optJSONArray("scenes") ?: return ""
        for (i in 0 until sc.length()) {
            val o = sc.getJSONObject(i)
            sb.append(o.optString("idea")).append(' ').append(o.optString("query")).append(' ')
                .append(o.optString("visual")).append(' ').append(o.optString("text")).append(' ')
        }
        return strSet(sb.toString()).sorted().joinToString(" ").take(3000)
    }

    fun planSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return jac(a.split(' ').toSet(), b.split(' ').toSet())
    }

    /** "" when this storyboard is different enough from the earlier ones of the same style. */
    fun checkPlan(ctx: Context, dir: File, style: String, plan: JSONObject): String {
        val sig = planSig(plan)
        if (sig.isEmpty()) return ""
        var worst = 0.0; var worstRec: JSONObject? = null
        for (r in history(ctx, dir).take(24)) {
            if (style.isNotEmpty() && r.optString("style").isNotEmpty() && r.optString("style") != style) continue
            if (r.optInt("rating", 0) >= 4) continue
            val s = planSimilarity(sig, r.optString("planSig"))
            if (s > worst) { worst = s; worstRec = r }
        }
        if (worst < PLAN_SIMILAR) return ""
        val r = worstRec
        return "REJECTED: THIS STORYBOARD REPEATS A PREVIOUS RENDER (${(worst * 100).toInt()}% of the same beats, images and words as ${r?.optString("style")}/${r?.optString("variant")} on ${r?.optString("date")}).\n" +
            "Write a different storyboard: different variant (see the DICE), a different opening beat, a different order of ideas, different scene visuals and different search words. Same topic is fine; the same film is not."
    }

    // ------------------------------------------------------------------ dice
    private val PATTERNS = listOf(
        "open WIDE on an establishing shot, then get tighter every scene",
        "alternate the subject LEFT and RIGHT on every scene",
        "start CLOSE on one detail, then pull back to the wide view",
        "centre the subject and push the supporting props to the edges",
        "one big shape in front and two small details behind it, every scene",
        "build each scene on a diagonal: subject bottom-left, action top-right",
        "start with an object in the foreground, then move it aside to reveal the scene")

    private val CAMERAS = listOf(
        "push in on odd scenes, pull out on even scenes",
        "slow pan left to right across the whole video",
        "hold static with one drifting element, then a slow push on the last two scenes",
        "ken-burns on every photo, a small zoom-out on every text scene",
        "quick push on each cut, then a slow drift",
        "alternate a tight frame and a wide frame on every cut")

    private val MUSICMOD = listOf("slower than last time", "solo instrument only", "lower register", "no drums at all", "sparse and quiet", "a different instrument family than last time", "one sustained note under the whole video")

    private val POOLS = mapOf(
        "darkpsych" to listOf("ds-", "dp-", "sc-", "bg-dp-"),
        "documentary" to listOf("dc-", "paper-", "sc-", "mt-"),
        "drama" to listOf("dr-", "sc-", "st-"),
        "stickman" to listOf("stk-", "st-", "sc-", "ic-"),
        "religious" to listOf("rl-", "rel-", "sc-", "bg-rel-", "bg-islamic-"),
        "flat2d" to listOf("fl-", "sc-", "bg-flat-"),
        "kinetic" to listOf("kin-", "bg-kin-"),
        "anime" to listOf("an-", "bg-anime-"),
        "montage" to listOf("mt-", "dc-"),
        "explainer" to listOf("hd-", "bg-graph", "bg-notebook"),
        "whiteboard" to listOf("wb-", "bg-whiteboard"))

    /** Concrete directives for this video, chosen to differ from the last two of the same style. */
    fun dice(ctx: Context, dir: File, style: String, seed: Long): JSONObject {
        val h = history(ctx, dir).filter { style.isEmpty() || it.optString("style") == style }
        val usedVars = h.take(2).map { it.optString("variant") }.filter { it.isNotEmpty() }
        val usedEls = HashSet<String>(); h.take(2).forEach { usedEls.addAll(set(it, "elements")) }
        val usedTrans = HashSet<String>(); h.take(1).forEach { usedTrans.addAll(set(it, "transitions")) }
        val usedMusic = h.take(1).map { it.optString("music") }.filter { it.isNotEmpty() }.toSet()
        val vs = Styles.variants(style)
        val vpool = vs.filter { it.id !in usedVars }.ifEmpty { vs }
        val v = if (vpool.isEmpty()) null else vpool[Math.floorMod(seed.toInt(), vpool.size)]
        val pool = ArrayList<String>()
        for (pre in (POOLS[style] ?: emptyList())) pool.addAll(Registry.names(pre))
        val wild = ArrayList<String>()
        if (pool.isNotEmpty()) {
            val cand = pool.filter { it !in usedEls && !it.startsWith("bg-") }
            var i = Math.floorMod((seed / 13).toInt(), Math.max(1, cand.size))
            var guard = 0
            while (wild.size < 3 && cand.isNotEmpty() && guard < 40) {
                val nm = cand[Math.floorMod(i + guard * 7, cand.size)]
                if (nm !in wild) wild.add(nm)
                guard++
            }
        }
        val st = Styles.byId(style)
        val trans = if (st == null) emptyList() else st.trans.filter { it !in usedTrans }.ifEmpty { st.trans }
        val tpick = if (trans.isEmpty()) emptyList() else listOf(trans[Math.floorMod((seed / 5).toInt(), trans.size)], trans[Math.floorMod((seed / 5).toInt() + 1, trans.size)]).distinct()
        return JSONObject()
            .put("variant", v?.id ?: "").put("variantLabel", v?.label ?: "").put("variantDir", v?.dir ?: "")
            .put("pattern", PATTERNS[Math.floorMod((seed / 3).toInt(), PATTERNS.size)])
            .put("camera", CAMERAS[Math.floorMod((seed / 11).toInt(), CAMERAS.size)])
            .put("transitions", JSONArray(tpick))
            .put("wildcards", JSONArray(wild))
            .put("musicMod", MUSICMOD[Math.floorMod((seed / 17).toInt(), MUSICMOD.size)])
            .put("avoidMusic", JSONArray(usedMusic.toList()))
    }

    /** The variety block injected into the planning prompt. */
    fun brief(ctx: Context, dir: File, style: String, seed: Long): String {
        val h = history(ctx, dir)
        val same = h.filter { style.isEmpty() || it.optString("style") == style }.take(3)
        val d = dice(ctx, dir, style, seed)
        val sb = StringBuilder()
        sb.append("\n\nVARIETY CONTRACT (binding: the user's complaint is that identical input produced the same video again, worse; the judge now REJECTS repeats):\n")
        if (d.optString("variantDir").isNotEmpty()) sb.append("VARIANT FOR THIS VIDEO: '").append(d.optString("variant")).append("' (").append(d.optString("variantLabel")).append("). ").append(d.optString("variantDir")).append("\n")
        sb.append("COMPOSITION: ").append(d.optString("pattern")).append(".\n")
        sb.append("CAMERA: ").append(d.optString("camera")).append(".\n")
        val tr = d.optJSONArray("transitions")
        if (tr != null && tr.length() > 0) sb.append("TRANSITIONS: use ").append((0 until tr.length()).joinToString(", ") { tr.optString(it) }).append(" (not the ones you used last time).\n")
        val wc = d.optJSONArray("wildcards")
        if (wc != null && wc.length() > 0) sb.append("WILDCARDS (put at least two of these in the video): ").append((0 until wc.length()).joinToString(", ") { wc.optString(it) }).append(".\n")
        val avoidMusic = d.optJSONArray("avoidMusic")
        sb.append("MUSIC: ").append(d.optString("musicMod")).append("; ask the sound director again and pick a DIFFERENT track than last time")
        if (avoidMusic != null && avoidMusic.length() > 0) sb.append(" (do NOT use ").append((0 until avoidMusic.length()).joinToString(", ") { avoidMusic.optString(it) }).append(")")
        sb.append(".\n")
        val lastPhotos = h.firstOrNull()?.let { set(it, "photos") } ?: emptySet()
        if (lastPhotos.isNotEmpty()) sb.append("PHOTOS: do not reuse these files from last time: ").append(lastPhotos.take(8).joinToString(", ")).append("; search different subjects/words.\n")
        if (same.isEmpty()) sb.append("No earlier render recorded for this style: set the standard now.\n")
        else {
            sb.append("LAST RENDERS OF THIS STYLE (do not repeat these):\n")
            for (r in same) {
                val rate = when { r.optInt("rating", 0) >= 4 -> " rated ${r.optInt("rating")}/5 LIKED"; r.optInt("rating", 0) in 1..2 -> " rated ${r.optInt("rating")}/5 DISLIKED"; else -> "" }
                val sc = r.optJSONObject("score")
                sb.append("- ").append(r.optString("date")).append(' ').append(r.optString("variant")).append(": backdrops ")
                    .append(set(r, "backdrops").take(4).joinToString("|")).append("; elements ").append(set(r, "elements").take(9).joinToString(", "))
                    .append("; transitions ").append(set(r, "transitions").take(5).joinToString(", "))
                    .append(if (r.optString("music").isNotEmpty()) "; music " + r.optString("music") else "")
                    .append(if (sc != null) "; scored ${"%.1f".format(sc.optDouble("total", 0.0))}/10" else "").append(rate).append("\n")
            }
            val disliked = h.filter { it.optInt("rating", 0) in 1..2 }.take(2)
            if (disliked.isNotEmpty()) sb.append("BANNED (he disliked these): ").append(disliked.joinToString("; ") { it.optString("variant") + " " + set(it, "elements").take(5).joinToString(",") }).append("\n")
            val liked = h.filter { it.optInt("rating", 0) >= 4 }.take(2)
            if (liked.isNotEmpty()) sb.append("KEEP WHAT HE LIKED (mood and quality, not a copy): ").append(liked.joinToString("; ") { it.optString("variant") + ": " + set(it, "elements").take(5).joinToString(",") }).append("\n")
            val weakest = h.firstOrNull()?.optJSONObject("score")?.let { s ->
                listOf("richness", "variety", "relevance", "motion", "captions").minByOrNull { s.optDouble(it, 10.0) }?.let { "$it (${"%.1f".format(s.optDouble(it, 0.0))}/10)" }
            }
            if (weakest != null) sb.append("FIX THE WEAKEST DIMENSION of the last render: ").append(weakest).append(".\n")
        }
        return sb.toString()
    }

    /** Injected every turn once a style is chosen. */
    fun promptText(ctx: Context, dir: File): String = try {
        val style = Styles.currentId(dir)
        val seed = try {
            val f = File(dir, "variety_seed.txt")
            if (f.exists()) f.readText().trim().toLongOrNull() ?: newSeed(dir) else newSeed(dir)
        } catch (_: Throwable) { System.nanoTime() }
        brief(ctx, dir, style, seed)
    } catch (_: Throwable) { "" }

    // ------------------------------------------------------------------ recording and rating
    fun newSeed(dir: File): Long {
        val s = System.nanoTime() xor (System.currentTimeMillis() shl 3)
        try { File(dir, "variety_seed.txt").writeText(s.toString()) } catch (_: Throwable) {}
        return s
    }

    private fun dateStr(): String = try { SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date()) } catch (_: Throwable) { "" }

    /** Saves the composition of a finished render (called after a successful export). Returns the record id. */
    fun record(ctx: Context, dir: File, root: JSONObject, plan: JSONObject?, note: String): String {
        val comp = composition(root, plan)
        val vs = try { val f = File(dir, "video_style.json"); if (f.exists()) JSONObject(f.readText()) else JSONObject() } catch (_: Throwable) { JSONObject() }
        val det = try { Judge.score(root, plan) } catch (_: Throwable) { JSONObject() }
        val fin = try { Judge.blend(det, Judge.vision) } catch (_: Throwable) { det }
        val id = "r" + System.currentTimeMillis().toString(36)
        val rec = JSONObject()
            .put("id", id).put("t", System.currentTimeMillis()).put("date", dateStr()).put("proj", dir.name)
            .put("style", vs.optString("id")).put("variant", vs.optString("variant"))
            .put("palette", vs.optJSONArray("palette") ?: JSONArray())
            .put("elements", comp.optJSONArray("elements")).put("transitions", comp.optJSONArray("transitions"))
            .put("motion", comp.optJSONArray("motion")).put("backdrops", comp.optJSONArray("backdrops")).put("photos", comp.optJSONArray("photos"))
            .put("music", comp.optString("music")).put("musicQuery", comp.optString("musicQuery"))
            .put("scenes", plan?.optJSONArray("scenes")?.length() ?: 0).put("dur", comp.optDouble("dur"))
            .put("planSig", if (plan == null) "" else planSig(plan))
            .put("score", fin).put("rating", 0).put("note", note.take(160))
        for ((f, cap) in listOf(gfile(ctx) to GCAP, pfile(dir) to PCAP)) {
            val a = arr(f); a.put(rec)
            val keep = ArrayList<JSONObject>()
            for (i in 0 until a.length()) try { keep.add(a.getJSONObject(i)) } catch (_: Throwable) {}
            val n = JSONArray(); keep.takeLast(cap).forEach { n.put(it) }; put(f, n)
        }
        try { File(dir, "last_render.json").writeText(JSONObject().put("id", id).put("t", System.currentTimeMillis()).put("style", vs.optString("id")).put("variant", vs.optString("variant")).toString()) } catch (_: Throwable) {}
        Judge.vision = null
        clearDirection(dir)
        try { File(dir, "variety_seed.txt").delete() } catch (_: Throwable) {}
        return id
    }

    fun rate(ctx: Context, dir: File, id: String, stars: Int) {
        if (id.isEmpty()) return
        for (f in listOf(gfile(ctx), pfile(dir))) {
            val a = arr(f); var changed = false
            for (i in 0 until a.length()) { val o = a.optJSONObject(i) ?: continue; if (o.optString("id") == id) { o.put("rating", stars); changed = true } }
            if (changed) put(f, a)
        }
    }

    /** The newest render of this project, for the rating dialog. */
    fun lastRender(dir: File): JSONObject? = try {
        val f = File(dir, "last_render.json")
        if (!f.exists()) null else JSONObject(f.readText())
    } catch (_: Throwable) { null }

    // ------------------------------------------------------------------ user direction (asked before planning)
    private fun dfile(dir: File) = File(dir, "direction.json")

    fun direction(dir: File): JSONObject? = try { val f = dfile(dir); if (f.exists()) JSONObject(f.readText()) else null } catch (_: Throwable) { null }
    fun clearDirection(dir: File) { try { dfile(dir).delete() } catch (_: Throwable) {} }

    /** True when there is a database to draw on and he has not picked a direction for this video yet. */
    fun needsDirection(ctx: Context, dir: File): Boolean {
        if (history(ctx, dir).isEmpty()) return false
        return direction(dir) == null
    }

    /** He said "just do it": do not block planning on the question. */
    fun bypass(dir: File): Boolean = try {
        val f = File(dir.parentFile, "usertext.txt")
        if (!f.exists()) false else {
            val last = f.readLines().lastOrNull { it.isNotBlank() } ?: ""
            Regex("(?i)(من غير أسئلة|من غير سؤال|على طول|اختار انت|اختار أنت|انزل|يلا ابدأ|just pick|no questions|you decide|don't ask)").containsMatchIn(last)
        }
    } catch (_: Throwable) { false }

    /** 2-3 concrete options: a formula he rated high, something new, or let the agent decide. */
    fun suggestions(ctx: Context, dir: File, style: String, seed: Long): JSONArray {
        val out = JSONArray()
        val liked = history(ctx, dir).filter { it.optInt("rating", 0) >= 4 }.take(2)
        for (r in liked) {
            val els = set(r, "elements").take(6).joinToString(", ")
            out.put(JSONObject().put("key", "liked:" + r.optString("id"))
                .put("ar", "نفس الفورمولا اللي عجبتك (" + r.optString("variant") + ")")
                .put("en", "The formula you liked: " + r.optString("style") + "/" + r.optString("variant"))
                .put("detail", "elements " + els + (if (r.optString("music").isNotEmpty()) "; music " + r.optString("music") else "")))
        }
        val d = dice(ctx, dir, style, seed)
        out.put(JSONObject().put("key", "new")
            .put("ar", "حاجة جديدة خالص (" + (if (d.optString("variantLabel").isEmpty()) "شكل مختلف" else d.optString("variantLabel")) + ")")
            .put("en", "Something new: " + d.optString("variantLabel") + " - " + d.optString("pattern"))
            .put("detail", d.optString("variantDir") + " | " + d.optString("camera")))
        out.put(JSONObject().put("key", "auto")
            .put("ar", "خلي الوكيل يختار")
            .put("en", "Let the agent decide (it follows the variety dice)")
            .put("detail", d.optString("variantDir")))
        return out
    }

    fun saveDirection(dir: File, key: String, text: String) {
        try { dfile(dir).writeText(JSONObject().put("key", key).put("text", text.take(300)).put("t", System.currentTimeMillis()).toString()) } catch (_: Throwable) {}
    }

    fun directionText(dir: File): String {
        val d = direction(dir) ?: return ""
        val key = d.optString("key")
        val what = when {
            key.startsWith("liked:") -> "he picked the formula he already rated high (record ${key.substringAfter(':')}): keep that variant, its mood and its music family, but make it richer and fix the weakest dimension. Repeating that record is allowed this time."
            key == "new" -> "he asked for something NEW: follow the dice strictly and reuse nothing from the last render."
            else -> "he let you decide: follow the dice and the variety contract."
        }
        return "\nUSER DIRECTION for this video (he chose it in the app): " + what + (if (d.optString("text").isNotEmpty()) " Note: " + d.optString("text") else "") + "\n"
    }
}
