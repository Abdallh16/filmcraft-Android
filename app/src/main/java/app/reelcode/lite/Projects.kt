package app.reelcode.lite

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Project index: each project has its own folder (media, timeline, chat, plan, journal) under files/projects/<id>. */
object Projects {
    class Item(val id: String, var name: String, val created: Long)

    private fun base(ctx: Context) = File(ctx.filesDir, "projects").apply { mkdirs() }
    private fun idx(ctx: Context) = File(base(ctx), "index.json")
    fun root(ctx: Context, id: String) = File(base(ctx), id)

    private fun read(ctx: Context): JSONObject {
        migrate(ctx)
        return try { JSONObject(idx(ctx).readText()) } catch (_: Throwable) { JSONObject().put("cur", "").put("items", JSONArray()) }
    }
    private fun write(ctx: Context, o: JSONObject) { try { idx(ctx).writeText(o.toString()) } catch (_: Throwable) {} }

    /** Moves the single project of v0.8.0 and older into its own folder (once). */
    @Synchronized fun migrate(ctx: Context) {
        if (idx(ctx).exists()) return
        val old = File(ctx.filesDir, "project")
        val items = JSONArray()
        var cur = ""
        if (old.exists()) {
            val r = root(ctx, "p1"); r.mkdirs()
            try { old.renameTo(File(r, "project")) } catch (_: Throwable) {}
            for (n in listOf("timeline.json", "chat.json", "plan.json", "journal.json", "subagents.json", "captions.json")) { val f = File(ctx.filesDir, n); if (f.exists()) try { f.renameTo(File(r, n)) } catch (_: Throwable) {} }
            items.put(JSONObject().put("id", "p1").put("name", "مشروعي").put("created", System.currentTimeMillis())); cur = "p1"
        }
        try { idx(ctx).writeText(JSONObject().put("cur", cur).put("items", items).toString()) } catch (_: Throwable) {}
    }

    fun list(ctx: Context): List<Item> {
        val a = read(ctx).optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).map { val o = a.getJSONObject(it); Item(o.optString("id"), o.optString("name"), o.optLong("created")) }.sortedByDescending { updated(ctx, it.id) }
    }
    fun current(ctx: Context): String {
        val o = read(ctx); var c = o.optString("cur")
        val items = o.optJSONArray("items") ?: JSONArray()
        if (c.isEmpty() || (0 until items.length()).none { items.getJSONObject(it).optString("id") == c }) {
            c = if (items.length() > 0) items.getJSONObject(0).optString("id") else create(ctx, "مشروع 1").id
            setCurrent(ctx, c)
        }
        return c
    }
    fun setCurrent(ctx: Context, id: String) { val o = read(ctx); o.put("cur", id); write(ctx, o) }
    @Synchronized fun create(ctx: Context, name: String): Item {
        val o = read(ctx); val a = o.optJSONArray("items") ?: JSONArray()
        val id = "p" + System.currentTimeMillis().toString(36)
        File(root(ctx, id), "project").mkdirs()
        val it = Item(id, name, System.currentTimeMillis())
        a.put(JSONObject().put("id", id).put("name", name).put("created", it.created)); o.put("items", a); write(ctx, o)
        return it
    }
    fun rename(ctx: Context, id: String, name: String) {
        val o = read(ctx); val a = o.optJSONArray("items") ?: return
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) a.getJSONObject(i).put("name", name); write(ctx, o)
    }
    fun delete(ctx: Context, id: String) {
        val o = read(ctx); val a = o.optJSONArray("items") ?: return; val out = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") != id) out.put(a.getJSONObject(i))
        o.put("items", out); if (o.optString("cur") == id) o.put("cur", ""); write(ctx, o)
        try { root(ctx, id).deleteRecursively() } catch (_: Throwable) {}
    }
    fun duplicate(ctx: Context, id: String): Item? {
        val src = list(ctx).firstOrNull { it.id == id } ?: return null
        val n = create(ctx, src.name + " (نسخة)")
        try { root(ctx, id).copyRecursively(root(ctx, n.id), true) } catch (_: Throwable) {}
        return n
    }
    fun updated(ctx: Context, id: String): Long = try { File(root(ctx, id), "timeline.json").let { if (it.exists()) it.lastModified() else root(ctx, id).lastModified() } } catch (_: Throwable) { 0L }
    fun duration(ctx: Context, id: String): Double {
        return try {
            val r = JSONObject(File(root(ctx, id), "timeline.json").readText()); var m = 0.0; val t = r.getJSONArray("tracks")
            for (i in 0 until t.length()) { val cs = t.getJSONObject(i).getJSONArray("clips"); for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); m = Math.max(m, c.optDouble("start", 0.0) + c.optDouble("dur", 0.0)) } }
            m
        } catch (_: Throwable) { 0.0 }
    }
    fun thumb(ctx: Context, id: String) = File(root(ctx, id), "thumb.jpg")
}

