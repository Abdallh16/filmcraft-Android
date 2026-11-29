package app.reelcode.lite

import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.SVG
import java.io.File

/** Rasterises agent-written SVG to a transparent PNG once (AndroidSVG, Apache-2.0). */
object Svg {
    /** Returns pixel size actually used as "WxH". wPx/hPx <= 0 means derive from the SVG's own aspect. */
    /** Fixes the usual mistakes models make so the parser does not choke. */
    fun sanitize(src: String): String {
        var t = src.trim().removePrefix("\uFEFF")
        val a = t.indexOf("<svg"); if (a > 0) t = t.substring(a)
        val z = t.lastIndexOf("</svg>"); if (z >= 0) t = t.substring(0, z + 6)
        t = t.replace(Regex("<!DOCTYPE[^>]*>"), "").replace(Regex("<script[\\s\\S]*?</script>"), "")
        t = t.replace("&nbsp;", "&#160;").replace(Regex("&(?!#?[A-Za-z0-9]+;)"), "&amp;")
        val m = Regex("<svg\\b[^>]*>").find(t)
        if (m != null) {
            var tag = m.value
            if (!tag.contains("xmlns=")) tag = tag.replaceFirst("<svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"")
            if (t.contains("xlink:") && !tag.contains("xmlns:xlink")) tag = tag.replaceFirst("<svg", "<svg xmlns:xlink=\"http://www.w3.org/1999/xlink\"")
            t = t.replaceFirst(m.value, tag)
        }
        return t
    }

    fun render(svgText: String, out: File, wPx: Int, hPx: Int): String {
        val clean = sanitize(svgText)
        val svg = try { SVG.getFromString(clean) } catch (e: Throwable) {
            val msg = e.message ?: e.javaClass.simpleName
            val ln = Regex("[Ll]ine[ :]*(\\d+)").find(msg)?.groupValues?.get(1)?.toIntOrNull()
            val lines = clean.split("\n")
            val ctx = if (ln != null && ln in 1..lines.size) " Near: " + lines[ln - 1].trim().take(160) else if (lines.size == 1) " (SVG has one line; first chars: " + clean.take(120) + ")" else ""
            throw RuntimeException("$msg.$ctx Check: balanced tags, quoted attributes, no unescaped & or <, only SVG 1.1 features.")
        }
        var dw = svg.documentWidth
        var dh = svg.documentHeight
        val vb = svg.documentViewBox
        if (vb != null && (dw <= 0f || dh <= 0f)) { dw = vb.width(); dh = vb.height() }
        if (dw <= 0f || dh <= 0f) { dw = 1000f; dh = 1000f }
        if (svg.documentViewBox == null) svg.setDocumentViewBox(0f, 0f, dw, dh)
        val asp = dw / dh
        var w = wPx
        var h = hPx
        if (w <= 0 && h <= 0) { w = 1024; h = (1024 / asp).toInt() }
        else if (h <= 0) h = (w / asp).toInt()
        else if (w <= 0) w = (h * asp).toInt()
        w = w.coerceIn(16, 2048); h = h.coerceIn(16, 2048)
        svg.setDocumentWidth(w.toFloat())
        svg.setDocumentHeight(h.toFloat())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        svg.renderToCanvas(Canvas(bmp))
        out.parentFile?.mkdirs()
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return "${w}x$h"
    }
}
