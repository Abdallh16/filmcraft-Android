package app.reelcode.lite

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Free media search + download for the agent. Key-less: Openverse, Wikimedia Commons, Iconify. With keys (typed in Settings): Pexels, Pixabay, Unsplash, Freesound. */
object MediaSearch {
    class Item(val title: String, val urls: List<String>, val creator: String, val license: String, val page: String, val ext: String,
               val w: Int = 0, val h: Int = 0, val dur: Double = 0.0, val after: String = "")

    private const val UA = "ReelCode/0.12 (https://github.com/Abdallh16/filmcraft-Android; Android video editor)"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "application/json")
        for ((k, v) in headers) c.setRequestProperty(k, v)
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        c.disconnect()
        if (code !in 200..299) throw java.io.IOException("HTTP $code ${text.take(160)}")
        return text
    }

    private fun strip(s: String) = s.replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()
    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifEmpty { "media" }
    private fun extOf(url: String, def: String): String {
        val p = url.substringBefore('?').substringAfterLast('/', "")
        val e = p.substringAfterLast('.', "").lowercase()
        return if (e.length in 2..4 && e.all { it.isLetterOrDigit() }) e else def
    }

    // ------------------------------------------------------------ sources
    private fun pexelsImages(key: String, q: String, n: Int, orient: String): List<Item> {
        val o = JSONObject(get("https://api.pexels.com/v1/search?query=${enc(q)}&per_page=$n" + (if (orient.isNotEmpty()) "&orientation=$orient" else ""), mapOf("Authorization" to key)))
        val a = o.optJSONArray("photos") ?: return emptyList()
        return (0 until a.length()).map { val p = a.getJSONObject(it); val s = p.getJSONObject("src")
            Item(p.optString("alt").ifEmpty { "Pexels photo" }, listOf(s.optString("large2x"), s.optString("large")), p.optString("photographer"), "Pexels License (free, attribution optional)", p.optString("url"), "jpg", p.optInt("width"), p.optInt("height")) }
    }
    /** Giphy: short looping clips and stickers as mp4. Key typed in Settings. Terms: show "Powered by GIPHY" credit (written to credits.txt). */
    private fun giphy(key: String, q: String, n: Int, stickers: Boolean): List<Item> {
        val o = JSONObject(get("https://api.giphy.com/v1/" + (if (stickers) "stickers" else "gifs") + "/search?api_key=${enc(key)}&q=${enc(q)}&limit=$n&rating=g", emptyMap()))
        val arr = o.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until arr.length()) {
            val g = arr.getJSONObject(i)
            val v = g.optJSONObject("images")?.optJSONObject("original_mp4") ?: g.optJSONObject("images")?.optJSONObject("fixed_height")
            val u = v?.optString("mp4").orEmpty().ifEmpty { v?.optString("url").orEmpty() }
            if (u.isEmpty()) continue
            out.add(Item(g.optString("title").ifEmpty { "GIPHY clip" }, listOf(u), g.optString("username"), "GIPHY (Powered by GIPHY, see GIPHY terms)", g.optString("url"), "mp4", v?.optString("width")?.toIntOrNull() ?: 0, v?.optString("height")?.toIntOrNull() ?: 0, v?.optString("mp4_size")?.let { 0.0 } ?: 0.0))
        }
        return out
    }

    private fun pexelsVideos(key: String, q: String, n: Int, orient: String): List<Item> {
        val o = JSONObject(get("https://api.pexels.com/videos/search?query=${enc(q)}&per_page=$n" + (if (orient.isNotEmpty()) "&orientation=$orient" else ""), mapOf("Authorization" to key)))
        val a = o.optJSONArray("videos") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until a.length()) {
            val v = a.getJSONObject(i)
            val files = v.optJSONArray("video_files") ?: continue
            var best: JSONObject? = null
            for (k in 0 until files.length()) {
                val f = files.getJSONObject(k)
                if (f.optString("file_type") != "video/mp4") continue
                val w = f.optInt("width")
                val bw = best?.optInt("width") ?: -1
                if (best == null || (w <= 1280 && (bw > 1280 || w > bw)) || (bw > 1280 && w < bw)) best = f
            }
            if (best == null) continue
            out.add(Item("Pexels video " + v.optString("id"), listOf(best.optString("link")), v.optJSONObject("user")?.optString("name") ?: "", "Pexels License (free, attribution optional)", v.optString("url"), "mp4", best.optInt("width"), best.optInt("height"), v.optDouble("duration", 0.0)))
        }
        return out
    }
    private fun pixabayImages(key: String, q: String, n: Int, orient: String): List<Item> {
        val ori = when (orient) { "portrait" -> "&orientation=vertical"; "landscape" -> "&orientation=horizontal"; else -> "" }
        val o = JSONObject(get("https://pixabay.com/api/?key=${enc(key)}&q=${enc(q)}&image_type=photo&safesearch=true&per_page=${Math.max(3, n)}$ori"))
        val a = o.optJSONArray("hits") ?: return emptyList()
        return (0 until Math.min(n, a.length())).map { val p = a.getJSONObject(it)
            Item(p.optString("tags").take(60), listOf(p.optString("largeImageURL"), p.optString("webformatURL")), p.optString("user"), "Pixabay Content License (free, attribution optional)", p.optString("pageURL"), "jpg", p.optInt("imageWidth"), p.optInt("imageHeight")) }
    }
    private fun pixabayVideos(key: String, q: String, n: Int): List<Item> {
        val o = JSONObject(get("https://pixabay.com/api/videos/?key=${enc(key)}&q=${enc(q)}&safesearch=true&per_page=${Math.max(3, n)}"))
        val a = o.optJSONArray("hits") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until Math.min(n, a.length())) {
            val p = a.getJSONObject(i); val vs = p.optJSONObject("videos") ?: continue
            val v = vs.optJSONObject("medium")?.takeIf { it.optString("url").isNotEmpty() } ?: vs.optJSONObject("small") ?: vs.optJSONObject("large") ?: continue
            out.add(Item(p.optString("tags").take(60), listOf(v.optString("url")), p.optString("user"), "Pixabay Content License (free, attribution optional)", p.optString("pageURL"), "mp4", v.optInt("width"), v.optInt("height"), p.optDouble("duration", 0.0)))
        }
        return out
    }
    private fun unsplash(key: String, q: String, n: Int, orient: String): List<Item> {
        val ori = when (orient) { "portrait" -> "&orientation=portrait"; "landscape" -> "&orientation=landscape"; "square" -> "&orientation=squarish"; else -> "" }
        val o = JSONObject(get("https://api.unsplash.com/search/photos?query=${enc(q)}&per_page=$n$ori", mapOf("Authorization" to "Client-ID $key", "Accept-Version" to "v1")))
        val a = o.optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).map { val p = a.getJSONObject(it)
            Item(p.optString("alt_description").ifEmpty { "Unsplash photo" }.take(80), listOf(p.getJSONObject("urls").optString("regular")), p.optJSONObject("user")?.optString("name") ?: "", "Unsplash License (free, credit appreciated)",
                p.optJSONObject("links")?.optString("html") ?: "", "jpg", p.optInt("width"), p.optInt("height"), 0.0, p.optJSONObject("links")?.optString("download_location") ?: "") }
    }
    private fun openverse(kind: String, q: String, n: Int): List<Item> {
        val o = JSONObject(get("https://api.openverse.org/v1/$kind/?q=${enc(q)}&page_size=$n&license_type=commercial&mature=false"))
        val a = o.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i)
            val lic = ("CC " + p.optString("license").uppercase() + " " + p.optString("license_version")).trim()
            val urls = ArrayList<String>()
            if (p.optString("url").isNotEmpty()) urls.add(p.optString("url"))
            if (kind == "images" && p.optString("thumbnail").isNotEmpty()) urls.add(p.optString("thumbnail"))
            if (urls.isEmpty()) continue
            val ext = extOf(urls[0], if (kind == "audio") "mp3" else "jpg")
            out.add(Item(p.optString("title").ifEmpty { "Openverse $kind" }.take(80), urls, p.optString("creator"), lic + " (attribution required)", p.optString("foreign_landing_url"), ext,
                p.optInt("width"), p.optInt("height"), p.optDouble("duration", 0.0) / 1000.0))
        }
        return out
    }
    private fun freesound(key: String, q: String, n: Int): List<Item> {
        val o = JSONObject(get("https://freesound.org/apiv2/search/text/?query=${enc(q)}&page_size=$n&filter=duration:%5B1%20TO%20180%5D&fields=id,name,username,license,previews,duration,url&token=${enc(key)}"))
        val a = o.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i); val pv = p.optJSONObject("previews") ?: continue
            val u = pv.optString("preview-hq-mp3").ifEmpty { pv.optString("preview-lq-mp3") }
            if (u.isEmpty()) continue
            val lic = p.optString("license")
            val licName = when { lic.contains("zero") -> "CC0"; lic.contains("by-nc") -> "CC BY-NC (NOT for commercial use)"; lic.contains("sampling") -> "Sampling+"; else -> "CC BY (attribution required)" }
            out.add(Item(p.optString("name").take(80), listOf(u), p.optString("username"), licName, p.optString("url"), "mp3", 0, 0, p.optDouble("duration", 0.0)))
        }
        return out
    }
    private fun wikimedia(filter: String, q: String, n: Int): List<Item> {
        val gs = enc("$q filetype:$filter")
        val extra = if (filter == "bitmap") "&iiurlwidth=1280" else ""
        val o = JSONObject(get("https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=$gs&gsrnamespace=6&gsrlimit=${n * 2}&prop=imageinfo&iiprop=url%7Cextmetadata%7Cmime%7Csize$extra&format=json"))
        val pages = o.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val rows = ArrayList<JSONObject>()
        for (k in pages.keys()) rows.add(pages.getJSONObject(k))
        rows.sortBy { it.optInt("index", 99) }
        val out = ArrayList<Item>()
        for (p in rows) {
            val ii = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val mime = ii.optString("mime")
            if (filter == "video" && !(mime == "video/webm" || mime == "video/mp4")) continue
            if (filter == "audio" && mime.contains("midi")) continue
            val md = ii.optJSONObject("extmetadata")
            fun mv(k: String) = md?.optJSONObject(k)?.optString("value") ?: ""
            val title = p.optString("title").removePrefix("File:").substringBeforeLast('.')
            val url = if (filter == "bitmap" && ii.optString("thumburl").isNotEmpty()) ii.optString("thumburl") else ii.optString("url")
            val ext = if (filter == "bitmap") (if (mime == "image/png") "png" else "jpg") else extOf(ii.optString("url"), "bin")
            out.add(Item(title.take(80), listOf(url), strip(mv("Artist")).ifEmpty { "unknown" }.take(60), mv("LicenseShortName").ifEmpty { "see page" } + (if (mv("AttributionRequired") == "true") " (attribution required)" else ""),
                ii.optString("descriptionurl"), ext, ii.optInt("width"), ii.optInt("height"), ii.optDouble("duration", 0.0)))
            if (out.size >= n) break
        }
        return out
    }
    private fun iconify(q: String, n: Int, color: String): List<Item> {
        val o = JSONObject(get("https://api.iconify.design/search?query=${enc(q)}&limit=${Math.max(n * 3, 12)}"))
        val ic = o.optJSONArray("icons") ?: return emptyList()
        val cols = o.optJSONObject("collections")
        val out = ArrayList<Item>()
        val seenSets = HashSet<String>()
        // prefer variety: one icon per icon set first
        val order = (0 until ic.length()).map { ic.getString(it) }
        val pick = order.filter { seenSets.add(it.substringBefore(':')) } + order.filter { !seenSets.contains("#" + it) }
        for (full in pick.distinct()) {
            if (out.size >= n) break
            val pre = full.substringBefore(':'); val name = full.substringAfter(':')
            val lic = cols?.optJSONObject(pre)?.optJSONObject("license")?.optString("title") ?: "see set"
            val author = cols?.optJSONObject(pre)?.optJSONObject("author")?.optString("name") ?: pre
            val cq = if (color.isNotEmpty()) "&color=" + enc(if (color.startsWith("#")) color else "#$color") else ""
            out.add(Item("$full", listOf("https://api.iconify.design/$pre/$name.svg?height=256$cq"), author, "$lic (icon set $pre)", "https://icon-sets.iconify.design/$pre/$name/", "svg"))
        }
        return out
    }

    // ---- key-less public-domain / open archives
    private fun archive(kind: String, q: String, n: Int): List<Item> {
        val mt = when (kind) { "video" -> "movies"; "audio" -> "audio"; else -> "image" }
        val qq = "($q) AND mediatype:($mt) AND licenseurl:*"
        val o = JSONObject(get("https://archive.org/advancedsearch.php?q=${enc(qq)}&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=licenseurl&rows=${n * 2}&page=1&output=json&sort%5B%5D=downloads+desc"))
        val docs = o.optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until docs.length()) {
            if (out.size >= n) break
            val d = docs.getJSONObject(i); val id = d.optString("identifier"); if (id.isEmpty()) continue
            val lu = d.optString("licenseurl")
            val lic = when { lu.contains("publicdomain") -> "Public domain / CC0"; lu.contains("creativecommons.org/licenses/by-nc") -> ""; lu.contains("creativecommons.org") -> "CC " + lu.substringAfter("/licenses/").substringBefore("/").uppercase() + " (attribution required)"; else -> "" }
            if (lic.isEmpty()) continue
            val md = try { JSONObject(get("https://archive.org/metadata/$id")) } catch (_: Throwable) { continue }
            val files = md.optJSONArray("files") ?: continue
            var best: JSONObject? = null; var bestSize = 0L
            for (k in 0 until files.length()) {
                val f = files.getJSONObject(k); val nm = f.optString("name").lowercase(); val sz = f.optString("size").toLongOrNull() ?: 0L
                val ok = when (kind) { "video" -> nm.endsWith(".mp4") && sz in 200_000..60_000_000; "audio" -> nm.endsWith(".mp3") && sz in 20_000..30_000_000; else -> (nm.endsWith(".jpg") || nm.endsWith(".jpeg") || nm.endsWith(".png")) && sz in 30_000..12_000_000 && !nm.contains("thumb") && !nm.startsWith("__ia") }
                if (ok && sz > bestSize && (kind != "video" || sz <= 40_000_000 || best == null)) { best = f; bestSize = sz }
            }
            val b = best ?: continue
            val ext = b.optString("name").substringAfterLast('.', "bin").lowercase().let { if (it == "jpeg") "jpg" else it }
            out.add(Item(d.optString("title").take(80).ifEmpty { id }, listOf("https://archive.org/download/$id/" + enc(b.optString("name")).replace("+", "%20")), d.optString("creator").take(60).ifEmpty { "unknown" }, lic, "https://archive.org/details/$id", ext))
        }
        return out
    }
    private fun nasa(q: String, n: Int): List<Item> {
        val o = JSONObject(get("https://images-api.nasa.gov/search?q=${enc(q)}&media_type=image&page_size=${n * 2}"))
        val items = o.optJSONObject("collection")?.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until items.length()) {
            if (out.size >= n) break
            val it0 = items.getJSONObject(i); val d = it0.optJSONArray("data")?.optJSONObject(0) ?: continue
            val href = it0.optJSONArray("links")?.optJSONObject(0)?.optString("href") ?: continue
            val big = href.replace("~thumb.", "~medium.")
            out.add(Item(d.optString("title").take(80), listOf(big, href), d.optString("photographer").ifEmpty { d.optString("center").ifEmpty { "NASA" } }.take(60), "NASA media (public domain, credit NASA)", "https://images.nasa.gov/details/" + enc(d.optString("nasa_id")), "jpg"))
        }
        return out
    }
    private fun loc(q: String, n: Int): List<Item> {
        val o = JSONObject(get("https://www.loc.gov/photos/?q=${enc(q)}&fo=json&c=${n * 2}&fa=online-format:image"))
        val res = o.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until res.length()) {
            if (out.size >= n) break
            val r = res.getJSONObject(i); val imgs = r.optJSONArray("image_url") ?: continue
            if (imgs.length() == 0) continue
            val urls = ArrayList<String>(); for (k in imgs.length() - 1 downTo 0) { val u = imgs.optString(k); if (u.startsWith("http") || u.startsWith("//")) urls.add(if (u.startsWith("//")) "https:$u" else u) }
            if (urls.isEmpty()) continue
            out.add(Item(r.optString("title").take(80), urls.take(3), "Library of Congress", "Library of Congress (no known restrictions in most items; see page for rights)", r.optString("url").ifEmpty { r.optString("id") }, extOf(urls[0], "jpg")))
        }
        return out
    }

    /** Vision gate: the app looks at each downloaded image and drops it when it clearly does not fit the video's topic. True = keep, false = discard. Skips silently when vision is off or fails. */
    fun visionOk(prefs: Prefs, f: File, topic: String): Boolean {
        try {
            if (!prefs.visionOn) return true
            val base = if (prefs.visionBase.isNotEmpty()) prefs.visionBase else prefs.baseUrl
            val key = if (prefs.visionKey.isNotEmpty()) prefs.visionKey else prefs.apiKey
            if (key.isEmpty() || base.isEmpty()) return true
            val op = android.graphics.BitmapFactory.Options(); op.inSampleSize = 4
            val bm = android.graphics.BitmapFactory.decodeFile(f.absolutePath, op) ?: return true
            val sc = Math.min(1.0, 448.0 / Math.max(bm.width, bm.height))
            val sm = if (sc < 1.0) android.graphics.Bitmap.createScaledBitmap(bm, Math.max(1, (bm.width * sc).toInt()), Math.max(1, (bm.height * sc).toInt()), true) else bm
            val bo = java.io.ByteArrayOutputStream(); sm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 62, bo)
            if (sm !== bm) bm.recycle(); sm.recycle()
            val b64 = android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)
            val content = JSONArray()
            content.put(JSONObject().put("type", "text").put("text", "This image was downloaded for a video about: $topic. Look at the image. Answer ON if it clearly fits that topic or is a plausible illustration for it, OFF if it is unrelated (wrong subject, wrong place, random person, unrelated object). One word only."))
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
            val body = JSONObject().put("model", if (prefs.visionModel.isNotEmpty()) prefs.visionModel else "nvidia/nemotron-3.5-super-vl-120b-a12b").put("max_tokens", 10).put("temperature", 0.0)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            val (code, text) = Http.request("$base/chat/completions", key, body.toString(), 45000)
            if (code !in 200..299) return true
            val r = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim().uppercase()
            return !r.startsWith("OFF")
        } catch (_: Throwable) { return true }
    }

    /** Shrinks a big saved photo (max side px) so the weak phone keeps memory and preview speed. Returns true when rewritten. */
    fun shrink(f: File, maxSide: Int = 1600): Boolean {
        try {
            val op = android.graphics.BitmapFactory.Options(); op.inJustDecodeBounds = true; android.graphics.BitmapFactory.decodeFile(f.absolutePath, op)
            val big = Math.max(op.outWidth, op.outHeight); if (big <= maxSide || op.outWidth <= 0) return false
            val o2 = android.graphics.BitmapFactory.Options(); o2.inSampleSize = Math.max(1, big / (maxSide * 2))
            val bm = android.graphics.BitmapFactory.decodeFile(f.absolutePath, o2) ?: return false
            val sc = maxSide.toDouble() / Math.max(bm.width, bm.height)
            val out = if (sc < 1.0) android.graphics.Bitmap.createScaledBitmap(bm, Math.max(1, (bm.width * sc).toInt()), Math.max(1, (bm.height * sc).toInt()), true) else bm
            val png = f.name.lowercase().endsWith(".png")
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.outputStream().use { out.compress(if (png) android.graphics.Bitmap.CompressFormat.PNG else android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
            if (out !== bm) bm.recycle(); out.recycle()
            if (tmp.length() > 0) { f.delete(); tmp.renameTo(f); return true }
        } catch (_: Throwable) {}
        return false
    }

    // ------------------------------------------------------------ entry point
    /** type: image|video|audio|icon|vector. source: auto or one of pexels, pixabay, unsplash, openverse, wikimedia, archive, nasa, loc, freesound, iconify. */
    fun run(project: Project, prefs: Prefs, type: String, query: String, source: String, countIn: Int, downloadIn: Int, orient: String, color: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "error: query is empty"
        val count = countIn.coerceIn(1, 8)
        val dl = downloadIn.coerceIn(0, count)
        val t = type.lowercase()
        val pex = prefs.keyOf("pexels"); val pix = prefs.keyOf("pixabay"); val uns = prefs.keyOf("unsplash"); val fre = prefs.keyOf("freesound"); val gip = prefs.keyOf("giphy")
        val order: List<String> = when (t) {
            "image", "photo" -> if (source != "auto") listOf(source) else listOfNotNull(if (pex.isNotEmpty()) "pexels" else null, if (uns.isNotEmpty()) "unsplash" else null, if (pix.isNotEmpty()) "pixabay" else null, "openverse", "wikimedia", "archive", "loc", "nasa")
            "video" -> if (source != "auto") listOf(source) else listOfNotNull(if (pex.isNotEmpty()) "pexels" else null, if (pix.isNotEmpty()) "pixabay" else null, "wikimedia", "archive", if (gip.isNotEmpty()) "giphy" else null)
            "audio", "music", "sfx", "sound" -> if (source != "auto") listOf(source) else listOfNotNull(if (fre.isNotEmpty()) "freesound" else null, "openverse", "wikimedia", "archive")
            "icon" -> listOf("iconify")
            "vector", "svg", "illustration" -> listOf("wikimedia")
            "sticker", "gif" -> listOf("giphy")
            else -> return "error: type must be image, video, audio, icon or vector"
        }
        val kind = when (t) { "photo" -> "image"; "music", "sfx", "sound" -> "audio"; "svg", "illustration" -> "vector"; "gif" -> "sticker"; else -> t }
        val notes = ArrayList<String>()
        // library first: reuse what an earlier project already fetched for this topic instead of downloading again
        var dlLeft = dl; val reusedIds = HashSet<String>(); val reuseSb = StringBuilder()
        if (dl > 0 && kind in listOf("image", "video", "audio")) {
            for (e in MediaLib.find(kind, q, dl)) {
                val rel = MediaLib.copyInto(project, e) ?: continue
                reusedIds.add(e.optString("id")); dlLeft--
                reuseSb.append("REUSED from the library (no download): ${MediaLib.describe(e)}\n    SAVED as $rel\n")
                if (dlLeft <= 0) break
            }
            if (reusedIds.isNotEmpty() && dlLeft <= 0) return reuseSb.toString() + "These files already existed from an earlier search for this topic, so nothing was downloaded again. If a file is wrong for this video, call reject_media on it and search again.\n" + mediaHint(kind)
        }
        for (src in order) {
            val items: List<Item> = try {
                when (src) {
                    "pexels" -> { if (pex.isEmpty()) { notes.add("pexels needs its API key (Settings)"); continue }; if (kind == "video") pexelsVideos(pex, q, count, orient) else if (kind == "image") pexelsImages(pex, q, count, orient) else { notes.add("pexels has no $kind"); continue } }
                    "pixabay" -> { if (pix.isEmpty()) { notes.add("pixabay needs its API key (Settings)"); continue }; if (kind == "video") pixabayVideos(pix, q, count) else if (kind == "image") pixabayImages(pix, q, count, orient) else { notes.add("pixabay has no $kind here"); continue } }
                    "unsplash" -> { if (uns.isEmpty()) { notes.add("unsplash needs its Access Key (Settings)"); continue }; if (kind == "image") unsplash(uns, q, count, orient) else { notes.add("unsplash has only images"); continue } }
                    "freesound" -> { if (fre.isEmpty()) { notes.add("freesound needs its API key (Settings)"); continue }; if (kind == "audio") freesound(fre, q, count) else { notes.add("freesound has only audio"); continue } }
                    "giphy" -> { if (gip.isEmpty()) { notes.add("giphy needs its API key (Settings)"); continue }; if (kind == "video") giphy(gip, q, count, false) else if (kind == "sticker") giphy(gip, q, count, true) else { notes.add("giphy gives video/sticker clips only"); continue } }
                    "openverse" -> if (kind == "image") openverse("images", q, count) else if (kind == "audio") openverse("audio", q, count) else { notes.add("openverse has no $kind"); continue }
                    "wikimedia" -> wikimedia(when (kind) { "image" -> "bitmap"; "video" -> "video"; "audio" -> "audio"; else -> "drawing" }, q, count)
                    "archive" -> if (kind == "image" || kind == "video" || kind == "audio") archive(kind, q, count) else { notes.add("archive has no $kind"); continue }
                    "nasa" -> if (kind == "image") nasa(q, count) else { notes.add("nasa has only images"); continue }
                    "loc" -> if (kind == "image") loc(q, count) else { notes.add("loc has only images"); continue }
                    "iconify" -> iconify(q, count, color)
                    else -> { notes.add("unknown source $src"); continue }
                }
            } catch (e: Throwable) { notes.add("$src failed: ${e.message?.take(120)}"); emptyList() }
            if (items.isEmpty()) { notes.add("$src: no results"); continue }
            val rr = report(project, prefs, kind, src, items, dlLeft, notes, q, reusedIds)
            return if (reuseSb.isNotEmpty()) reuseSb.toString() + rr else rr
        }
        return "error: nothing found for '$q' ($kind). " + notes.joinToString("; ") + ". Try other words (English works best) or another source."
    }

    private fun mediaHint(kind: String) = when (kind) {
        "image" -> "Use add_clip(track:\"image\", src:<saved path>)."
        "video" -> "Use add_clip(track:\"video\", src:<saved path>, dur, in)."
        else -> "Use add_clip(track:\"audio\", src:<saved path>, role:\"music\", volume:0.5, fadeIn:1, fadeOut:2, duck:0.25)."
    }

    private val STOP = setOf("the", "and", "for", "with", "from", "that", "this", "old", "new", "photo", "image", "picture", "file", "jpg", "jpeg", "png", "svg", "historic", "map")
    private fun stem(w: String) = if (w.length > 4 && w.endsWith("s")) w.dropLast(1) else w
    /** 0..1: share of the query's meaningful words that appear in the title. 1.0 when the query is not plain English (cannot judge). */
    fun relevance(query: String, title: String): Double {
        if (query.any { it.code > 127 }) return 1.0
        val q = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 && it !in STOP }.map { stem(it) }
        if (q.isEmpty()) return 1.0
        val t = title.lowercase().split(Regex("[^a-z0-9]+")).map { stem(it) }.toSet()
        if (t.isEmpty() || title.any { it.code > 127 }) return 1.0
        return q.count { w -> w in t || t.any { x -> x.length > 3 && w.length > 3 && (x.startsWith(w) || w.startsWith(x)) } }.toDouble() / q.size
    }

    fun report(project: Project, prefs: Prefs, kind: String, src: String, items: List<Item>, dl: Int, notes: List<String>, query: String = "", skipIds: Set<String> = emptySet()): String {
        val sb = StringBuilder("source $src, ${items.size} results" + (if (notes.isNotEmpty()) " (" + notes.joinToString("; ") + ")" else "") + "\n")
        var saved = 0
        val credits = File(project.dir, "assets/credits.txt")
        for ((i, it) in items.withIndex()) {
            val line = "[${i + 1}] \"${it.title}\" by ${it.creator}, ${it.license}" + (if (it.w > 0) ", ${it.w}x${it.h}" else "") + (if (it.dur > 0) ", ${"%.1f".format(it.dur)}s" else "")
            if (Safety.unsafe(it.title)) { sb.append("[${i + 1}] REJECTED by the content filter (sensitive title), not downloaded. Choose another result.\n"); continue }
            val opaqueTitle = it.title.matches(Regex("(?i)^(pexels video \\d+|pexels photo|unsplash photo|giphy clip|openverse (images?|audio))$"))
            if ((kind == "image" || kind == "video") && !opaqueTitle && relevance(query, it.title) == 0.0) { sb.append("$line\n    REJECTED (title shares no word with '${query}', not downloaded)\n"); continue }
            val known = it.urls.firstNotNullOfOrNull { u -> if (u.isEmpty()) null else MediaLib.byUrl(u) }
            if (known != null && known.optString("id") in skipIds) continue
            if (known != null && saved < dl && kind in listOf("image", "video", "audio")) {
                val rel = MediaLib.copyInto(project, known)
                if (rel != null) { saved++; sb.append("$line\n    REUSED from the library (already downloaded earlier), SAVED as $rel  page: ${it.page}\n"); continue }
            }
            if (saved < dl) {
                val base = "${if (src == "iconify") "icon" else kind}_${slug(it.title)}_${(System.currentTimeMillis() % 10000)}"
                var okPath: String? = null
                var err = ""
                for (u in it.urls) {
                    if (u.isEmpty()) continue
                    val rel = "assets/$base.${it.ext}"
                    val f = project.resolve(rel) ?: continue
                    val r = try { Http.download(u, f, if (kind == "video" || kind == "sticker") 80_000_000L else 30_000_000L) } catch (e: Throwable) { "error: ${e.message}" }
                    if (r.startsWith("ok")) { okPath = rel; break } else err = r
                }
                if (okPath != null) {
                    saved++
                    var extra = ""
                    try {
                        val f = project.resolve(okPath)!!
                        if (kind == "image" && !visionOk(prefs, f, query)) { f.delete(); saved--; sb.append("$line\n    REJECTED by the visual check (the app looked at it and it is off-topic for '${query}'), deleted\n"); continue }
                        if (kind == "image" || kind == "video" || kind == "audio" || kind == "sticker") {
                            if (kind == "image") shrink(f)
                            val mi = Media.info(f)
                            if (mi.optString("kind") == "unknown") { f.delete(); sb.append("$line  -> download was not a usable file, skipped\n"); saved--; continue }
                            extra = " (" + (if (mi.optInt("width") > 0) "${mi.optInt("width")}x${mi.optInt("height")} " else "") + (if (mi.optDouble("duration", 0.0) > 0) "${"%.1f".format(mi.optDouble("duration"))}s " else "") + (if (mi.optBoolean("hasAudio", false) && kind == "video") "has sound" else "") + ")"
                        }
                        credits.parentFile?.mkdirs()
                        credits.appendText("$okPath | ${it.title} | ${it.creator} | ${it.license} | ${it.page}\n")
                        if (kind == "image" || kind == "video" || kind == "audio") MediaLib.record(f, kind, it.urls.firstOrNull { u -> u.isNotEmpty() } ?: "", it.title, it.creator, it.license, it.page, query.ifEmpty { it.title }, it.w, it.h, it.dur)
                        val pub = PublicCopy.copy(f, kind)
                        if (pub != null) { File(project.dir, "assets/paths.txt").appendText("$okPath | $pub\n"); extra += "\n    PUBLIC COPY (user can open it in his Files or Gallery app): $pub" }
                    } catch (_: Throwable) {}
                    if (it.after.isNotEmpty()) try { /* Unsplash asks apps to ping download_location */ val k = ""; get(it.after, mapOf("Authorization" to "Client-ID " + (Session.prefs.keyOf("unsplash")))) } catch (_: Throwable) {}
                    sb.append("$line\n    SAVED as $okPath$extra  page: ${it.page}\n")
                } else sb.append("$line  -> download failed ($err)\n")
            } else sb.append("$line  url: ${it.urls.firstOrNull()}\n")
        }
        sb.append(when (kind) {
            "image" -> "Use add_clip(track:\"image\", src:<saved path>) (fit cover or contain). Credits are in assets/credits.txt; mention CC BY credit in the final video or reply when licence says attribution required."
            "video" -> "Use add_clip(track:\"video\", src:<saved path>, dur, in). Trim with dur/in."
            "audio" -> "Use add_clip(track:\"audio\", src:<saved path>, role:\"music\", volume:0.5, fadeIn:1, fadeOut:2, duck:0.25). If the licence says NC, do not use for commercial content."
            else -> "Use add_svg(src:<saved path>, name, w, x, y, start, dur) to place it; icons are monochrome unless the set is multi-colour."
        })
        return sb.toString()
    }
}

