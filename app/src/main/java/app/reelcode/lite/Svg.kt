package app.reelcode.lite

import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.SVG
import java.io.File

/** Rasterises agent-written SVG to a transparent PNG once (AndroidSVG, Apache-2.0). */
object Svg {
    /** Returns pixel size actually used as "WxH". wPx/hPx <= 0 means derive from the SVG's own aspect. */
    fun render(svgText: String, out: File, wPx: Int, hPx: Int): String {
        val svg = SVG.getFromString(svgText)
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
