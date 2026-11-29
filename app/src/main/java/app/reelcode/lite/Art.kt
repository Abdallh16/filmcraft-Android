package app.reelcode.lite

import java.util.Locale
import java.util.Random

/** Seeded background art and per-project style identities, so videos do not all look alike. Pure code, no assets. */
object Art {
    class Pal(val name: String, val bg1: String, val bg2: String, val accent: String, val accent2: String, val text: String, val mood: String)
    val palettes = listOf(
        Pal("midnight-cyan", "#0B1220", "#16233F", "#22D3EE", "#A78BFA", "#F8FAFC", "tech, calm"),
        Pal("sunset-coral", "#2B0F2E", "#7A1F4B", "#FF7A59", "#FFD166", "#FFF7ED", "warm, emotional"),
        Pal("forest-mint", "#0B2A22", "#14532D", "#34D399", "#FDE68A", "#ECFDF5", "nature, calm"),
        Pal("royal-gold", "#12091F", "#2E1065", "#FBBF24", "#F472B6", "#FEFCE8", "luxury, bold"),
        Pal("paper-ink", "#F5F0E6", "#E7DCC8", "#1F2937", "#B91C1C", "#111827", "editorial, light"),
        Pal("neon-night", "#07040F", "#1A0B3B", "#FF2E9A", "#00F5D4", "#FFFFFF", "energetic, youth"),
        Pal("ocean-sky", "#0C4A6E", "#0EA5E9", "#FDE047", "#FFFFFF", "#F0F9FF", "fresh, friendly"),
        Pal("desert-sand", "#3B2A1A", "#B5651D", "#FDE68A", "#FB7185", "#FFFBEB", "warm, travel"),
        Pal("mono-slate", "#0F172A", "#334155", "#F8FAFC", "#94A3B8", "#FFFFFF", "minimal, serious"),
        Pal("candy-pop", "#FFE4F1", "#C7D2FE", "#EC4899", "#6366F1", "#1E1B4B", "playful, light"),
        Pal("emerald-night", "#021815", "#064E3B", "#6EE7B7", "#FCD34D", "#F0FDFA", "islamic, elegant"),
        Pal("crimson-black", "#0A0A0A", "#450A0A", "#EF4444", "#FCA5A5", "#FAFAFA", "dramatic, news"),
        Pal("lavender-dream", "#1E1B4B", "#6D28D9", "#C4B5FD", "#F9A8D4", "#FAF5FF", "dreamy, soft"),
        Pal("lemon-fresh", "#FEF9C3", "#FDE047", "#0F766E", "#1D4ED8", "#1C1917", "bright, kids"),
        Pal("steel-orange", "#111827", "#1F2937", "#F97316", "#38BDF8", "#F9FAFB", "industrial, sport"),
        Pal("rose-cream", "#FFF1F2", "#FECDD3", "#BE123C", "#9F1239", "#4C0519", "romantic, light")
    )
    val styles = listOf("mesh", "stripes", "bands", "waves", "bubbles", "gridglow", "lowpoly", "rings", "confetti", "sunburst", "grain", "halftone", "blobs", "diagonal", "stars", "arcs")
    val motions = listOf("snappy pop + slide, 0.25s eases", "slow cinematic fades, long holds", "kinetic typography, word by word", "bouncy playful (bounce/back easing)", "clean minimal wipes", "glitchy fast cuts with zoom punches")
    val layouts = listOf("big centered headline", "left-aligned headline with accent bar", "stacked words, huge first word", "title card with frame corners", "split: text on one third, visual on two thirds", "bottom lower-third captions over full-bleed media")
    private val hist = ArrayList<String>()

    private fun f(x: Double) = String.format(Locale.US, "%.1f", x)

