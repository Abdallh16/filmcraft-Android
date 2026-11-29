package app.reelcode.lite

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small in-app debug log, persisted so it survives restarts. The user can copy it from the menu. */
object DebugLog {
    private var file: File? = null
    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "debug.log")
        file = f
        try {
            if (f.exists()) {
                val all = f.readLines()
                lines.addAll(all.takeLast(250))
            }
        } catch (_: Throwable) {}
        log("--- app start ---")
    }

    @Synchronized fun log(msg: String) {
        val l = fmt.format(Date()) + " " + msg.replace('\n', ' ').take(600)
        lines.add(l)
        while (lines.size > 300) lines.removeAt(0)
        try { file?.appendText(l + "\n") } catch (_: Throwable) {}
        try { val f = file; if (f != null && f.length() > 120_000) f.writeText(lines.joinToString("\n") + "\n") } catch (_: Throwable) {}
    }

    @Synchronized fun dump(): String = lines.joinToString("\n")

    @Synchronized fun clear() { lines.clear(); try { file?.writeText("") } catch (_: Throwable) {} }
}