/** VN-style home screen: project list with thumbnails and a "+" button. */
class ProjectsActivity : Activity() {
    private lateinit var list: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        CrashLog.install(this)
        window.statusBarColor = Color.parseColor("#12141A")
        val root = FrameLayout(this); root.setBackgroundColor(Color.parseColor("#12141A"))
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL
        val title = TextView(this); title.text = "Projects  \u00B7  المشاريع"; title.setTextColor(Color.WHITE); title.textSize = 26f; title.typeface = Typeface.DEFAULT_BOLD
        title.setPadding(dp(20), dp(28), dp(20), dp(12)); col.addView(title)
        val sv = ScrollView(this); list = LinearLayout(this); list.orientation = LinearLayout.VERTICAL; list.setPadding(dp(12), 0, dp(12), dp(110)); sv.addView(list)
        col.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        val fab = TextView(this); fab.text = "+"; fab.textSize = 34f; fab.setTextColor(Color.WHITE); fab.gravity = Gravity.CENTER
        val bg = GradientDrawable(); bg.shape = GradientDrawable.OVAL; bg.setColor(Color.parseColor("#2563EB")); fab.background = bg
        fab.setOnClickListener {
            val e = EditText(this); e.setText("مشروع " + (Projects.list(this).size + 1)); e.selectAll(); e.setPadding(dp(16), dp(12), dp(16), dp(12))
            AlertDialog.Builder(this).setTitle("مشروع جديد").setView(e).setPositiveButton("إنشاء") { _, _ ->
                val it = Projects.create(this, e.text.toString().trim().ifEmpty { "مشروع" }); open(it.id)
            }.setNegativeButton("إلغاء", null).show()
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).also { it.setMargins(0, 0, dp(22), dp(28)) })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        list.removeAllViews()
        val items = Projects.list(this)
        if (items.isEmpty()) {
            val t = TextView(this); t.text = "لا توجد مشاريع بعد. اضغط + لإنشاء مشروع."; t.setTextColor(Color.parseColor("#9CA3AF")); t.setPadding(dp(16), dp(30), dp(16), 0); list.addView(t)
        }
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        for (p in items) {
            val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL; row.setPadding(dp(8), dp(8), dp(8), dp(8))
            val rb = GradientDrawable(); rb.cornerRadius = dp(14).toFloat(); rb.setColor(Color.parseColor("#1D2029")); row.background = rb
            val iv = ImageView(this); iv.scaleType = ImageView.ScaleType.CENTER_CROP; iv.setBackgroundColor(Color.parseColor("#0B0D12"))
            val tf = Projects.thumb(this, p.id)
            if (tf.exists()) try { val o = BitmapFactory.Options(); o.inSampleSize = 2; iv.setImageBitmap(BitmapFactory.decodeFile(tf.absolutePath, o)) } catch (_: Throwable) {}
            row.addView(iv, LinearLayout.LayoutParams(dp(72), dp(96)))
            val info = LinearLayout(this); info.orientation = LinearLayout.VERTICAL; info.setPadding(dp(14), 0, dp(8), 0)
            val n = TextView(this); n.text = p.name; n.setTextColor(Color.WHITE); n.textSize = 18f; n.typeface = Typeface.DEFAULT_BOLD; info.addView(n)
            val d = Projects.duration(this, p.id)
            val s = TextView(this); s.text = String.format(Locale.US, "%.1f s", d) + "  \u00B7  " + fmt.format(Date(Projects.updated(this, p.id).takeIf { it > 0 } ?: p.created)); s.setTextColor(Color.parseColor("#9CA3AF")); s.textSize = 13f; info.addView(s)
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            val more = TextView(this); more.text = "\u22EF"; more.textSize = 28f; more.setTextColor(Color.WHITE); more.setPadding(dp(14), dp(8), dp(14), dp(8))
            more.setOnClickListener { v ->
                val pm = PopupMenu(this, v); pm.menu.add(0, 1, 0, "إعادة تسمية"); pm.menu.add(0, 2, 1, "نسخ"); pm.menu.add(0, 3, 2, "حذف")
                pm.setOnMenuItemClickListener { mi -> when (mi.itemId) { 1 -> rename(p); 2 -> { Projects.duplicate(this, p.id); render() }; 3 -> confirmDelete(p) }; true }
                pm.show()
            }
            row.addView(more)
            row.setOnClickListener { open(p.id) }
            val lp = LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(6), 0, dp(6)); list.addView(row, lp)
        }
    }

    private fun rename(p: Projects.Item) {
        val e = EditText(this); e.setText(p.name); e.setPadding(dp(16), dp(12), dp(16), dp(12))
        AlertDialog.Builder(this).setTitle("إعادة تسمية").setView(e).setPositiveButton("حفظ") { _, _ -> Projects.rename(this, p.id, e.text.toString().trim().ifEmpty { p.name }); render() }.setNegativeButton("إلغاء", null).show()
    }
    private fun confirmDelete(p: Projects.Item) {
        if (Session.busy && try { Session.project.dir.parentFile?.name == p.id } catch (_: Throwable) { false }) { Toast.makeText(this, "الإيجنت شغال على المشروع ده. اوقفه الأول.", Toast.LENGTH_LONG).show(); return }
        AlertDialog.Builder(this).setTitle("حذف \"${p.name}\"؟").setMessage("هيتمسح المشروع بكل ملفاته والمحادثة.").setPositiveButton("حذف") { _, _ -> Projects.delete(this, p.id); render() }.setNegativeButton("إلغاء", null).show()
    }

    private fun open(id: String) {
        val cur = try { Session.project.dir.parentFile?.name } catch (_: Throwable) { null }
        if ((Session.busy || Session.exporting) && cur != null && cur != id) { Toast.makeText(this, "فيه شغل شغال (إيجنت أو تصدير) على مشروع تاني. استنى يخلص أو اوقفه.", Toast.LENGTH_LONG).show(); return }
        Projects.setCurrent(this, id)
        startActivity(Intent(this, MainActivity::class.java))
    }
}