    /** Picks a distinct identity: palette + background style + font + motion + layout, avoiding the last few used. */
    fun planStyle(seed: Long, arabic: Boolean, wantMood: String): String {
        val r = Random(seed)
        var pal: Pal; var st: String; var guard = 0
        do {
            val cand = palettes.filter { wantMood.isEmpty() || it.mood.contains(wantMood.lowercase()) }.ifEmpty { palettes }
            pal = cand[r.nextInt(cand.size)]; st = styles[r.nextInt(styles.size)]; guard++
        } while (guard < 30 && (hist.contains(pal.name) || hist.contains(st)))
        hist.add(pal.name); hist.add(st); while (hist.size > 8) hist.removeAt(0)
        val fonts = if (arabic) listOf("Cairo", "Tajawal", "Almarai", "El Messiri", "Amiri", "IBM Plex Sans Arabic") else listOf("Montserrat", "Poppins", "Bebas Neue", "Anton", "Oswald", "Playfair Display", "Lobster", "Pacifico")
        val font = fonts[r.nextInt(fonts.size)]
        val mo = motions[r.nextInt(motions.size)]; val lay = layouts[r.nextInt(layouts.size)]
        return "style identity (seed $seed): palette ${pal.name} [bg ${pal.bg1} -> ${pal.bg2}, accent ${pal.accent}, accent2 ${pal.accent2}, text ${pal.text}] mood ${pal.mood}; background style \"$st\" (use add_background_art style=$st with these colours, vary the seed per scene and switch among styles ${styles.take(6).joinToString("/")} between scenes); font $font (call set_font); motion: $mo; layout: $lay. Keep this identity for the whole video; do not reuse the previous video's look."
    }

    fun pal(name: String): Pal? = palettes.firstOrNull { it.name == name }