/** Copies fetched media into a folder the user can open in the phone's file manager / gallery: Pictures|Movies|Music/ReelCode/Fetched. */
object PublicCopy {
    fun folderFor(kind: String): Pair<String, String> = when (kind) {
        "video", "sticker" -> android.os.Environment.DIRECTORY_MOVIES to "Movies/ReelCode/Fetched"
        "audio" -> android.os.Environment.DIRECTORY_MUSIC to "Music/ReelCode/Fetched"
        else -> android.os.Environment.DIRECTORY_PICTURES to "Pictures/ReelCode/Fetched"
    }
    fun remove(pub: String) { try { if (pub.startsWith("Pictures/") || pub.startsWith("Movies/") || pub.startsWith("Music/")) File(android.os.Environment.getExternalStorageDirectory(), pub).delete() } catch (_: Throwable) {} }
    /** Returns the human path (e.g. "Pictures/ReelCode/Fetched/photo.jpg") or null when the copy failed. */
    fun copy(src: File, kind: String): String? {
        return null // since v0.17.0 fetched media stays private inside the app; nothing is copied to the gallery or file manager
        @Suppress("UNREACHABLE_CODE")
        val ctx = Session.app
        val (dirName, rel) = folderFor(kind)
        try {
            val dir = File(android.os.Environment.getExternalStoragePublicDirectory(dirName), "ReelCode/Fetched")
            val ok = android.os.Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT >= 29
            if (ok && (dir.exists() || dir.mkdirs())) {
                val dst = File(dir, src.name); src.copyTo(dst, true)
                try { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), null, null) } catch (_: Throwable) {}
                return "$rel/${src.name}"
            }
        } catch (_: Throwable) {}
        if (android.os.Build.VERSION.SDK_INT >= 29) try {
            val col = when (kind) { "video", "sticker" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI; "audio" -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI; else -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI }
            val cv = android.content.ContentValues(); cv.put("_display_name", src.name); cv.put("relative_path", rel)
            val uri = ctx.contentResolver.insert(col, cv)
            if (uri != null) { ctx.contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }; return "$rel/${src.name}" }
        } catch (_: Throwable) {}
        try { val d = File(ctx.getExternalFilesDir(null), "Fetched").apply { mkdirs() }; src.copyTo(File(d, src.name), true); return "Android/data/${ctx.packageName}/files/Fetched/${src.name}" } catch (_: Throwable) {}
        return null
    }
}


