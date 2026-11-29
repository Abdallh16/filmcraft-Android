package app.reelcode.lite

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity(), Host, TimelineView.Callbacks {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var project: Project
    private lateinit var tl: Timeline
    private lateinit var agent: Agent
    private lateinit var preview: PreviewView
    private lateinit var audio: AudioPreview
    private lateinit var exporter: Exporter
    private lateinit var previewBox: FrameLayout
    private lateinit var timelineView: TimelineView
    private lateinit var chatList: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var chatPane: View
    private lateinit var timelinePane: View
    private lateinit var inputRow: View
    private lateinit var input: EditText
    private lateinit var sendBtn: TextView
    private lateinit var playBtn: TextView
    private lateinit var seek: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var tabChat: TextView
    private lateinit var tabTimeline: TextView
    private lateinit var undoBtn: TextView
    private lateinit var exportBtn: TextView

    private var curT = 0.0
    private var playing = false
    private var playStartMs = 0L
    private var playStartT = 0.0
    private var waiting: TextView? = null
    private var lastUserText = ""
    private var pickKind = ""
    private val pendingAdded = ArrayList<String>()
    private val ACCENT = 0xFF2563EB.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, radius: Int): GradientDrawable {
        val g = GradientDrawable(); g.setColor(color); g.cornerRadius = dp(radius).toFloat(); return g
    }

    private fun chip(label: String, fill: Int = 0xFFE5E7EB.toInt(), textColor: Int = 0xFF111827.toInt(), f: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label; t.textSize = 13f; t.setTextColor(textColor); t.gravity = Gravity.CENTER
        t.setPadding(dp(12), dp(8), dp(12), dp(8))
        t.background = bg(fill, 18)
        t.setOnClickListener { f() }
        return t
    }

    // ---------------------------------------------------------------- lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        Session.init(this, this)
        prefs = Session.prefs
        project = Session.project
        tl = Session.tl
        agent = Session.agent
        exporter = Session.exporter
        Session.ui = this
        audio = AudioPreview(project.dir, handler)
        buildUi()
        for ((role, text) in agent.displayHistory()) addBubble(role, text)
        refreshAll()
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT in 23..28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS")
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        Notif.ensureChannels(this)
        if (Session.busy) {
            // an agent turn is still running in the background: show it again
            setBusyUi(true)
            waiting = addBubble("tool", Session.status.ifEmpty { "…" })
        }
        if (intent?.getBooleanExtra("open_debug", false) == true) showDebug()
        val crash = CrashLog.take(this)
        if (crash != null) showCrash(crash)
        if (prefs.apiKey.isEmpty() || prefs.model.isEmpty()) addBubble("tool", "افتح ⋯ ثم الإعدادات لإدخال الرابط والمفتاح والنموذج.\nOpen ⋯ > Settings to set base URL, key and model.")
    }

    override fun onResume() { super.onResume(); Session.foreground = true; preview.onResume() }
    override fun onPause() { super.onPause(); Session.foreground = false; stopPlayback(); preview.onPause() }
    override fun onDestroy() { audio.stop(); if (Session.ui === this) Session.ui = null; super.onDestroy() }
    override fun onNewIntent(i: Intent?) { super.onNewIntent(i); setIntent(i) }

    private fun showCrash(text: String) {
        val tv = TextView(this)
        tv.text = text.take(3000); tv.setTextIsSelectable(true); tv.textSize = 11f
        tv.setPadding(dp(12), dp(8), dp(12), dp(8))
        val sv = ScrollView(this); sv.addView(tv)
        AlertDialog.Builder(this).setTitle("App crashed last time").setView(sv)
            .setPositiveButton("Copy") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", text))
            }.setNegativeButton("Close", null).show()
    }

    // ---------------------------------------------------------------- UI
    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(0xFFF3F4F6.toInt())

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(12), dp(6), dp(12), dp(6))
        bar.setBackgroundColor(Color.WHITE)
        val title = TextView(this)
        title.text = "ReelCode"; title.textSize = 19f; title.setTypeface(null, Typeface.BOLD)
        title.setSingleLine(true); title.setTextColor(0xFF111827.toInt())
        bar.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        undoBtn = chip("↶ Undo") { doUndo() }
        bar.addView(undoBtn)
        lateinit var more: TextView
        more = chip("⋯") { showMenu(more) }
        bar.addView(more, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.leftMargin = dp(6) })
        exportBtn = chip("Export", ACCENT, Color.WHITE) { startExportUi() }
        bar.addView(exportBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.leftMargin = dp(6) })
        root.addView(bar)

        previewBox = FrameLayout(this)
        previewBox.setBackgroundColor(Color.BLACK)
        preview = PreviewView(this, project.dir) { msg -> toastErr(msg) }
        previewBox.addView(preview, FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER))
        previewBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitPreview() }
        root.addView(previewBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 5f))

        val tr = LinearLayout(this)
        tr.orientation = LinearLayout.HORIZONTAL
        tr.gravity = Gravity.CENTER_VERTICAL
        tr.setPadding(dp(10), dp(4), dp(10), dp(4))
        tr.setBackgroundColor(Color.WHITE)
        playBtn = chip("▶", ACCENT, Color.WHITE) { togglePlay() }
        tr.addView(playBtn, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
        seek = SeekBar(this)
        seek.max = 1000
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) seekTo(tl.duration() * p / 1000.0)
            }
            override fun onStartTrackingTouch(sb: SeekBar) { stopPlayback() }
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        tr.addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeLabel = TextView(this)
        timeLabel.textSize = 12f; timeLabel.setTextColor(0xFF374151.toInt()); timeLabel.text = "0:00.0 / 0:00.0"
        tr.addView(timeLabel)
        root.addView(tr)

        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        tabs.setPadding(dp(8), dp(4), dp(8), dp(4))
        tabChat = chip("Chat") { showTab(true) }
        tabTimeline = chip("Timeline") { showTab(false) }
        tabs.addView(tabChat, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also { it.rightMargin = dp(4) })
        tabs.addView(tabTimeline, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also { it.leftMargin = dp(4) })
        root.addView(tabs)

        val content = FrameLayout(this)
        // chat pane
        chatScroll = ScrollView(this)
        chatList = LinearLayout(this)
        chatList.orientation = LinearLayout.VERTICAL
        chatList.setPadding(dp(10), dp(4), dp(10), dp(8))
        chatScroll.addView(chatList)
        chatPane = chatScroll
        content.addView(chatPane, FrameLayout.LayoutParams(-1, -1))
        // timeline pane
        val tp = LinearLayout(this)
        tp.orientation = LinearLayout.VERTICAL
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        val tb = LinearLayout(this)
        tb.orientation = LinearLayout.HORIZONTAL
        tb.setPadding(dp(6), dp(4), dp(6), dp(4))
        fun tbtn(label: String, f: () -> Unit) {
            tb.addView(chip(label, 0xFFFFFFFF.toInt()) { f() }, LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = dp(6) })
        }
        tbtn("+ Video") { pick("video") }
        tbtn("+ Image") { pick("image") }
        tbtn("+ Text") { addTextDialog() }
        tbtn("+ Audio") { pick("audio") }
        tbtn("+ Track") { trackTypeMenu() }
        tbtn("✎ Edit") { editSelected() }
        tbtn("◆ Key") { keyframeDialog() }
        tbtn("⧉ Copy") { duplicateSelected() }
        tbtn("✂ Split") { splitSelected() }
        tbtn("🗑 Delete") { deleteSelected() }
        tbtn("🔇 Mute track") { toggleMute() }
        tbtn("−") { timelineView.pps = Math.max(20f, timelineView.pps / 1.4f); timelineView.invalidate() }
        tbtn("+") { timelineView.pps = Math.min(400f, timelineView.pps * 1.4f); timelineView.invalidate() }
        hs.addView(tb)
        tp.addView(hs)
        timelineView = TimelineView(this, tl, this)
        timelineView.projectDir = project.dir
        val tsv = ScrollView(this)
        tsv.addView(timelineView)
        tp.addView(tsv, LinearLayout.LayoutParams(-1, 0, 1f))
        timelinePane = tp
        content.addView(timelinePane, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 4f))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(8), dp(4), dp(8), dp(6))
        row.setBackgroundColor(Color.WHITE)
        input = EditText(this)
        input.hint = "اكتب للوكيل ماذا تريد... / Tell the agent..."
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.maxLines = 4
        input.textSize = 15f
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sendBtn = chip("Send", ACCENT, Color.WHITE) { if (Session.busy) stopTurn() else onSend(null) }
        row.addView(sendBtn, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(6) })
        inputRow = row
        root.addView(row)
        setContentView(root)
        showTab(true)
    }

    private fun showTab(chat: Boolean) {
        chatPane.visibility = if (chat) View.VISIBLE else View.GONE
        inputRow.visibility = if (chat) View.VISIBLE else View.GONE
        timelinePane.visibility = if (chat) View.GONE else View.VISIBLE
        tabChat.background = bg(if (chat) ACCENT else 0xFFE5E7EB.toInt(), 18)
        tabChat.setTextColor(if (chat) Color.WHITE else 0xFF111827.toInt())
        tabTimeline.background = bg(if (!chat) ACCENT else 0xFFE5E7EB.toInt(), 18)
        tabTimeline.setTextColor(if (!chat) Color.WHITE else 0xFF111827.toInt())
        if (!chat) timelineView.invalidate()
    }

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "AI settings")
        m.menu.add(0, 2, 1, "Canvas size")
        m.menu.add(0, 3, 2, "Clear chat")
        m.menu.add(0, 4, 3, "New project")
        m.menu.add(0, 5, 4, "Debug log")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> showSettings()
                2 -> canvasDialog()
                3 -> { resetTurn(); agent.clear(); chatList.removeAllViews() }
                5 -> showDebug()
                4 -> AlertDialog.Builder(this).setTitle("New project?").setMessage("Clears the timeline (Undo can bring it back).")
                    .setPositiveButton("Clear") { _, _ -> resetTurn(); tl.reset(); refreshAll() }.setNegativeButton("Cancel", null).show()
            }
            true
        }
        m.show()
    }

    /** Cancel any running agent turn and clear all in-flight state (used by clear chat / new project). */
    private fun resetTurn() {
        if (Session.busy) { Session.gen++; agent.cancel(); Session.busy = false; Notif.end(Session.app) }
        waiting?.let { chatList.removeView(it) }
        waiting = null
        setBusyUi(false)
        pendingAdded.clear()
        DebugLog.log("state reset (clear chat / new project)")
    }

    private fun canvasDialog() {
        val items = arrayOf("9:16 vertical (720x1280)", "16:9 horizontal (1280x720)", "1:1 square (720x720)", "4:5 portrait (720x900)")
        AlertDialog.Builder(this).setTitle("Canvas").setItems(items) { _, i ->
            tl.snapshot()
            when (i) { 0 -> tl.setCanvas(720, 1280); 1 -> tl.setCanvas(1280, 720); 2 -> tl.setCanvas(720, 720); else -> tl.setCanvas(720, 900) }
            refreshAll()
        }.show()
    }

    private fun addBubble(role: String, text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextIsSelectable(true)
        tv.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        tv.setPadding(dp(12), dp(8), dp(12), dp(8))
        val lp = LinearLayout.LayoutParams(-2, -2)
        lp.topMargin = dp(6)
        lp.leftMargin = dp(4); lp.rightMargin = dp(4)
        when (role) {
            "user" -> { tv.background = bg(0xFFDBEAFE.toInt(), 14); lp.gravity = Gravity.END; tv.textSize = 15f; tv.setTextColor(0xFF111827.toInt()); lp.leftMargin = dp(48) }
            "assistant" -> { tv.background = bg(Color.WHITE, 14); lp.gravity = Gravity.START; tv.textSize = 15f; tv.setTextColor(0xFF111827.toInt()); lp.rightMargin = dp(48) }
            "error" -> { tv.background = bg(0xFFFEE2E2.toInt(), 12); tv.textSize = 13f; tv.setTextColor(0xFF991B1B.toInt()) }
            else -> { tv.textSize = 12f; tv.setTextColor(0xFF6B7280.toInt()) }
        }
        chatList.addView(tv, lp)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun addActionBubble(text: String, vararg actions: Pair<String, () -> Unit>) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(12), dp(8), dp(12), dp(8))
        box.background = bg(0xFFDCFCE7.toInt(), 12)
        val tv = TextView(this)
        tv.text = text; tv.textSize = 13f; tv.setTextColor(0xFF14532D.toInt()); tv.setTextIsSelectable(true)
        box.addView(tv)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        for ((label, f) in actions) row.addView(chip(label, Color.WHITE) { f() }, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = dp(6); it.rightMargin = dp(6) })
        box.addView(row)
        chatList.addView(box, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(6) })
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun toastErr(msg: String) { addBubble("error", msg) }

    // ---------------------------------------------------------------- preview / timeline state
    private fun fitPreview() {
        val bw = previewBox.width
        val bh = previewBox.height
        if (bw <= 0 || bh <= 0) return
        val ar = tl.width.toFloat() / tl.height
        var w = bw
        var h = (bw / ar).toInt()
        if (h > bh) { h = bh; w = (bh * ar).toInt() }
        val lp = preview.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.gravity = Gravity.CENTER; preview.layoutParams = lp }
    }

    private fun fmt(t: Double): String { val m = (t / 60).toInt(); return "%d:%04.1f".format(m, t - m * 60) }

    private fun refreshAll() {
        fitPreview()
        preview.setProject(tl.root.toString())
        refreshTime()
        timelineView.requestLayout()
        timelineView.invalidate()
        undoBtn.alpha = if (tl.canUndo()) 1f else 0.4f
    }

    private fun refreshTime() {
        val d = tl.duration()
        timeLabel.text = fmt(curT) + " / " + fmt(d)
        seek.progress = if (d > 0) Math.min(1000, (curT / d * 1000).toInt()) else 0
        timelineView.playhead = curT
    }

    private fun seekTo(t: Double) {
        curT = Math.max(0.0, Math.min(t, Math.max(tl.duration(), 0.0)))
        preview.showTime(curT)
        refreshTime()
        timelineView.invalidate()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            val t = playStartT + (SystemClock.elapsedRealtime() - playStartMs) / 1000.0
            if (t >= tl.duration()) { seekTo(tl.duration()); stopPlayback(); return }
            curT = t
            preview.showTime(t)
            refreshTime()
            timelineView.followPlayhead()
            timelineView.invalidate()
            handler.postDelayed(this, 33)
        }
    }

    private fun togglePlay() { if (playing) stopPlayback() else startPlayback() }
    private fun startPlayback() {
        if (Session.exporting || tl.duration() <= 0) return
        if (curT >= tl.duration() - 0.05) curT = 0.0
        playing = true
        playBtn.text = "⏸"
        playStartT = curT
        playStartMs = SystemClock.elapsedRealtime()
        audio.play(JSONObject(tl.root.toString()), curT)
        handler.post(tick)
    }
    private fun stopPlayback() { playing = false; playBtn.text = "▶"; audio.stop() }

    // TimelineView callbacks
    override fun onSeek(t: Double) { stopPlayback(); curT = t; preview.showTime(t); refreshTime() }
    override fun onSelect() { timelineView.invalidate() }
    override fun onCommit() { tl.save(); refreshAll() }

    // ---------------------------------------------------------------- timeline actions
    private fun doUndo() {
        stopPlayback()
        if (tl.undo()) { timelineView.selClip = null; refreshAll() } else Toast.makeText(this, "Nothing to undo", Toast.LENGTH_SHORT).show()
    }

    private fun trackTypeMenu() {
        val types = arrayOf("video", "image", "text", "audio")
        AlertDialog.Builder(this).setTitle("Add track").setItems(types) { _, i -> tl.tool("add_track", JSONObject().put("type", types[i])); refreshAll() }.show()
    }

    private fun selected() = timelineView.selClip?.let { tl.findClip(it) }

    private fun deleteSelected() {
        val id = timelineView.selClip ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        tl.tool("delete_clip", JSONObject().put("id", id)); timelineView.selClip = null; refreshAll()
    }

    private fun splitSelected() {
        val id = timelineView.selClip ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        tl.snapshot()
        val n = tl.split(id, curT)
        if (n == null) Toast.makeText(this, "Move the playhead inside the clip", Toast.LENGTH_SHORT).show() else refreshAll()
    }

    private fun duplicateSelected() {
        val id = timelineView.selClip ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        selectLastAdded(tl.tool("duplicate_clip", JSONObject().put("id", id))); refreshAll()
    }

    /** Adds a keyframe for x, y, scale, rot and opacity at the playhead, using the clip's current values. */
    private fun keyframeDialog() {
        val p = selected() ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        val c = p.second
        val u = curT - c.optDouble("start", 0.0)
        if (u < 0 || u > c.optDouble("dur", 0.0)) { Toast.makeText(this, "Move the playhead inside the clip", Toast.LENGTH_SHORT).show(); return }
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(16), dp(8), dp(16), dp(8))
        val defs = linkedMapOf("x" to 0.5, "y" to 0.5, "scale" to 1.0, "rot" to 0.0, "opacity" to 1.0)
        val fields = LinkedHashMap<String, EditText>()
        for ((k, d) in defs) {
            val tv = TextView(this); tv.text = "$k (blank = leave alone)"; tv.textSize = 12f; col.addView(tv)
            val e = EditText(this); e.setSingleLine(true)
            e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            val cur = kfValue(c, k, u) ?: (if (c.has(k)) c.optDouble(k) else d)
            e.setText(cur.toString()); col.addView(e); fields[k] = e
        }
        val ease = arrayOf("inout", "in", "out", "linear", "hold")
        AlertDialog.Builder(this).setTitle("Keyframe at %.2fs".format(u)).setView(ScrollView(this).also { it.addView(col) })
            .setPositiveButton("Add") { _, _ ->
                tl.snapshot()
                val kf = c.optJSONObject("kf") ?: JSONObject()
                for ((k, e) in fields) {
                    val v = e.text.toString().toDoubleOrNull() ?: continue
                    val old = kf.optJSONArray(k) ?: org.json.JSONArray()
                    val list = ArrayList<JSONObject>()
                    // first keyframe of a property also pins the current value at the clip start so the move begins there
                    for (i in 0 until old.length()) { val o = old.getJSONObject(i); if (Math.abs(o.optDouble("t") - u) > 0.04) list.add(o) }
                    if (list.isEmpty() && u > 0.05) list.add(JSONObject().put("t", 0.0).put("v", if (c.has(k)) c.optDouble(k) else defs[k]!!).put("e", "inout"))
                    list.add(JSONObject().put("t", Math.round(u * 100) / 100.0).put("v", v).put("e", "inout"))
                    list.sortBy { it.optDouble("t") }
                    kf.put(k, org.json.JSONArray(list))
                }
                c.put("kf", kf); tl.save(); refreshAll()
            }
            .setNeutralButton("Clear all") { _, _ -> tl.snapshot(); c.remove("kf"); tl.save(); refreshAll() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toggleMute() {
        val tid = timelineView.selTrack ?: run { Toast.makeText(this, "Tap a track name first", Toast.LENGTH_SHORT).show(); return }
        val t = tl.track(tid) ?: return
        tl.snapshot()
        t.put("muted", !t.optBoolean("muted", false)); tl.save(); refreshAll()
    }

    private fun addTextDialog() {
        val e = EditText(this)
        e.hint = "Text"
        e.setPadding(dp(16), dp(12), dp(16), dp(12))
        AlertDialog.Builder(this).setTitle("New text").setView(e).setPositiveButton("Add") { _, _ ->
            val s = e.text.toString().trim()
            if (s.isNotEmpty()) {
                val r = tl.tool("add_clip", JSONObject().put("track", "text").put("text", s).put("start", curT).put("dur", 3.0).put("anim", "fade"))
                selectLastAdded(r); refreshAll()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun selectLastAdded(res: String) {
        val m = Regex("clip (c\\d+)").find(res) ?: return
        timelineView.selClip = m.groupValues[1]
        tl.findClip(m.groupValues[1])?.let { timelineView.selTrack = it.first.optString("id") }
    }

    private fun editSelected() {
        val p = selected() ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        val c = p.second
        val type = clipKind(p.first, c)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(8), dp(16), dp(8))
        val fields = LinkedHashMap<String, EditText>()
        fun field(key: String, label: String, multiline: Boolean = false) {
            val tv = TextView(this); tv.text = label; tv.textSize = 12f
            col.addView(tv)
            val e = EditText(this)
            e.setText(if (c.has(key)) c.opt(key).toString() else "")
            if (multiline) { e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE } else e.setSingleLine(true)
            col.addView(e); fields[key] = e
        }
        if (type == "text") { field("text", "Text", true); field("size", "Size (px)"); field("color", "Color (#rrggbb)"); field("bg", "Background (#aarrggbb, optional)"); field("stroke", "Outline width (px)"); field("strokeColor", "Outline color"); field("align", "Align: left, center, right"); field("y", "Vertical position 0-1") }
        if (type == "image") { field("fit", "Fit: cover (crop) or contain"); field("kbz0", "Ken-burns zoom start (1 = none)"); field("kbz1", "Ken-burns zoom end (e.g. 1.2)"); field("kbx0", "Pan x start (-0.1..0.1)"); field("kbx1", "Pan x end"); field("kby0", "Pan y start"); field("kby1", "Pan y end") }
        if (type == "video") { field("in", "Trim: start inside the file (s)"); field("speed", "Speed 0.25-4"); field("volume", "Volume 0-1"); field("fit", "Fit: cover or contain") }
        if (type == "audio") { field("in", "Start inside the file (s)"); field("volume", "Volume 0-1") }
        field("rot", "Rotation (degrees)"); field("opacity", "Opacity 0-1")
        field("anim", "Animation: none, fade, zoom, slide-up, slide-left, pop")
        field("trans", "Transition in: none, fade, slide-left, slide-right, slide-up, slide-down, zoom-in, zoom-out, wipe-right, wipe-left, wipe-down, wipe-up, circle"); field("transDur", "Transition seconds")
        if (type != "audio") { field("filter", "Filter: none, bw, warm, cool, vivid, fade, cinema, sepia"); field("bright", "Brightness -1..1"); field("contrast", "Contrast 0..2 (1 = normal)"); field("sat", "Saturation 0..2 (1 = normal)") }
        field("start", "Start (s)"); field("dur", "Duration (s)")
        val sv = ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("Edit clip").setView(sv).setPositiveButton("Save") { _, _ ->
            tl.snapshot()
            for ((k, e) in fields) {
                val v = e.text.toString().trim()
                if (v.isEmpty()) { if (k == "bg") c.remove("bg"); continue }
                val numeric = k in listOf("size", "y", "volume", "start", "dur", "in", "speed", "kbz0", "kbz1", "kbx0", "kbx1", "kby0", "kby1", "rot", "opacity", "transDur", "bright", "contrast", "sat", "stroke")
                if (numeric) { val d = v.toDoubleOrNull(); if (d != null) c.put(k, d) } else c.put(k, v)
            }
            if (c.optDouble("dur", 0.0) < 0.2) c.put("dur", 0.2)
            if (type == "video" || type == "audio") clampMediaDur(c)
            tl.save(); refreshAll()
        }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- media picking
    private fun pick(kind: String) {
        pickKind = kind
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = when (kind) { "video" -> "video/*"; "image" -> "image/*"; else -> "audio/*" }
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(Intent.createChooser(i, "Add $kind"), 7)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7 || resultCode != RESULT_OK || data == null) return
        val kind = pickKind
        val uris = ArrayList<Uri>()
        data.data?.let { uris.add(it) }
        val cd = data.clipData
        if (cd != null) for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri)
        Toast.makeText(this, "Importing…", Toast.LENGTH_SHORT).show()
        Thread {
            val added = ArrayList<String>()
            for (u in uris.distinct()) {
                try {
                    var name = "file_" + System.currentTimeMillis()
                    contentResolver.query(u, null, null, null, null)?.use { c ->
                        val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && ix >= 0) name = c.getString(ix) ?: name
                    }
                    name = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    var dest = File(project.dir, "assets/$name")
                    dest.parentFile?.mkdirs()
                    contentResolver.openInputStream(u)?.use { ins -> dest.outputStream().use { ins.copyTo(it) } }
                    if (kind == "image") dest = shrinkImage(dest)
                    added.add("assets/" + dest.name)
                } catch (e: Throwable) {
                    runOnUiThread { addBubble("error", "Import failed: ${e.message}") }
                }
            }
            runOnUiThread {
                var start = curT
                for (src in added) {
                    val f = project.resolve(src) ?: continue
                    val mi = Media.info(f)
                    val a = JSONObject().put("track", kind).put("kind", kind).put("src", src).put("start", start)
                    val dur = mi.optDouble("duration", 0.0)
                    if (dur > 0) { a.put("srcDur", dur); a.put("dur", dur) } else a.put("dur", 3.0)
                    if (mi.optBoolean("hasAudio", false)) a.put("hasAudio", true)
                    
                    val r = tl.tool("add_clip", a)
                    selectLastAdded(r)
                    start += a.optDouble("dur", 3.0)
                    pendingAdded.add(src)
                }
                refreshAll()
                if (added.isNotEmpty()) addBubble("tool", "Added: " + added.joinToString(", "))
            }
        }.start()
    }

    private fun shrinkImage(f: File): File {
        val op = BitmapFactory.Options()
        op.inJustDecodeBounds = true
        BitmapFactory.decodeFile(f.absolutePath, op)
        val maxSide = Math.max(op.outWidth, op.outHeight)
        if (maxSide <= 1700 && f.length() < 1_500_000) return f
        var ss = 1
        while (maxSide / (ss * 2) >= 1500) ss *= 2
        val o2 = BitmapFactory.Options(); o2.inSampleSize = ss
        var bmp = BitmapFactory.decodeFile(f.absolutePath, o2) ?: return f
        // keep EXIF orientation by baking it in
        try {
            val ex = android.media.ExifInterface(f.absolutePath)
            val m = android.graphics.Matrix()
            when (ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                else -> {}
            }
            if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } catch (_: Throwable) {}
        val out = File(f.parentFile, f.nameWithoutExtension + "_s.jpg")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
        if (out.absolutePath != f.absolutePath) f.delete()
        return out
    }

    // ---------------------------------------------------------------- chat
    private fun setBusyUi(b: Boolean) {
        sendBtn.text = if (b) "Stop" else "Send"
        sendBtn.background = bg(if (b) 0xFFDC2626.toInt() else ACCENT, 18)
    }

    private fun stopTurn() {
        Session.gen++
        agent.cancel()
        Session.busy = false
        Notif.end(Session.app)
        waiting?.let { chatList.removeView(it) }
        waiting = null
        setBusyUi(false)
        DebugLog.log("turn stopped by user")
        addBubble("tool", "⏹ Stopped. Your project is unchanged except for steps that already finished.")
    }

    private fun onSend(retryText: String?) {
        val text = (retryText ?: input.text.toString()).trim()
        if (text.isEmpty()) return
        if (Session.busy) { Toast.makeText(this, "The agent is still working. Press Stop first.", Toast.LENGTH_SHORT).show(); return }
        if (prefs.apiKey.isEmpty() || prefs.model.isEmpty() || prefs.baseUrl.isEmpty()) { showSettings(); return }
        lastUserText = text
        var msg = text
        if (pendingAdded.isNotEmpty()) {
            msg = "[Files the user just added to the project: ${pendingAdded.joinToString(", ")}]\n$text"
        }
        val sentAdded = ArrayList(pendingAdded)
        pendingAdded.clear()
        val resume = retryText != null && agent.canResume()
        if (retryText == null) { input.setText(""); addBubble("user", text) }
        val gen = ++Session.gen
        Session.busy = true
        Session.status = "💭 starting…"
        Session.startedAt = System.currentTimeMillis()
        setBusyUi(true)
        Notif.begin(Session.app, "Agent is working…")
        DebugLog.log("turn start gen=$gen resume=$resume text=${text.take(80)}")
        val w = addBubble("tool", Session.status)
        waiting = w
        val ag = agent
        // watchdog: a turn can never run (or stay silent) longer than 12 minutes
        Session.main.postDelayed({
            if (Session.gen == gen && Session.busy) {
                ag.cancel()
                finishTurn(gen, text, sentAdded, null, java.io.IOException("the turn took longer than 12 minutes and was stopped"))
            }
        }, 12 * 60 * 1000L)
        Thread {
            var reply: String? = null
            var err: Throwable? = null
            try { reply = if (resume) ag.resume() else ag.send(msg) } catch (e: Throwable) { err = e }
            Session.main.post { finishTurn(gen, text, sentAdded, reply, err) }
        }.start()
    }

    /** Main thread. Every turn ends here with either a reply or an error message. */
    private fun finishTurn(gen: Int, text: String, sentAdded: List<String>, reply: String?, err: Throwable?) {
        if (gen != Session.gen) return        // stopped or superseded
        Session.gen++                          // closes the watchdog for this turn
        Session.busy = false
        Notif.end(Session.app)
        val ui = Session.ui
        if (ui != null) ui.showTurnResult(text, sentAdded, reply, err)
        val bg = ui == null || !Session.foreground
        if (bg) {
            if (err != null) Notif.result(Session.app, "ReelCode: error", (err.message ?: err.javaClass.simpleName))
            else Notif.result(Session.app, "ReelCode: done", (reply ?: "").ifBlank { "The agent finished." })
        }
    }

    fun showTurnResult(text: String, sentAdded: List<String>, reply: String?, e: Throwable?) {
        waiting?.let { chatList.removeView(it) }
        waiting = null
        setBusyUi(false)
        if (e == null) {
            val r = (reply ?: "").trim()
            if (r.isNotEmpty()) addBubble("assistant", r) else addBubble("error", "The agent finished without any text. The timeline may have changed: check it. (see ⋯ > Debug log)")
            return
        }
        if (e is Agent.CancelledException) return
        DebugLog.log("turn error: ${e.javaClass.simpleName}: ${e.message}")
        pendingAdded.addAll(0, sentAdded)
        val timeout = e is java.net.SocketTimeoutException || (e.message ?: "").contains("timeout", true) || (e.message ?: "").contains("took longer")
        val ar = if (timeout) "انتهت مهلة الاتصال بالنموذج. تأكد من الإنترنت أو جرّب نموذجاً أسرع، ثم اضغط إعادة المحاولة. المشروع محفوظ."
        else if (e is HttpStatusException && e.code == 429) "المزوّد يحدّ عدد الطلبات (429). انتظر قليلاً ثم اضغط إعادة المحاولة، سيكمل من حيث توقف دون تكرار."
        else if (e is Agent.EmptyReplyException) "النموذج أرسل رداً فارغاً. جرّب إعادة المحاولة أو نموذجاً آخر."
        else "حدث خطأ أثناء الاتصال بالنموذج. المشروع محفوظ."
        addActionBubble("$ar\n(${e.javaClass.simpleName}: ${e.message})", "إعادة المحاولة / Retry" to { onSend(text) }, "Debug log" to { showDebug() })
    }

    private fun showDebug() {
        val tv = TextView(this)
        tv.text = DebugLog.dump().ifEmpty { "(empty)" }
        tv.setTextIsSelectable(true); tv.textSize = 10f
        tv.setPadding(dp(10), dp(8), dp(10), dp(8))
        val sv = ScrollView(this); sv.addView(tv)
        sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        AlertDialog.Builder(this).setTitle("Debug log").setView(sv)
            .setPositiveButton("Copy") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", DebugLog.dump()))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ -> DebugLog.clear() }
            .setNegativeButton("Close", null).show()
    }

    override fun say(text: String) { runOnUiThread { addBubble("tool", text) } }
    override fun progress(text: String) { Session.status = text; Session.main.post { waiting?.text = text }; Notif.update(Session.app, text) }

    // ---------------------------------------------------------------- Host.exec
    override fun exec(name: String, args: JSONObject): String {
        val latch = CountDownLatch(1)
        var result = "error: timed out"
        if (name == "render_video") {
            Session.main.post { startExport(args.optString("name", "reel")) { r -> result = r; latch.countDown() } }
            latch.await(30, TimeUnit.MINUTES)
            return result
        }
        Session.main.post {
            try {
                stopPlayback()
                result = tl.tool(name, args)
                if (name != "get_timeline") refreshAll()
            } catch (e: Throwable) { result = "error: ${e.javaClass.simpleName}: ${e.message}" }
            latch.countDown()
        }
        latch.await(30, TimeUnit.SECONDS)
        return result
    }

    // ---------------------------------------------------------------- export
    private fun startExportUi() {
        if (Session.exporting) { exporter.cancel(); return }
        startExport("reel_" + (System.currentTimeMillis() / 1000)) { }
    }

    private fun pickAudioSpec(): AudioSpec? {
        val tracks = tl.tracks()
        var fallback: AudioSpec? = null
        for (type in listOf("audio", "video")) {
            for (i in 0 until tracks.length()) {
                val tr = tracks.getJSONObject(i)
                if (tr.optString("type") != type || tr.optBoolean("muted", false)) continue
                val cs = tr.getJSONArray("clips")
                for (j in 0 until cs.length()) {
                    val c = cs.getJSONObject(j)
                    if (clipKind(tr, c) == "image" || c.optDouble("speed", 1.0) != 1.0) continue
                    val f = project.resolve(c.optString("src")) ?: continue
                    if (!f.exists()) continue
                    if (type == "video" && !c.optBoolean("hasAudio", false)) continue
                    return AudioSpec(f, (c.optDouble("in", 0.0) * 1_000_000).toLong(), (c.optDouble("start", 0.0) * 1_000_000).toLong(), (c.optDouble("dur", 0.0) * 1_000_000).toLong())
                }
            }
        }
        return fallback
    }

    private fun startExport(rawName: String, finish: (String) -> Unit) {
        if (Session.exporting) { finish("error: already exporting"); return }
        if (tl.duration() <= 0.0) { finish("error: timeline is empty"); addBubble("error", "Timeline is empty."); return }
        stopPlayback()
        Session.exporting = true
        exportBtn.text = "Cancel"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val name = rawName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "reel" }
        val tmp = File(project.outDir, "$name.mp4")
        val snap = JSONObject(tl.root.toString())
        val spec = pickAudioSpec()
        val progLine = addBubble("tool", "Exporting 0%")
        Notif.begin(Session.app, "Exporting video 0%")
        DebugLog.log("export start ${snap.optInt("width")}x${snap.optInt("height")} dur=${tl.duration()}")
        var lastPct = -1
        exporter.start(snap, tmp, spec, { f, total ->
            val pct = f * 100 / Math.max(1, total)
            progLine.text = "Exporting $pct%"
            if (pct != lastPct && pct % 5 == 0) { lastPct = pct; Notif.update(Session.app, "Exporting video $pct%") }
        }) { res ->
            Notif.end(Session.app)
            DebugLog.log("export finished: " + res.take(160))
            Session.exporting = false
            exportBtn.text = "Export"
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            chatList.removeView(progLine)
            if (!res.startsWith("ok:")) {
                addBubble("error", res)
                if (!Session.foreground) Notif.result(Session.app, "ReelCode: export failed", res)
                finish(res)
            } else {
                val stats = res.substringAfter('|')
                Notif.begin(Session.app, "Saving to Gallery…")
                Thread {
                    val saved = saveToGallery(tmp, name)
                    Notif.end(Session.app)
                    Session.main.post {
                        val where = saved.first
                        if (!Session.foreground) Notif.result(Session.app, "ReelCode: video saved", "Saved to $where. Tap to open.", saved.second)
                        addActionBubble("✅ تم الحفظ في المعرض / Saved to Gallery: $where\n$stats",
                            "Open" to { openVideo(saved.second) }, "Share" to { shareVideo(saved.second) })
                        Toast.makeText(this, "Saved: $where", Toast.LENGTH_LONG).show()
                        finish("ok: saved to gallery at $where. $stats")
                    }
                }.start()
            }
        }
    }

    /** Returns (human location, content uri or null). */
    private fun saveToGallery(src: File, name: String): Pair<String, Uri?> {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues()
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
                cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ReelCode")
                cv.put(MediaStore.Video.Media.IS_PENDING, 1)
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
                    val done = ContentValues(); done.put(MediaStore.Video.Media.IS_PENDING, 0)
                    contentResolver.update(uri, done, null, null)
                    src.delete()
                    return Pair("Movies/ReelCode/$name.mp4", uri)
                }
            } else if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < 23) {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "ReelCode")
                dir.mkdirs()
                val out = File(dir, "$name.mp4")
                src.inputStream().use { i -> out.outputStream().use { i.copyTo(it) } }
                val latch = CountDownLatch(1)
                var uri: Uri? = null
                MediaScannerConnection.scanFile(this, arrayOf(out.absolutePath), arrayOf("video/mp4")) { _, u -> uri = u; latch.countDown() }
                latch.await(5, TimeUnit.SECONDS)
                src.delete()
                return Pair("Movies/ReelCode/$name.mp4", uri)
            }
        } catch (e: Throwable) {
            return Pair("(gallery save failed: ${e.message}) app folder: ${src.absolutePath}", null)
        }
        return Pair("app folder only (allow storage permission to see it in Gallery): ${src.absolutePath}", null)
    }

    private fun openVideo(u: Uri?) {
        if (u == null) { Toast.makeText(this, "Open it from Gallery > Movies/ReelCode", Toast.LENGTH_LONG).show(); return }
        try {
            val i = Intent(Intent.ACTION_VIEW); i.setDataAndType(u, "video/mp4"); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(i)
        } catch (e: Throwable) { Toast.makeText(this, "No video player found", Toast.LENGTH_LONG).show() }
    }

    private fun shareVideo(u: Uri?) {
        if (u == null) { Toast.makeText(this, "Share it from Gallery", Toast.LENGTH_LONG).show(); return }
        try {
            val i = Intent(Intent.ACTION_SEND); i.type = "video/mp4"; i.putExtra(Intent.EXTRA_STREAM, u); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share"))
        } catch (e: Throwable) { Toast.makeText(this, "Share failed", Toast.LENGTH_LONG).show() }
    }

    // ---------------------------------------------------------------- settings
    private fun showSettings() {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(8), dp(16), dp(8))
        fun field(label: String, value: String, pw: Boolean): EditText {
            val tv = TextView(this); tv.text = label; tv.textSize = 12f
            col.addView(tv)
            val e = EditText(this)
            e.setText(value); e.setSingleLine(true)
            e.inputType = if (pw) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            col.addView(e)
            return e
        }
        val base = field("Base URL (OpenAI compatible)", prefs.baseUrl, false)
        val key = field("API key", prefs.apiKey, true)
        val model = field("Model", prefs.model, false)
        val fetch = chip("Fetch models") {}
        fetch.setOnClickListener {
            prefs.baseUrl = base.text.toString(); prefs.apiKey = key.text.toString()
            fetch.isEnabled = false
            Thread {
                try {
                    val list = Http.listModels(prefs.baseUrl, prefs.apiKey)
                    runOnUiThread {
                        fetch.isEnabled = true
                        if (list.isEmpty()) { Toast.makeText(this, "No models returned", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                        AlertDialog.Builder(this).setTitle("${list.size} models").setItems(list.toTypedArray()) { _, which -> model.setText(list[which]) }.show()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { fetch.isEnabled = true; Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }
        col.addView(fetch, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = dp(8) })
        val sv = ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("AI provider").setView(sv)
            .setPositiveButton("Save") { _, _ -> prefs.baseUrl = base.text.toString(); prefs.apiKey = key.text.toString(); prefs.model = model.text.toString() }
            .setNegativeButton("Cancel", null).show()
    }
}
