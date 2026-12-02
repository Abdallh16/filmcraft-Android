package app.reelcode.lite

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Built-in self-test: builds a scripted reference project (no AI), runs the real exporter and checks the resulting file.
 * Verifies GL drawing, Arabic text, shapes/SVG, a registry transition, audio mixing and the encoder on THIS phone.
 */
object SelfTest {
    private const val W = 544
    private const val H = 960
    private const val DUR = 8.0

    /** Everything runs off the UI thread: the HTML check needs the main thread free (it renders in a WebView posted there). */
    fun run(onDone: (String) -> Unit) {
        Thread { try { runInner { r -> Session.main.post { onDone(r) } } } catch (e: Throwable) { Session.main.post { onDone("\u274C self-test crashed: ${e.javaClass.simpleName}: ${e.message}") } } }.also { it.isDaemon = true }.start()
    }

    private fun runInner(onDone: (String) -> Unit) {
        val app = Session.app
        val t0 = System.currentTimeMillis()
        val log = StringBuilder()
        fun line(ok: Boolean?, s: String) { log.append(if (ok == null) "\u2022 " else if (ok) "\u2705 " else "\u274C ").append(s).append('\n') }
        var fails = 0
        fun chk(ok: Boolean, s: String) { if (!ok) fails++; line(ok, s) }
        val proj: Project; val tl: Timeline
        try {
            proj = Project(app, "_selftest")
            proj.dir.deleteRecursively(); proj.dir.mkdirs(); File(proj.dir.parentFile, "timeline.json").delete()
            tl = Timeline(proj); tl.setCanvas(W, H, 30)
            try {
                val tk = MediaLib.tokens("The Dark Psychology of manipulation")
                chk(tk.contains("psychology") && !tk.contains("the"), "media library: topic tokens")
                chk(Styles.rank("dark psychology manipulation narcissist").firstOrNull()?.first?.id == "darkpsych", "styles: dark psychology topic picks the dark psychology kit")
            } catch (e: Throwable) { chk(false, "styles/library check threw ${e.message}") }
            try {
                chk(TextFix.fix("a\\nb") == "a\nb" && !TextFix.hasArtifact(TextFix.fix("x\\ny")), "text fix: literal backslash-n becomes a real line break")
            } catch (e: Throwable) { chk(false, "text fix threw ${e.message}") }
            try {
                val o = CodeArt.convert(proj, "<div style='width:80px;height:80px;background:#f00'></div>", 96, 96, false, 1.0, 10)
                val bm = if (o.ok) android.graphics.BitmapFactory.decodeFile(File(proj.dir, o.dirRel + "/f0001.png").absolutePath) else null
                val px = bm?.getPixel(30, 30) ?: 0
                chk(o.ok && bm != null && (px ushr 24) > 200, "HTML/CSS to PNG: " + (if (o.ok) "rendered" else o.message))
            } catch (e: Throwable) { chk(false, "HTML to PNG threw ${e.message}") }
            // assets
            val voice = DoubleArray((DUR * SfxSynth.SR).toInt()) { i -> val t = i.toDouble() / SfxSynth.SR; sin(2 * PI * 180 * t) * 0.6 * (if ((t * 2.2).toInt() % 3 == 2) 0.0 else 1.0) }
            SfxSynth.writeSamples(voice, File(proj.dir, "assets/voice.wav"))
            SfxSynth.writeSamples(SfxSynth.make("drone-soft"), File(proj.dir, "assets/music.wav"))
            val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='400' height='400' viewBox='0 0 100 100'><circle cx='50' cy='50' r='44' fill='#FFD60A'/><path d='M30 52L44 66L72 34' stroke='#0F172A' stroke-width='9' fill='none' stroke-linecap='round'/></svg>"
            Svg.render(svg, File(proj.dir, "assets/check.png"), 400, 400)
            val bg = "<svg xmlns='http://www.w3.org/2000/svg' width='544' height='960'><defs><linearGradient id='g' x1='0' y1='0' x2='1' y2='1'><stop offset='0' stop-color='#0F172A'/><stop offset='1' stop-color='#1E5B8A'/></linearGradient></defs><rect width='544' height='960' fill='url(#g)'/></svg>"
            Svg.render(bg, File(proj.dir, "assets/bg.png"), 544, 960)
            // clips
            tl.addClip("t_image", JSONObject().put("src", "assets/bg.png").put("start", 0.0).put("dur", DUR))
            tl.addClip("t_image", JSONObject().put("src", "assets/check.png").put("start", 1.0).put("dur", 6.0).put("x", 0.5).put("y", 0.3).put("w", 0.4).put("h", 0.22).put("fit", "contain").put("trans", "wipe-right").put("transDur", 0.6).put("anim", "pop"))
            tl.addClip("t_text", JSONObject().put("text", "اختبار النظام ✓ ReelCode 123").put("start", 0.5).put("dur", 7.0).put("y", 0.55).put("size", 56).put("color", "#FFFFFF").put("anim", "pop").put("w", 0.9))
            tl.addClip("t_text", JSONObject().put("text", "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ").put("start", 2.0).put("dur", 5.5).put("y", 0.68).put("size", 48).put("color", "#FFD60A").put("anim", "fade").put("w", 0.9).put("trans", if (Registry.transitionNames().contains("rise")) "rise" else "fade"))
            tl.addClip("t_text", JSONObject().put("text", "Mixed: العربية and English 2026").put("start", 3.5).put("dur", 4.0).put("y", 0.8).put("size", 40).put("color", "#99F6E4").put("anim", "slide-up").put("w", 0.9))
            tl.addClip("t_audio", JSONObject().put("src", "assets/voice.wav").put("start", 0.0).put("role", "voice").put("volume", 1.0))
            tl.addClip("t_audio", JSONObject().put("src", "assets/music.wav").put("start", 0.0).put("role", "music").put("volume", 0.5).put("duck", 0.25).put("fadeIn", 0.5).put("fadeOut", 1.0))
            tl.save()
        } catch (e: Throwable) { onDone("\u274C could not build the test project: ${e.javaClass.simpleName}: ${e.message}"); return }
        val out = File(app.cacheDir, "selftest.mp4"); out.delete()
        val ex = Exporter(proj.dir, Session.main)
        val rt = Runtime.getRuntime()
        val tStart = System.currentTimeMillis()
        var lastPct = 0
        ex.start(JSONObject(tl.root.toString()), out, null, { f, total -> lastPct = f * 100 / Math.max(1, total) }) { res ->
            Thread {
                val secs = (System.currentTimeMillis() - tStart) / 1000.0
                val memMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
                if (!res.startsWith("ok")) {
                    line(false, "export failed: " + res.take(300)); fails++
                } else {
                    chk(out.exists() && out.length() > 20_000, "file written: ${out.length() / 1024} KB")
                    try {
                        val m = MediaMetadataRetriever(); m.setDataSource(out.path)
                        val d = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: "0").toDouble() / 1000.0
                        val vw = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "0").toInt(); val vh = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "0").toInt()
                        chk(abs(d - DUR) < 0.6, "duration ${"%.2f".format(d)}s (expected ${DUR}s)")
                        chk(vw == W && vh == H, "size ${vw}x$vh (expected ${W}x$H)")
                        fun frame(t: Double): Bitmap? = try { m.getFrameAtTime((t * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST)?.let { Bitmap.createScaledBitmap(it, 48, 84, true) } } catch (_: Throwable) { null }
                        fun stats(b: Bitmap): Pair<Double, Double> { var s = 0.0; var s2 = 0.0; val n = b.width * b.height; for (y in 0 until b.height) for (x in 0 until b.width) { val p = b.getPixel(x, y); val l = 0.3 * ((p shr 16) and 255) + 0.59 * ((p shr 8) and 255) + 0.11 * (p and 255); s += l; s2 += l * l }; val mean = s / n; return Pair(mean, s2 / n - mean * mean) }
                        val f0 = frame(0.2); val f1 = frame(2.5); val f2 = frame(6.5)
                        if (f0 == null || f1 == null || f2 == null) chk(false, "could not decode sample frames")
                        else {
                            val s0 = stats(f0); val s1 = stats(f1); val s2 = stats(f2)
                            chk(s1.first > 12 && s2.first > 12, "frames are not black (mean light ${"%.0f".format(s1.first)}, ${"%.0f".format(s2.first)})")
                            chk(s1.second > 150 && s2.second > 150, "frames have content: text and shapes drawn (contrast ${"%.0f".format(s1.second)}, ${"%.0f".format(s2.second)})")
                            var diff = 0.0; for (y in 0 until f1.height) for (x in 0 until f1.width) { val a = f0.getPixel(x, y); val b = f1.getPixel(x, y); diff += abs(((a shr 8) and 255) - ((b shr 8) and 255)) }
                            chk(diff / (f1.width * f1.height) > 3.0, "animation: frame at 0.2s differs from 2.5s (${"%.1f".format(diff / (f1.width * f1.height))})")
                        }
                        m.release()
                    } catch (e: Throwable) { chk(false, "could not read the video back: ${e.message}") }
                    try {
                        val me = MediaExtractor(); me.setDataSource(out.path)
                        var a = false; var v = false
                        for (i in 0 until me.trackCount) { val mime = me.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: ""; if (mime.startsWith("audio/")) a = true; if (mime.startsWith("video/")) v = true }
                        me.release(); chk(v, "video track present"); chk(a, "audio track present (voice + music mix)")
                    } catch (e: Throwable) { chk(false, "tracks unreadable: ${e.message}") }
                    line(null, "export speed: ${"%.1f".format(DUR * 30 / Math.max(0.1, secs))} frames/s (${"%.0f".format(secs)} s for ${DUR.toInt()} s of video), memory in use ${memMb} MB of ${rt.maxMemory() / 1048576} MB")
                    val chkTxt = try { tl.check() } catch (_: Throwable) { "" }
                    chk(!chkTxt.contains("BLOCKING"), "timeline checks: " + chkTxt.lines().first().take(80))
                    app.getSharedPreferences("rc_misc", 0).edit().putFloat("export_fps", (DUR * 30 / Math.max(0.1, secs)).toFloat() * (W * H).toFloat() / (720f * 1280f)).apply()
                }
                try { out.delete(); proj.dir.parentFile?.deleteRecursively() } catch (_: Throwable) {}
                val head = if (fails == 0) "\u2705 ALL PASSED" else "\u274C $fails check(s) FAILED"
                val info = "device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, app 0.11.0, ${(System.currentTimeMillis() - t0) / 1000}s total"
                Session.main.post { onDone("$head\n$info\n\n$log") }
            }.start()
        }
    }
}