/** Content-safety gate for fetched media: sensitive titles/categories are rejected before download, and old public copies are removed. */
object Safety {
    private val BAD = Regex("(?i)(\\bnude|\\bnudes\\b|nudity|naked|topless|bare[- ]?breast|breasts?\\b|nipple|erotic|porn|sexual|\\bsex\\b|sexy|lingerie|underwear|bikini|swimsuit|undress|striptease|fetish|genital|vagina|penis|buttocks|bather|bathers|odalisque|naturist|nudist|aphrodite|venus\\b|\\bakt\\b|desnud|\u0639\u0627\u0631\u064a|\u0639\u0627\u0631\u064a\u0629|\u0639\u0631\u0627\u0629|\u0625\u0628\u0627\u062d\u064a|\u062c\u0646\u0633\u064a|\u0645\u0644\u0627\u0628\u0633 \u0633\u0628\u0627\u062d\u0629)")
    fun unsafe(vararg texts: String?): Boolean = texts.any { !it.isNullOrBlank() && BAD.containsMatchIn(it) }

    /** Removes copies earlier versions put in the gallery/file manager (Pictures|Movies|Music/ReelCode/Fetched). Own files only; never throws. */
    fun cleanupPublic(ctx: android.content.Context) {
        Thread {
            try {
                for (dirName in listOf(android.os.Environment.DIRECTORY_PICTURES, android.os.Environment.DIRECTORY_MOVIES, android.os.Environment.DIRECTORY_MUSIC)) {
                    try { File(android.os.Environment.getExternalStoragePublicDirectory(dirName), "ReelCode/Fetched").deleteRecursively() } catch (_: Throwable) {}
                }
                if (android.os.Build.VERSION.SDK_INT >= 29) for (col in listOf(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)) {
                    try { ctx.contentResolver.delete(col, "relative_path LIKE ?", arrayOf("%ReelCode/Fetched%")) } catch (_: Throwable) {}
                }
                try { File(ctx.getExternalFilesDir(null), "Fetched").deleteRecursively() } catch (_: Throwable) {}
                DebugLog.log("safety: removed old public copies of fetched media")
            } catch (_: Throwable) {}
        }.start()
    }
}
