package app.reelcode.lite

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Human colour system: names (English and Arabic), rgb()/hsl(), hex, plus a palette + HSV picker dialog. */
object Colors {
    val NAMED: List<Triple<String, String, String>> = listOf( // english, arabic, hex
        Triple("white", "أبيض", "#FFFFFF"), Triple("black", "أسود", "#000000"), Triple("red", "أحمر", "#EF4444"), Triple("crimson", "قرمزي", "#B91C1C"),
        Triple("orange", "برتقالي", "#F97316"), Triple("amber", "عنبري", "#F59E0B"), Triple("yellow", "أصفر", "#FACC15"), Triple("lime", "ليموني", "#84CC16"),
        Triple("green", "أخضر", "#22C55E"), Triple("emerald", "زمردي", "#10B981"), Triple("teal", "أخضر مزرق", "#14B8A6"), Triple("cyan", "سماوي", "#06B6D4"),
        Triple("sky", "أزرق سماوي", "#0EA5E9"), Triple("blue", "أزرق", "#3B82F6"), Triple("navy", "كحلي", "#1E3A8A"), Triple("indigo", "نيلي", "#6366F1"),
        Triple("violet", "بنفسجي", "#8B5CF6"), Triple("purple", "أرجواني", "#A855F7"), Triple("magenta", "ماجنتا", "#D946EF"), Triple("pink", "وردي", "#EC4899"),
        Triple("rose", "وردي غامق", "#F43F5E"), Triple("brown", "بني", "#92400E"), Triple("gold", "ذهبي", "#D4AF37"), Triple("silver", "فضي", "#C0C0C0"),
        Triple("gray", "رمادي", "#6B7280"), Triple("grey", "رمادي", "#6B7280"), Triple("darkgray", "رمادي غامق", "#1F2937"), Triple("lightgray", "رمادي فاتح", "#E5E7EB"),
        Triple("cream", "كريمي", "#FFFBEB"), Triple("beige", "بيج", "#F5F5DC"), Triple("mint", "نعناعي", "#A7F3D0"), Triple("coral", "مرجاني", "#FB7185"),
        Triple("olive", "زيتي", "#6B7A1F"), Triple("maroon", "عنابي", "#7F1D1D"), Triple("transparent", "شفاف", "#00000000"), Triple("none", "بدون", "#00000000"))

