package app.reelcode.lite

import android.graphics.Typeface
import android.os.Build

/**
 * Bundled fonts (all SIL Open Font License 1.1, from the google/fonts repository). The files are fetched into assets/fonts by the build, so a missing file
 * only means that font falls back to the system font, never a crash.
 */
object Fonts {
    class F(val name: String, val file: String, val boldFile: String?, val variable: Boolean, val note: String)
    val list = listOf(
        F("Tajawal", "Tajawal-Regular.ttf", "Tajawal-Bold.ttf", false, "Arabic+Latin, clean sans"),
        F("Almarai", "Almarai-Regular.ttf", "Almarai-Bold.ttf", false, "Arabic+Latin, modern sans"),
        F("Amiri", "Amiri-Regular.ttf", "Amiri-Bold.ttf", false, "Arabic naskh serif, classic/book"),
        F("IBM Plex Sans Arabic", "IBMPlexSansArabic-Regular.ttf", "IBMPlexSansArabic-Bold.ttf", false, "Arabic+Latin, technical"),
        F("Cairo", "Cairo-VF.ttf", null, true, "Arabic+Latin, bold headline sans"),
        F("El Messiri", "ElMessiri-VF.ttf", null, true, "Arabic+Latin, elegant display"),
        F("Bebas Neue", "BebasNeue-Regular.ttf", null, false, "Latin caps, tall poster headline"),
        F("Anton", "Anton-Regular.ttf", null, false, "Latin, heavy condensed headline"),
        F("Oswald", "Oswald-VF.ttf", null, true, "Latin, condensed headline"),
        F("Montserrat", "Montserrat-VF.ttf", null, true, "Latin, geometric sans"),
        F("Poppins", "Poppins-Regular.ttf", "Poppins-Bold.ttf", false, "Latin, friendly geometric"),
        F("Playfair Display", "PlayfairDisplay-VF.ttf", null, true, "Latin, elegant serif"),
        F("Pacifico", "Pacifico-Regular.ttf", null, false, "Latin, brush script"),
        F("Lobster", "Lobster-Regular.ttf", null, false, "Latin, bold retro script"),
        F("Caveat", "Caveat-VF.ttf", null, true, "Latin, handwriting"),
        F("Dancing Script", "DancingScript-VF.ttf", null, true, "Latin, flowing script")
    )
    private val cache = HashMap<String, Typeface?>()

    /** Fonts the user attached (any .ttf/.otf in the project assets folder); the font name is the file name without extension. */
    private fun custom(): List<F> = try {
        java.io.File(Session.app.filesDir, "project/assets").listFiles { f -> f.isFile && (f.name.lowercase().endsWith(".ttf") || f.name.lowercase().endsWith(".otf")) }
            ?.map { F(it.nameWithoutExtension, "custom:" + it.absolutePath, null, false, "attached by the user") } ?: emptyList()
    } catch (_: Throwable) { emptyList() }
    private fun all(): List<F> = list + custom()
    fun names(): List<String> = all().map { it.name }
    fun find(name: String): F? { val n = name.trim().lowercase(); if (n.isEmpty()) return null; val al = all(); return al.firstOrNull { it.name.lowercase() == n } ?: al.firstOrNull { it.name.lowercase().startsWith(n) || n.startsWith(it.name.lowercase()) } }

    /** Typeface for a font name, or null for the system default. Never throws. */
    @Synchronized fun get(name: String, bold: Boolean): Typeface? {
        val f = find(name) ?: return null
        val key = f.name + (if (bold) "/b" else "")
        if (cache.containsKey(key)) return cache[key]
        var tf: Typeface? = null
        try {
            val am = Session.app.assets
            if (f.file.startsWith("custom:")) { tf = Typeface.createFromFile(f.file.removePrefix("custom:")); if (bold && tf != null) tf = Typeface.create(tf, Typeface.BOLD) } else
            if (f.variable && Build.VERSION.SDK_INT >= 26) {
                tf = Typeface.Builder(am, "fonts/" + f.file).setFontVariationSettings("'wght' " + (if (bold) 700 else 400)).build()
            } else {
                val file = if (bold && f.boldFile != null) f.boldFile else f.file
                tf = Typeface.createFromAsset(am, "fonts/$file")
            }
        } catch (_: Throwable) { tf = null }
        cache[key] = tf
        return tf
    }

    fun describe(): String = all().joinToString("; ") { it.name + " (" + it.note + ")" }
}
