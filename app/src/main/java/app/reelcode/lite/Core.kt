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
        set(v) {
            var u = v.trim().trimEnd('/')
            for (suf in listOf("/chat/completions", "/completions", "/models")) if (u.endsWith(suf)) u = u.removeSuffix(suf).trimEnd('/')
            if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            p.edit().putString("base", u).apply() }
    var apiKey: String
        get() = p.getString("key", "") ?: ""
        set(v) { p.edit().putString("key", v.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()).apply() }
    var model: String
        get() = p.getString("model", "") ?: ""
        set(v) { p.edit().putString("model", v.trim()).apply() }
    var visionOn: Boolean
        get() = p.getBoolean("v_on", true)
        set(v) { p.edit().putBoolean("v_on", v).apply() }
    var visionBase: String
        get() = p.getString("v_base", "") ?: ""
        set(v) { p.edit().putString("v_base", v.trim().trimEnd('/')).apply() }
    var visionKey: String
        get() = p.getString("v_key", "") ?: ""
        set(v) { p.edit().putString("v_key", v.trim()).apply() }
    var visionModel: String
        get() = p.getString("v_model", "") ?: ""
        set(v) { p.edit().putString("v_model", v.trim()).apply() }
    var audioOn: Boolean
        get() = p.getBoolean("a_on", true)
        set(v) { p.edit().putBoolean("a_on", v).apply() }
    var audioBase: String
        get() = p.getString("a_base", "https://integrate.api.nvidia.com/v1") ?: ""
        set(v) { p.edit().putString("a_base", v.trim().trimEnd('/')).apply() }
    var audioKey: String
        get() = p.getString("a_key", "") ?: ""
        set(v) { p.edit().putString("a_key", v.trim()).apply() }
    var audioModel: String
        get() = p.getString("a_model", "nvidia/nemotron-3.5-super-vl-120b-a12b") ?: ""
        set(v) { p.edit().putString("a_model", v.trim()).apply() }
    fun keyOf(name: String): String = p.getString("mk_$name", "") ?: ""
    fun setKey(name: String, v: String) { p.edit().putString("mk_$name", v.trim()).apply() }
    var ctxOverride: Int
        get() = p.getInt("ctx_ov", 0)
        set(v) { p.edit().putInt("ctx_ov", v).apply() }
    var outOverride: Int
        get() = p.getInt("out_ov", 0)
        set(v) { p.edit().putInt("out_ov", v).apply() }
    /** Thinking: "" or auto = provider default, off, low, high. */
    var effort: String
        get() = p.getString("effort", "smart") ?: "smart"
        set(v) { p.edit().putString("effort", v.trim().lowercase()).apply() }
    fun learned(model: String): ModelLimits.L? {
        val v = p.getString("lim_$model", null) ?: return null
        val a = v.split(",")
        return ModelLimits.L(a.getOrNull(0)?.toIntOrNull() ?: 0, a.getOrNull(1)?.toIntOrNull() ?: 0)
    }
    fun learn(model: String, ctx: Int, out: Int) {
        val old = learned(model)
        p.edit().putString("lim_$model", "${if (ctx > 0) ctx else old?.ctx ?: 0},${if (out > 0) out else old?.out ?: 0}").apply()
    }
    fun thinkIdx(model: String, mode: String) = p.getInt("tv2_${model}_$mode", 0)
    fun setThinkIdx(model: String, mode: String, v: Int) { p.edit().putInt("tv2_${model}_$mode", v).apply() }
    /** Human readable: the values in use and where each came from. Never shows 0. */
    fun limitsInfo(model: String): String {
        val l = limits(model); val lr = learned(model); val kn = ModelLimits.known(model)
        fun src(ov: Int, lv: Int?, kv: Int?) = if (ov > 0) "your override" else if ((lv ?: 0) > 0) "learned from the provider" else if ((kv ?: 0) > 0) "built-in table by model name" else "default (provider does not publish it)"
        return "In use: context ${l.ctx} tokens (${src(ctxOverride, lr?.ctx, kn?.ctx)}); max output ${l.out} tokens (${src(outOverride, lr?.out, kn?.out)}). If the provider rejects a size, the app learns the real limit by itself."
    }
    fun limits(model: String): ModelLimits.L {
        val lr = learned(model); val kn = ModelLimits.known(model)
        var ctx = if (ctxOverride > 0) ctxOverride else if ((lr?.ctx ?: 0) > 0) lr!!.ctx else kn?.ctx ?: ModelLimits.DEF_CTX
        var out = if (outOverride > 0) outOverride else if ((lr?.out ?: 0) > 0) lr!!.out else kn?.out ?: ModelLimits.DEF_OUT
        out = Math.min(out, ctx / 2)
        return ModelLimits.L(ctx, out)
    }
}

class Project(ctx: Context, val id: String = "p1") {
    val dir = File(File(ctx.filesDir, "projects/$id"), "project").apply { mkdirs() }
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
}