    /** Accepts #rgb #rrggbb #aarrggbb, names, "name 50%" (alpha), rgb(r,g,b), rgba(r,g,b,a). Returns null when unknown. */
    fun parseOrNull(s0: String?): Int? {
        val s = (s0 ?: "").trim().lowercase()
        if (s.isEmpty()) return null
        try {
            if (s.startsWith("#")) { val h = s.substring(1); if (h.length == 3) return Color.parseColor("#" + h.map { "$it$it" }.joinToString("")); return Color.parseColor(s) }
            Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*(?:,\\s*([0-9.]+))?\\s*\\)").matchEntire(s)?.let { m ->
                val a = ((m.groupValues[4].toDoubleOrNull() ?: 1.0).coerceIn(0.0, 1.0) * 255).toInt()
                return Color.argb(a, m.groupValues[1].toInt().coerceIn(0, 255), m.groupValues[2].toInt().coerceIn(0, 255), m.groupValues[3].toInt().coerceIn(0, 255))
            }
            var name = s.replace("_", "").replace("-", "").replace(" ", ""); var alpha = -1
            Regex("(.*?)(\\d{1,3})%$").matchEntire(name)?.let { name = it.groupValues[1]; alpha = (it.groupValues[2].toInt().coerceIn(0, 100) * 255 / 100) }
            val hit = NAMED.firstOrNull { it.first == name || it.second.replace(" ", "") == name }
            val c = if (hit != null) Color.parseColor(hit.third) else if (Regex("[0-9a-f]{6}").matches(name)) Color.parseColor("#$name") else if (Regex("[0-9a-f]{8}").matches(name)) Color.parseColor("#$name") else return Color.parseColor(s0!!.trim())
            return if (alpha >= 0) Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c)) else c
        } catch (_: Throwable) { return null }
    }
    /** Drop-in for Color.parseColor that understands names. Throws like it on garbage. */
    fun parse(s: String): Int = parseOrNull(s) ?: throw IllegalArgumentException("Unknown color: $s")
    fun hex(c: Int): String = if (Color.alpha(c) == 255) String.format("#%06X", c and 0xFFFFFF) else String.format("#%08X", c)

    fun swatch(ctx: Context, c: Int, dp: Int): View {
        val v = View(ctx); val g = GradientDrawable(); g.setColor(c); g.cornerRadius = dp * 0.3f; g.setStroke(2, 0x55FFFFFF); v.background = g; return v
    }

    /** Palette grid + hue/saturation/brightness sliders + names. onPick gets a #hex string ("" when cleared). */
    fun pick(ctx: Context, title: String, current: String, allowClear: Boolean, onPick: (String) -> Unit) {
        val d = ctx.resources.displayMetrics.density; fun dp(x: Int) = (x * d).toInt()
        var cur = parseOrNull(current) ?: 0xFFFFFFFF.toInt()
        val hsv = FloatArray(3); Color.colorToHSV(cur, hsv)
        val col = LinearLayout(ctx); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(14), dp(8), dp(14), dp(4))
        val prev = TextView(ctx); prev.gravity = Gravity.CENTER; prev.textSize = 14f; prev.setPadding(0, dp(14), 0, dp(14))
        fun refresh() { val g = GradientDrawable(); g.setColor(cur); g.cornerRadius = dp(8).toFloat(); g.setStroke(2, 0x66FFFFFF); prev.background = g
            val lum = (0.299 * Color.red(cur) + 0.587 * Color.green(cur) + 0.114 * Color.blue(cur)); prev.setTextColor(if (lum > 140) Color.BLACK else Color.WHITE); prev.text = hex(cur) }
        refresh(); col.addView(prev, LinearLayout.LayoutParams(-1, -2))
        val grid = GridLayout(ctx); grid.columnCount = 8
        var sbH: SeekBar? = null; var sbS: SeekBar? = null; var sbV: SeekBar? = null
        fun syncBars() { Color.colorToHSV(cur, hsv); sbH?.progress = hsv[0].toInt(); sbS?.progress = (hsv[1] * 100).toInt(); sbV?.progress = (hsv[2] * 100).toInt() }
        val presets = NAMED.filter { it.third.length == 7 && it.first != "grey" }
        for (p in presets) {
            val c = Color.parseColor(p.third); val sw = swatch(ctx, c, dp(36))
            sw.setOnClickListener { cur = c; refresh(); syncBars() }
            val lp = GridLayout.LayoutParams(); lp.width = dp(34); lp.height = dp(34); lp.setMargins(dp(2), dp(2), dp(2), dp(2)); grid.addView(sw, lp)
        }
        col.addView(grid)
        fun bar(label: String, max: Int, init: Int, f: (Int) -> Unit): SeekBar {
            val t = TextView(ctx); t.text = label; t.textSize = 11f; col.addView(t)
            val sb = SeekBar(ctx); sb.max = max; sb.progress = init
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) { f(p); refresh() } }
                override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })
            col.addView(sb); return sb
        }
        val al = Color.alpha(cur)
        sbH = bar("اللون / Hue", 360, hsv[0].toInt()) { hsv[0] = it.toFloat(); cur = Color.HSVToColor(Color.alpha(cur), hsv) }
        sbS = bar("التشبع / Saturation", 100, (hsv[1] * 100).toInt()) { hsv[1] = it / 100f; cur = Color.HSVToColor(Color.alpha(cur), hsv) }
        sbV = bar("السطوع / Brightness", 100, (hsv[2] * 100).toInt()) { hsv[2] = it / 100f; cur = Color.HSVToColor(Color.alpha(cur), hsv) }
        bar("الشفافية / Opacity", 100, al * 100 / 255) { cur = Color.argb(it * 255 / 100, Color.red(cur), Color.green(cur), Color.blue(cur)) }
        val hexEt = EditText(ctx); hexEt.hint = "اسم أو كود: red, أحمر, #FF0000"; hexEt.setSingleLine(true); hexEt.textSize = 13f
        hexEt.setOnEditorActionListener { _, _, _ -> parseOrNull(hexEt.text.toString())?.let { cur = it; refresh(); syncBars() }; false }
        col.addView(hexEt)
        val sv = ScrollView(ctx); sv.addView(col)
        val b = AlertDialog.Builder(ctx).setTitle(title).setView(sv).setPositiveButton("تم") { _, _ ->
            parseOrNull(hexEt.text.toString())?.let { if (hexEt.text.isNotBlank()) cur = it }
            onPick(hex(cur)) }.setNegativeButton("إلغاء", null)
        if (allowClear) b.setNeutralButton("بدون") { _, _ -> onPick("") }
        b.show()
    }
}