    /** Returns complete SVG markup for the style. c1/c2 = background colours, a1/a2 = accents. */
    fun bg(style0: String, W: Int, H: Int, c1: String, c2: String, a1: String, a2: String, seed: Long): String {
        val r = Random(seed); val w = W.toDouble(); val h = H.toDouble(); val m = Math.min(w, h)
        val style = if (style0 == "random" || style0 !in styles) styles[r.nextInt(styles.size)] else style0
        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"$W\" height=\"$H\" viewBox=\"0 0 $W $H\"><defs><linearGradient id=\"bg\" x1=\"0\" y1=\"0\" x2=\"${f(r.nextDouble() * 0.6)}\" y2=\"1\"><stop offset=\"0\" stop-color=\"$c1\"/><stop offset=\"1\" stop-color=\"$c2\"/></linearGradient>")
        fun glow(id: String, col: String, op: Double) = "<radialGradient id=\"$id\"><stop offset=\"0\" stop-color=\"$col\" stop-opacity=\"$op\"/><stop offset=\"1\" stop-color=\"$col\" stop-opacity=\"0\"/></radialGradient>"
        sb.append(glow("ga", a1, 0.55)).append(glow("gb", a2, 0.45)).append(glow("gc", "#FFFFFF", 0.18)).append("</defs><rect width=\"$W\" height=\"$H\" fill=\"url(#bg)\"/>")
        when (style) {
            "mesh" -> { for (i in 0 until 5) { val rr = m * (0.5 + r.nextDouble() * 0.5); sb.append("<circle cx=\"${f(r.nextDouble() * w)}\" cy=\"${f(r.nextDouble() * h)}\" r=\"${f(rr)}\" fill=\"url(#${if (i % 2 == 0) "ga" else "gb"})\"/>") } }
            "stripes" -> { val n = 6 + r.nextInt(8); val sw = w / n; for (i in 0 until n) if (i % 2 == 0) sb.append("<rect x=\"${f(i * sw)}\" y=\"0\" width=\"${f(sw)}\" height=\"$H\" fill=\"$a1\" fill-opacity=\"0.10\"/>") ; sb.append("<circle cx=\"${f(w * 0.8)}\" cy=\"${f(h * 0.2)}\" r=\"${f(m * 0.6)}\" fill=\"url(#gb)\"/>") }
            "bands" -> { for (i in 0 until 4) { val y = h * (0.1 + 0.22 * i + r.nextDouble() * 0.05); sb.append("<path d=\"M0 ${f(y)} L$W ${f(y - h * 0.12)} L$W ${f(y + h * 0.08)} L0 ${f(y + h * 0.2)} Z\" fill=\"${if (i % 2 == 0) a1 else a2}\" fill-opacity=\"${f(0.08 + r.nextDouble() * 0.1)}\"/>") } }
            "waves" -> { for (k in 0 until 4) { val y0 = h * (0.55 + 0.12 * k); val amp = h * (0.03 + r.nextDouble() * 0.04); val p = StringBuilder("M0 ${f(y0)}"); var x = 0.0; val st = w / 4; while (x < w) { p.append(" Q${f(x + st / 2)} ${f(y0 - amp * 2)} ${f(x + st)} ${f(y0)} T${f(x + st * 2)} ${f(y0)}"); x += st * 2 }; p.append(" L$W $H L0 $H Z"); sb.append("<path d=\"$p\" fill=\"${if (k % 2 == 0) a1 else a2}\" fill-opacity=\"${f(0.10 + 0.05 * k)}\"/>") } }
            "bubbles" -> { for (i in 0 until 26) { val rr = m * (0.015 + r.nextDouble() * 0.09); sb.append("<circle cx=\"${f(r.nextDouble() * w)}\" cy=\"${f(r.nextDouble() * h)}\" r=\"${f(rr)}\" fill=\"${if (i % 3 == 0) a1 else if (i % 3 == 1) a2 else "#FFFFFF"}\" fill-opacity=\"${f(0.07 + r.nextDouble() * 0.15)}\"/>") } }
            "gridglow" -> { val sp = m / 9; val p = StringBuilder(); var x = 0.0; while (x < w) { p.append("M${f(x)} 0 V$H "); x += sp }; var y = 0.0; while (y < h) { p.append("M0 ${f(y)} H$W "); y += sp }; sb.append("<circle cx=\"${f(w * 0.5)}\" cy=\"${f(h * 0.4)}\" r=\"${f(m * 0.9)}\" fill=\"url(#ga)\"/><path d=\"$p\" stroke=\"$a1\" stroke-opacity=\"0.14\" stroke-width=\"2\" fill=\"none\"/>") }
            "lowpoly" -> { val cols = 5; val rows = 8; val pts = Array(rows + 1) { j -> Array(cols + 1) { i -> doubleArrayOf(i * w / cols + (if (i in 1 until cols) (r.nextDouble() - 0.5) * w / cols * 0.7 else 0.0), j * h / rows + (if (j in 1 until rows) (r.nextDouble() - 0.5) * h / rows * 0.7 else 0.0)) } }
                for (j in 0 until rows) for (i in 0 until cols) { val a = pts[j][i]; val b = pts[j][i + 1]; val c = pts[j + 1][i]; val d = pts[j + 1][i + 1]
                    sb.append("<path d=\"M${f(a[0])} ${f(a[1])} L${f(b[0])} ${f(b[1])} L${f(c[0])} ${f(c[1])} Z\" fill=\"#FFFFFF\" fill-opacity=\"${f(r.nextDouble() * 0.09)}\"/><path d=\"M${f(b[0])} ${f(b[1])} L${f(d[0])} ${f(d[1])} L${f(c[0])} ${f(c[1])} Z\" fill=\"$a1\" fill-opacity=\"${f(r.nextDouble() * 0.10)}\"/>") } }
            "rings" -> { val cx = w * (0.2 + r.nextDouble() * 0.6); val cy = h * (0.2 + r.nextDouble() * 0.6); for (i in 1..9) sb.append("<circle cx=\"${f(cx)}\" cy=\"${f(cy)}\" r=\"${f(m * 0.12 * i)}\" fill=\"none\" stroke=\"${if (i % 2 == 0) a1 else a2}\" stroke-opacity=\"${f(0.22 - i * 0.018)}\" stroke-width=\"${f(m * 0.006)}\"/>") }
            "confetti" -> { for (i in 0 until 70) { val x = r.nextDouble() * w; val y = r.nextDouble() * h; val s = m * (0.008 + r.nextDouble() * 0.02); val col = if (i % 3 == 0) a1 else if (i % 3 == 1) a2 else "#FFFFFF"; sb.append("<rect x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(s)}\" height=\"${f(s * 2.2)}\" fill=\"$col\" fill-opacity=\"0.35\" transform=\"rotate(${r.nextInt(180)} ${f(x)} ${f(y)})\"/>") } }
            "sunburst" -> { val cx = w / 2; val cy = h * 0.45; val n = 18; for (i in 0 until n) if (i % 2 == 0) { val a0 = Math.PI * 2 * i / n; val a1r = Math.PI * 2 * (i + 1) / n; val R = Math.max(w, h) * 1.2; sb.append("<path d=\"M${f(cx)} ${f(cy)} L${f(cx + Math.cos(a0) * R)} ${f(cy + Math.sin(a0) * R)} L${f(cx + Math.cos(a1r) * R)} ${f(cy + Math.sin(a1r) * R)} Z\" fill=\"$a1\" fill-opacity=\"0.10\"/>") }; sb.append("<circle cx=\"${f(cx)}\" cy=\"${f(cy)}\" r=\"${f(m * 0.7)}\" fill=\"url(#gc)\"/>") }
            "grain" -> { sb.append("<circle cx=\"${f(w * 0.3)}\" cy=\"${f(h * 0.3)}\" r=\"${f(m * 0.9)}\" fill=\"url(#ga)\"/>"); for (i in 0 until 900) sb.append("<rect x=\"${f(r.nextDouble() * w)}\" y=\"${f(r.nextDouble() * h)}\" width=\"2\" height=\"2\" fill=\"${if (r.nextBoolean()) "#FFFFFF" else "#000000"}\" fill-opacity=\"${f(0.04 + r.nextDouble() * 0.08)}\"/>") }
            "halftone" -> { val sp = m / 18; var y = 0.0; var row = 0; while (y < h) { var x = if (row % 2 == 0) 0.0 else sp / 2; while (x < w) { val t = y / h; sb.append("<circle cx=\"${f(x)}\" cy=\"${f(y)}\" r=\"${f(sp * 0.42 * t)}\" fill=\"$a1\" fill-opacity=\"0.22\"/>"); x += sp }; y += sp * 0.9; row++ } }
            "blobs" -> { for (i in 0 until 3) { val cx = r.nextDouble() * w; val cy = r.nextDouble() * h; val rr = m * (0.25 + r.nextDouble() * 0.3); sb.append("<path d=\"M${f(cx - rr)} ${f(cy)} C${f(cx - rr)} ${f(cy - rr * 1.3)} ${f(cx + rr * 0.4)} ${f(cy - rr * 1.2)} ${f(cx + rr)} ${f(cy - rr * 0.2)} C${f(cx + rr * 1.2)} ${f(cy + rr)} ${f(cx - rr * 0.2)} ${f(cy + rr * 1.3)} ${f(cx - rr)} ${f(cy)} Z\" fill=\"${if (i % 2 == 0) a1 else a2}\" fill-opacity=\"0.16\"/>") } }
            "diagonal" -> { var x = -h; val sp = m / 7; while (x < w) { sb.append("<path d=\"M${f(x)} $H L${f(x + h)} 0\" stroke=\"$a1\" stroke-opacity=\"0.13\" stroke-width=\"${f(sp * 0.25)}\"/>"); x += sp }; sb.append("<circle cx=\"${f(w * 0.85)}\" cy=\"${f(h * 0.85)}\" r=\"${f(m * 0.7)}\" fill=\"url(#gb)\"/>") }
            "stars" -> { for (i in 0 until 60) { val x = r.nextDouble() * w; val y = r.nextDouble() * h; sb.append("<circle cx=\"${f(x)}\" cy=\"${f(y)}\" r=\"${f(1 + r.nextDouble() * m * 0.004)}\" fill=\"#FFFFFF\" fill-opacity=\"${f(0.3 + r.nextDouble() * 0.6)}\"/>") }; sb.append("<circle cx=\"${f(w * 0.7)}\" cy=\"${f(h * 0.25)}\" r=\"${f(m * 0.5)}\" fill=\"url(#ga)\"/>") }
            "arcs" -> { for (i in 0 until 5) { val rr = m * (0.3 + 0.2 * i); sb.append("<path d=\"M${f(w * 0.5 - rr)} ${f(h)} A${f(rr)} ${f(rr)} 0 0 1 ${f(w * 0.5 + rr)} ${f(h)}\" fill=\"none\" stroke=\"${if (i % 2 == 0) a1 else a2}\" stroke-opacity=\"${f(0.25 - 0.03 * i)}\" stroke-width=\"${f(m * 0.012)}\"/>") } }
        }
        sb.append("</svg>")
        return sb.toString()
    }
}
