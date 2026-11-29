package app.reelcode.lite

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file(app).writeText("Thread: ${t.name}\n$sw")
            } catch (_: Throwable) {
            }
            old?.uncaughtException(t, e)
        }
    }
    fun take(ctx: Context): String? {
        val f = file(ctx)
        if (!f.exists()) return null
        val s = try { f.readText() } catch (_: Throwable) { null }
        f.delete()
        return s
    }
    fun note(ctx: Context, msg: String) {
        try { File(ctx.filesDir, "last_crash.txt").writeText(msg) } catch (_: Throwable) {}
    }
}

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("reelcode", Context.MODE_PRIVATE)
    var baseUrl: String
        get() = p.getString("base", "https://integrate.api.nvidia.com/v1") ?: ""
        set(v) { p.edit().putString("base", v.trim().trimEnd('/')).apply() }
    var apiKey: String
        get() = p.getString("key", "") ?: ""
        set(v) { p.edit().putString("key", v.trim()).apply() }
    var model: String
        get() = p.getString("model", "") ?: ""
        set(v) { p.edit().putString("model", v.trim()).apply() }
}

class Project(ctx: Context) {
    val dir = File(ctx.filesDir, "project").apply { mkdirs() }
    val outDir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "renders").apply { mkdirs() }

    fun resolve(path: String): File? {
        val clean = path.trim().trimStart('/')
        if (clean.isEmpty()) return null
        val f = File(dir, clean)
        val ok = try { f.canonicalPath.startsWith(dir.canonicalPath + File.separator) } catch (_: Throwable) { false }
        return if (ok) f else null
    }

    fun write(path: String, content: String): String {
        val f = resolve(path) ?: return "error: bad path"
        f.parentFile?.mkdirs()
        f.writeText(content)
        return "ok: wrote ${f.length()} bytes to $path"
    }

    fun read(path: String): String {
        val f = resolve(path) ?: return "error: bad path"
        if (!f.exists()) return "error: not found"
        if (f.length() > 200_000) return "error: file too large to read (${f.length()} bytes)"
        return f.readText()
    }

    fun list(): String {
        val sb = StringBuilder()
        dir.walkTopDown().filter { it.isFile && it.name != "chat.json" }.forEach {
            sb.append(it.relativeTo(dir).path).append("  ").append(it.length()).append(" bytes\n")
        }
        return if (sb.isEmpty()) "(empty)" else sb.toString()
    }

    fun ensureDefault() {
        val f = File(dir, "composition.html")
        if (!f.exists()) f.writeText(DEFAULT_COMPOSITION)
    }

    companion object {
        const val DEFAULT_COMPOSITION = """<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=720, initial-scale=1">
<style>
html,body{margin:0;padding:0;width:720px;height:1280px;overflow:hidden;background:#101820}
#t{position:absolute;left:0;right:0;top:560px;text-align:center;color:#fff;font:bold 72px sans-serif}
</style></head><body>
<div id="t">ReelCode</div>
<script>
window.WIDTH=720; window.HEIGHT=1280; window.FPS=30; window.DURATION=3;
window.seek=function(t){
  var e=document.getElementById('t');
  e.style.opacity=Math.min(1,t/0.8);
  e.style.transform='scale('+(0.8+0.2*Math.min(1,t/0.8))+')';
};
window.seek(0);
</script></body></html>"""
    }
}
