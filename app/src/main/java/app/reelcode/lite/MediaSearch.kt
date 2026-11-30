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

    // ------------------------------------------------------------ entry point
    /** type: image|video|audio|icon|vector. source: auto or one of pexels, pixabay, unsplash, openverse, wikimedia, freesound, iconify. */
    fun run(project: Project, prefs: Prefs, type: String, query: String, source: String, countIn: Int, downloadIn: Int, orient: String, color: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "error: query is empty"
        val count = countIn.coerceIn(1, 8)
        val dl = downloadIn.coerceIn(0, count)
        val t = type.lowercase()
        val pex = prefs.keyOf("pexels"); val pix = prefs.keyOf("pixabay"); val uns = prefs.keyOf("unsplash"); val fre = prefs.keyOf("freesound"); val gip = prefs.keyOf("giphy")
        val order: List<String> = when (t) {
            "image", "photo" -> if (source != "auto") listOf(source) else listOfNotNull(if (pex.isNotEmpty()) "pexels" else null, if (uns.isNotEmpty()) "unsplash" else null, if (pix.isNotEmpty()) "pixabay" else null, "openverse", "wikimedia")
            "video" -> if (source != "auto") listOf(source) else listOfNotNull(if (pex.isNotEmpty()) "pexels" else null, if (pix.isNotEmpty()) "pixabay" else null, "wikimedia", if (gip.isNotEmpty()) "giphy" else null)
            "audio", "music", "sfx", "sound" -> if (source != "auto") listOf(source) else listOfNotNull(if (fre.isNotEmpty()) "freesound" else null, "openverse", "wikimedia")
            "icon" -> listOf("iconify")
            "vector", "svg", "illustration" -> listOf("wikimedia")
            "sticker", "gif" -> listOf("giphy")
            else -> return "error: type must be image, video, audio, icon or vector"
        }
        val kind = when (t) { "photo" -> "image"; "music", "sfx", "sound" -> "audio"; "svg", "illustration" -> "vector"; "gif" -> "sticker"; else -> t }
        val notes = ArrayList<String>()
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
                    "iconify" -> iconify(q, count, color)
                    else -> { notes.add("unknown source $src"); continue }
                }
            } catch (e: Throwable) { notes.add("$src failed: ${e.message?.take(120)}"); emptyList() }
            if (items.isEmpty()) { notes.add("$src: no results"); continue }
            return report(project, kind, src, items, dl, notes)
        }
        return "error: nothing found for '$q' ($kind). " + notes.joinToString("; ") + ". Try other words (English works best) or another source."
    }

    fun report(project: Project, kind: String, src: String, items: List<Item>, dl: Int, notes: List<String>): String {
        val sb = StringBuilder("source $src, ${items.size} results" + (if (notes.isNotEmpty()) " (" + notes.joinToString("; ") + ")" else "") + "\n")
        var saved = 0
        val credits = File(project.dir, "assets/credits.txt")
        for ((i, it) in items.withIndex()) {
            val line = "[${i + 1}] \"${it.title}\" by ${it.creator}, ${it.license}" + (if (it.w > 0) ", ${it.w}x${it.h}" else "") + (if (it.dur > 0) ", ${"%.1f".format(it.dur)}s" else "")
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
                        if (kind == "image" || kind == "video" || kind == "audio" || kind == "sticker") {
                            val mi = Media.info(f)
                            if (mi.optString("kind") == "unknown") { f.delete(); sb.append("$line  -> download was not a usable file, skipped\n"); saved--; continue }
                            extra = " (" + (if (mi.optInt("width") > 0) "${mi.optInt("width")}x${mi.optInt("height")} " else "") + (if (mi.optDouble("duration", 0.0) > 0) "${"%.1f".format(mi.optDouble("duration"))}s " else "") + (if (mi.optBoolean("hasAudio", false) && kind == "video") "has sound" else "") + ")"
                        }
                        credits.parentFile?.mkdirs()
                        credits.appendText("$okPath | ${it.title} | ${it.creator} | ${it.license} | ${it.page}\n")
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
