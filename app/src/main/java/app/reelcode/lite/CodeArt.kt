package app.reelcode.lite

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Code to element converters. SVG, HTML/CSS (offscreen WebView, CSS animations stepped frame by frame) and animated GIF become a transparent PNG
 * or a PNG frame sequence the timeline plays. Frame-capped for weak phones. Arbitrary JavaScript timelines are NOT stepped (only CSS / Web Animations).
 */
object CodeArt {
    const val MAX_FRAMES = 60
    const val MAX_ANIM_SIDE = 540
    const val MAX_STILL_SIDE = 1600

    class Out(val ok: Boolean, val message: String, val dirRel: String = "", val frames: Int = 0, val fps: Double = 0.0, val w: Int = 0, val h: Int = 0, val still: Boolean = true)

    /** SVG, HTML or GIF path. Writes into the project assets and returns what to place. */
    fun convert(project: Project, code: String, wPx: Int, hPx: Int, animated: Boolean, durSec: Double, fpsIn: Int): Out {
        val t = code.trim()
        if (t.isEmpty()) return Out(false, "error: empty code")
        val stamp = (System.currentTimeMillis() % 1000000).toString()
        val isSvg = t.startsWith("<svg") || (t.startsWith("<?xml") && t.contains("<svg"))
        if (isSvg && !animated) {
            val rel = "assets/code_$stamp.png"; val f = project.resolve(rel) ?: return Out(false, "error: bad path"); f.parentFile?.mkdirs()
            return try {
                val px = Svg.render(t, f, wPx.coerceIn(16, MAX_STILL_SIDE), hPx.coerceIn(16, MAX_STILL_SIDE))
                Out(true, "ok", rel, 1, 0.0, px.substringBefore('x').toInt(), px.substringAfter('x').toInt(), true)
            } catch (e: Throwable) { Out(false, "error: SVG not valid: ${e.message}") }
        }
        val html = if (isSvg) "<html><body style='margin:0;background:transparent'>$t</body></html>" else if (t.contains("<html", true)) t else "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>html,body{margin:0;background:transparent}</style></head><body>$t</body></html>"
        val maxSide = if (animated) MAX_ANIM_SIDE else MAX_STILL_SIDE
        var w = wPx.coerceIn(16, 4000); var h = hPx.coerceIn(16, 4000)
        val sc = Math.min(1.0, maxSide.toDouble() / Math.max(w, h)); w = Math.max(16, (w * sc).toInt()); h = Math.max(16, (h * sc).toInt())
        val fps = fpsIn.coerceIn(4, 12)
        val frames = if (animated) Math.min(MAX_FRAMES, Math.max(2, Math.ceil(durSec.coerceIn(0.3, 8.0) * fps).toInt())) else 1
        val dirRel = "assets/code_$stamp"; val dir = project.resolve(dirRel) ?: return Out(false, "error: bad path"); dir.mkdirs()
        val latch = CountDownLatch(1); var err: String? = null
        Session.main.post {
            try { renderHtml(html, w, h, frames, fps, dir) { e -> err = e; latch.countDown() } } catch (e: Throwable) { err = "WebView failed: ${e.message}"; latch.countDown() }
        }
        if (!latch.await(25 + frames * 2L, TimeUnit.SECONDS)) return Out(false, "error: HTML render timed out")
        err?.let { return Out(false, "error: $it") }
        return Out(true, "ok", dirRel, frames, fps.toDouble(), w, h, frames == 1)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun renderHtml(html: String, w: Int, h: Int, frames: Int, fps: Int, dir: File, done: (String?) -> Unit) {
        val wv = WebView(Session.app)
        wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        wv.setBackgroundColor(0)
        wv.settings.javaScriptEnabled = true
        wv.settings.allowFileAccess = false
        wv.settings.blockNetworkLoads = true
        wv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var i = 0
        fun finish(e: String?) { try { wv.destroy() } catch (_: Throwable) {}; try { bmp.recycle() } catch (_: Throwable) {}; done(e) }
        fun step() {
            try {
                bmp.eraseColor(0)
                wv.draw(Canvas(bmp))
                val name = if (frames == 1) "f0001.png" else String.format(Locale.US, "f%04d.png", i + 1)
                File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                i++
                if (i >= frames) { finish(null); return }
                val ms = (i * 1000.0 / fps).toLong()
                wv.evaluateJavascript("try{document.getAnimations().forEach(function(a){a.pause();a.currentTime=$ms});}catch(e){}", null)
                wv.postDelayed({ step() }, 90)
            } catch (e: Throwable) { finish("frame $i failed: ${e.message}") }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView?, url: String?) {
                v?.evaluateJavascript("try{document.getAnimations().forEach(function(a){a.pause();a.currentTime=0});}catch(e){}", null)
                v?.postDelayed({ step() }, 250)
            }
        }
        wv.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
    }

    /** Animated GIF in the project to a PNG sequence (Movie decoder). APNG/WebP animation is not supported on this path. */
    fun gifToFrames(project: Project, srcRel: String): Out {
        val f = project.resolve(srcRel) ?: return Out(false, "error: bad path")
        if (!f.exists()) return Out(false, "error: file not found")
        val mv = try { f.inputStream().use { Movie.decodeStream(it) } } catch (e: Throwable) { null } ?: return Out(false, "error: this is not a GIF the phone can decode (APNG and animated WebP are not supported here)")
        val dur = Math.max(100, mv.duration()); val nat = Math.max(1, mv.width()); val nh = Math.max(1, mv.height())
        val sc = Math.min(1.0, MAX_ANIM_SIDE.toDouble() / Math.max(nat, nh))
        val w = Math.max(8, (nat * sc).toInt()); val h = Math.max(8, (nh * sc).toInt())
        val frames = Math.min(MAX_FRAMES * 2, Math.max(2, Math.ceil(dur / 100.0).toInt()))
        val dirRel = "assets/gif_" + (System.currentTimeMillis() % 1000000); val dir = project.resolve(dirRel) ?: return Out(false, "error: bad path"); dir.mkdirs()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
        for (i in 0 until frames) {
            bmp.eraseColor(0); mv.setTime((i.toLong() * dur / frames).toInt().coerceIn(0, dur - 1))
            cv.save(); cv.scale(w.toFloat() / nat, h.toFloat() / nh); mv.draw(cv, 0f, 0f); cv.restore()
            File(dir, String.format(Locale.US, "f%04d.png", i + 1)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        bmp.recycle()
        return Out(true, "ok", dirRel, frames, frames * 1000.0 / dur, w, h, false)
    }
}
