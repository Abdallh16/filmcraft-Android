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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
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
    private lateinit var overlay: PreviewOverlay
    private lateinit var toolsAdd: LinearLayout
    private lateinit var toolsClip: LinearLayout
    private var onTimelineTab = true
    private var full = false
    private lateinit var chatSheet: LinearLayout
    private lateinit var fab: TextView
    private lateinit var canvasBtn: TextView
    private lateinit var contentBox: FrameLayout
    private lateinit var undoBtn: TextView
    private lateinit var redoBtn: TextView
    private lateinit var exportBtn: TextView

    private var curT = 0.0
    private var playing = false
    private var playStartMs = 0L
    private var playStartT = 0.0
    private var waiting: TextView? = null
    private var lastUserText = ""
    private var pickKind = ""
    private val pendingAdded = ArrayList<String>()
    private val ACCENT = 0xFF3B82F6.toInt()
    private val C_BG = 0xFF0E1014.toInt()
    private val C_BAR = 0xFF15181E.toInt()
    private val C_CARD = 0xFF1E222B.toInt()
    private val C_TXT = 0xFFE5E7EB.toInt()
    private val C_DIM = 0xFF8B93A1.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, radius: Int): GradientDrawable {
        val g = GradientDrawable(); g.setColor(color); g.cornerRadius = dp(radius).toFloat(); return g
    }

    private fun chip(label: String, fill: Int = 0xFF262B35.toInt(), textColor: Int = 0xFFE5E7EB.toInt(), f: () -> Unit): TextView {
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
        try { Safety.cleanupPublic(applicationContext) } catch (_: Throwable) {}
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
        if (agent.unfinished() && !Session.busy) Session.main.postDelayed({ autoResume("restart") }, 1500)
        if (prefs.apiKey.isEmpty() || prefs.model.isEmpty()) addBubble("tool", "افتح ⋯ ثم الإعدادات لإدخال الرابط والمفتاح والنموذج.\nOpen ⋯ > Settings to set base URL, key and model.")
    }

    private var autoCount = -1
    private var autoTries = 0
    /** Continues an interrupted request by itself (network back, app restarted). Gives up after 3 tries that made no progress. */
    fun autoResume(why: String) {
        if (Session.busy || !agent.unfinished() || prefs.apiKey.isEmpty() || prefs.model.isEmpty() || Session.ui !== this) return
        val c = agent.journal.count()
        if (c == autoCount) autoTries++ else { autoTries = 0; autoCount = c }
        if (autoTries >= 3) { DebugLog.log("auto resume gave up (no progress)"); return }
        DebugLog.log("auto resume ($why) after $c steps")
        addBubble("tool", "\u21BB \u0627\u0633\u062A\u0643\u0645\u0627\u0644 \u0627\u0644\u0639\u0645\u0644 \u062A\u0644\u0642\u0627\u0626\u064A\u0627\u064B / Resuming automatically ($why), $c steps already done")
        onSend(agent.journal.goal)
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
        root.setBackgroundColor(C_BG)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(6), dp(8), dp(6))
        bar.setBackgroundColor(C_BG)
        bar.addView(chip("\u2039") { leaveToProjects() }, LinearLayout.LayoutParams(-2, -2))
        bar.addView(chip("?") { showSkills() }, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(6) })
        canvasBtn = TextView(this)
        canvasBtn.textSize = 14f; canvasBtn.setTextColor(C_TXT); canvasBtn.gravity = Gravity.CENTER; canvasBtn.setSingleLine(true)
        canvasBtn.setOnClickListener { canvasDialog() }
        bar.addView(canvasBtn, LinearLayout.LayoutParams(0, -2, 1f))
        lateinit var more: TextView
        more = chip("\u22EF") { showMenu(more) }
        bar.addView(more, LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = dp(6) })
        exportBtn = chip("\u21EA", ACCENT, Color.WHITE) { startExportUi() }
        bar.addView(exportBtn, LinearLayout.LayoutParams(-2, -2))
        undoBtn = chip("\u21B6") { doUndo() }
        redoBtn = chip("\u21B7") { doRedo() }
        root.addView(bar)

        previewBox = FrameLayout(this)
        previewBox.setBackgroundColor(Color.BLACK)
        preview = PreviewView(this, project.dir) { msg -> toastErr(msg) }
        previewBox.addView(preview, FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER))
        overlay = PreviewOverlay(this, tl, { curT }, { timelineView.selClip },
            { id -> pickFromPreview(id) },
            { preview.setProject(tl.root.toString()); timelineView.invalidate() },
            { tl.save(); refreshAll() })
        previewBox.addView(overlay, FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER))
        val fsBtn = chip("\u26F6") { toggleFull() }
        previewBox.addView(fsBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).also { it.rightMargin = dp(8); it.bottomMargin = dp(8) })
        previewBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitPreview() }
        root.addView(previewBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 5f))

        val tr = LinearLayout(this)
        tr.orientation = LinearLayout.HORIZONTAL
        tr.gravity = Gravity.CENTER_VERTICAL
        tr.setPadding(dp(10), dp(2), dp(10), dp(2))
        tr.setBackgroundColor(C_BG)
        seek = SeekBar(this)
        timeLabel = TextView(this)
        timeLabel.textSize = 12f; timeLabel.setTextColor(C_DIM); timeLabel.text = "0.00 / 0.00"
        tr.addView(timeLabel, LinearLayout.LayoutParams(0, -2, 1.2f))
        tr.addView(chip("\u23EE") { stopPlayback(); seekTo(0.0) })
        playBtn = chip("\u25B6", ACCENT, Color.WHITE) { togglePlay() }
        tr.addView(playBtn, LinearLayout.LayoutParams(dp(52), -2).also { it.leftMargin = dp(6); it.rightMargin = dp(6) })
        tr.addView(chip("\u23ED") { stopPlayback(); seekTo(tl.duration()) })
        tr.addView(chip("\u2699") { canvasDialog() }, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(10) })
        tr.addView(View(this), LinearLayout.LayoutParams(0, 1, 0.4f))
        tr.addView(undoBtn); tr.addView(redoBtn, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(6) })
        root.addView(tr)

        val content = FrameLayout(this)
        // chat pane
        chatScroll = ScrollView(this)
        chatList = LinearLayout(this)
        chatList.orientation = LinearLayout.VERTICAL
        chatList.setPadding(dp(10), dp(4), dp(10), dp(8))
        chatScroll.addView(chatList)
        chatPane = chatScroll
        // timeline pane
        val tp = LinearLayout(this)
        tp.orientation = LinearLayout.VERTICAL
        timelineView = TimelineView(this, tl, this)
        timelineView.projectDir = project.dir
        val tsv = ScrollView(this)
        tsv.addView(timelineView)
        tp.addView(tsv, LinearLayout.LayoutParams(-1, 0, 1f))
        tp.setBackgroundColor(C_BG)
        timelinePane = tp
        content.addView(timelinePane, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 4f))
        contentBox = content

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(8), dp(4), dp(8), dp(6))
        row.setBackgroundColor(C_BAR)
        input = EditText(this)
        input.hint = "اكتب للوكيل ماذا تريد... / Tell the agent..."
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.maxLines = 4
        input.textSize = 15f; input.setTextColor(C_TXT); input.setHintTextColor(C_DIM); input.background = bg(C_CARD, 20); input.setPadding(dp(14), dp(8), dp(14), dp(8))
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val attach = chip("📎") {}
        attach.setOnClickListener {
            val pm = PopupMenu(this, attach)
            pm.menu.add(0, 1, 0, "Image"); pm.menu.add(0, 2, 1, "Video"); pm.menu.add(0, 3, 2, "Audio / music"); pm.menu.add(0, 4, 3, "File (any type)")
            pm.setOnMenuItemClickListener { pick(when (it.itemId) { 1 -> "image"; 2 -> "video"; 4 -> "file"; else -> "audio" }); true }
            pm.show()
        }
        row.addView(attach, 0, LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = dp(6) })
        sendBtn = chip("Send", ACCENT, Color.WHITE) { if (Session.busy) stopTurn() else onSend(null) }
        row.addView(sendBtn, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(6) })
        inputRow = row
        // bottom toolbar: navigation on the left, tools (or clip actions when a clip is selected) scrolling on the right
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.setBackgroundColor(C_BAR)
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        val holder = FrameLayout(this)
        toolsAdd = toolRow(); toolsClip = toolRow()
        toolsAdd.addView(tool("\uD83C\uDFAC", "فيديو") { pick("video") })
        toolsAdd.addView(tool("\uD83D\uDDBC", "صورة") { pick("image") })
        toolsAdd.addView(tool("T", "نص") { addTextDialog() })
        toolsAdd.addView(tool("\u266A", "صوت") { pick("audio") })
        toolsAdd.addView(tool("CC", "ترجمة") { captionsDialog() })
        toolsAdd.addView(tool("Aa", "خطوط") { fontListDialog() })
        toolsAdd.addView(tool("\uD83D\uDCE6", "حزم") { packsDialog() })
        toolsAdd.addView(tool("\uD83E\uDDEA", "اختبار") { selfTest() })
        toolsAdd.addView(tool("\u2630", "الطبقات") { showLayers() })
        toolsAdd.addView(tool("</>", "كود") { showCodeDialog() })
        toolsAdd.addView(tool("\u2795", "مسار") { trackTypeMenu() })
        toolsAdd.addView(tool("\uD83D\uDD07", "كتم") { toggleMute() })
        toolsAdd.addView(tool("\u2796", "تصغير") { timelineView.pps = Math.max(20f, timelineView.pps / 1.4f); timelineView.invalidate() })
        toolsAdd.addView(tool("\u2795", "تكبير") { timelineView.pps = Math.min(400f, timelineView.pps * 1.4f); timelineView.invalidate() })
        toolsClip.addView(tool("\u270E", "تعديل") { editSelected() })
        toolsClip.addView(tool("\uD83D\uDD0A", "الصوت") { quickVolume() })
        toolsClip.addView(tool("\u2702", "تقسيم") { splitSelected() })
        toolsClip.addView(tool("2\u00D7", "نسخ") { duplicateSelected() })
        toolsClip.addView(tool("\u21C4", "تبديل") { val p = selected(); if (p == null) Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show() else if (clipKind(p.first, p.second) in listOf("image", "video", "audio")) showReplace(p.second.optString("id")) else Toast.makeText(this, "التبديل للصور والفيديو والصوت فقط", Toast.LENGTH_SHORT).show() })
        toolsClip.addView(tool("\u25C6", "حركة") { keyframeDialog() })
        toolsClip.addView(tool("\uD83D\uDDD1", "حذف") { deleteSelected() })
        toolsClip.addView(tool("\u2715", "تم") { timelineView.selClip = null; timelineView.invalidate(); updateTools() })
        holder.addView(toolsAdd); holder.addView(toolsClip)
        hs.addView(holder)
        bottom.addView(hs, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bottom)
        // floating chat: a button over the editor opens a bottom sheet; closing it only hides it, the agent turn keeps running
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))
        val sheet = LinearLayout(this)
        sheet.orientation = LinearLayout.VERTICAL
        sheet.background = bg(C_BG, 16)
        sheet.elevation = dp(12).toFloat()
        val hd = LinearLayout(this); hd.gravity = Gravity.CENTER_VERTICAL; hd.setPadding(dp(14), dp(6), dp(8), dp(6))
        val ht = TextView(this); ht.text = "\uD83D\uDCAC الوكيل / Agent"; ht.setTextColor(C_TXT); ht.textSize = 16f; ht.setTypeface(null, Typeface.BOLD)
        hd.addView(ht, LinearLayout.LayoutParams(0, -2, 1f))
        hd.addView(chip("\u2715") { showTab(false) })
        sheet.addView(hd)
        sheet.addView(chatPane, LinearLayout.LayoutParams(-1, 0, 1f))
        sheet.addView(inputRow)
        sheet.visibility = View.GONE
        chatSheet = sheet
        frame.addView(sheet, FrameLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.66).toInt(), Gravity.BOTTOM))
        fab = TextView(this)
        fab.text = "\uD83D\uDCAC"; fab.textSize = 24f; fab.gravity = Gravity.CENTER; fab.background = bg(ACCENT, 40); fab.elevation = dp(8).toFloat()
        fab.setOnClickListener { showTab(true) }
        frame.addView(fab, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).also { it.rightMargin = dp(14); it.bottomMargin = dp(86) })
        setContentView(frame)
        onTimelineTab = true
        showTab(false)
    }

    private fun toggleFull() {
        full = !full
        val lp = previewBox.layoutParams as LinearLayout.LayoutParams
        lp.weight = if (full) 11f else 5f
        previewBox.layoutParams = lp
        contentBox.visibility = if (full) View.GONE else View.VISIBLE
    }

    private fun showTab(chat: Boolean) {
        chatSheet.visibility = if (chat) View.VISIBLE else View.GONE
        fab.visibility = if (chat) View.GONE else View.VISIBLE
        if (chat) { chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) } } else {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            timelineView.invalidate()
        }
        updateTools()
    }

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "AI settings")
        m.menu.add(0, 2, 1, "Canvas size")
        m.menu.add(0, 3, 2, "Clear chat")
        m.menu.add(0, 4, 3, "New project")
        m.menu.add(0, 5, 4, "Debug log")
        m.menu.add(0, 6, 1, "Skills")
        m.menu.add(0, 7, 5, "Layers")
        m.menu.add(0, 9, 5, "Sources / المصادر")
        m.menu.add(0, 10, 5, "Library / المكتبة")
        m.menu.add(0, 11, 6, "Open-source credits")
        m.menu.add(0, 8, 6, "Copy timeline JSON (for bug reports)")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> showSettings()
                2 -> canvasDialog()
                6 -> showSkills()
                7 -> showLayers()
                9 -> showSources()
                10 -> showLibrary("")
                11 -> showCredits()
                8 -> { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("timeline", tl.root.toString(2))); Toast.makeText(this, "Timeline JSON copied", Toast.LENGTH_SHORT).show() }
                3 -> { resetTurn(); agent.clear(); chatList.removeAllViews() }
                5 -> showDebug()
                4 -> AlertDialog.Builder(this).setTitle("New project?").setMessage("Clears the timeline (Undo can bring it back).")
                    .setPositiveButton("Clear") { _, _ -> resetTurn(); agent.clearPlan(); tl.reset(); refreshAll() }.setNegativeButton("Cancel", null).show()
            }
            true
        }
        m.show()
    }

    /** Cancel any running agent turn and clear all in-flight state (used by clear chat / new project). */
    private fun resetTurn() {
        agent.journal.finish()
        if (Session.busy) { Session.gen++; agent.cancel(); Session.busy = false; Notif.end(Session.app) }
        waiting?.let { chatList.removeView(it) }
        waiting = null
        setBusyUi(false)
        pendingAdded.clear()
        DebugLog.log("state reset (clear chat / new project)")
    }

    private fun canvasDialog() {
        val ratios = arrayOf("9:16", "16:9", "1:1", "4:5", "3:4", "4:3", "21:9", "Custom…")
        val ress = arrayOf("360 (light)", "480", "720 (default)", "1080 (heavy on this phone)")
        val resVals = intArrayOf(360, 480, 720, 1080)
        var ri = 0; var si = 2
        val box = LinearLayout(this); box.orientation = LinearLayout.VERTICAL; box.setPadding(dp(16), dp(8), dp(16), dp(0))
        val t1 = TextView(this); t1.text = "Aspect ratio"; box.addView(t1)
        val sp1 = android.widget.Spinner(this); sp1.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ratios); box.addView(sp1)
        val custom = EditText(this); custom.hint = "W:H, e.g. 5:7"; custom.visibility = View.GONE; box.addView(custom)
        val t2 = TextView(this); t2.text = "Resolution (short side, px)"; box.addView(t2)
        val sp2 = android.widget.Spinner(this); sp2.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ress); sp2.setSelection(2); box.addView(sp2)
        val info = TextView(this); info.setPadding(0, dp(8), 0, 0); box.addView(info)
        fun cur(): Pair<Int, Int>? {
            val asp = if (sp1.selectedItemPosition == ratios.size - 1) custom.text.toString() else ratios[sp1.selectedItemPosition]
            return canvasSize(asp, 0, 0, resVals[sp2.selectedItemPosition], 720)
        }
        fun upd() { val c = cur(); info.text = if (c == null) "Invalid ratio" else "Output size: ${c.first} x ${c.second}" }
        sp1.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { custom.visibility = if (pos == ratios.size - 1) View.VISIBLE else View.GONE; upd() }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        sp2.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { upd() }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        custom.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { upd() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        upd()
        AlertDialog.Builder(this).setTitle("Canvas").setView(box).setPositiveButton("Apply") { _, _ ->
            val c = cur()
            if (c == null) { Toast.makeText(this, "Invalid ratio", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
            tl.snapshot()
            tl.relayoutForCanvas(tl.width, tl.height, c.first, c.second)
            tl.setCanvas(c.first, c.second)
            refreshAll()
            addBubble("tool", "Canvas is now ${c.first}x${c.second}")
        }.setNegativeButton("Cancel", null).show()
    }

    /** One bottom-toolbar button: big icon over a short label, at least 58dp wide for easy touch. */
    private fun tool(icon: String, label: String, f: () -> Unit): LinearLayout {
        val b = LinearLayout(this)
        b.orientation = LinearLayout.VERTICAL; b.gravity = Gravity.CENTER
        b.setPadding(dp(6), dp(5), dp(6), dp(4))
        val i = TextView(this); i.text = icon; i.textSize = 19f; i.gravity = Gravity.CENTER; i.setTextColor(C_TXT)
        val l = TextView(this); l.text = label; l.textSize = 10f; l.gravity = Gravity.CENTER; l.setTextColor(C_DIM); l.setSingleLine(true)
        b.addView(i); b.addView(l)
        b.minimumWidth = dp(58)
        b.setOnClickListener { f() }
        return b
    }

    private fun toolRow(): LinearLayout { val r = LinearLayout(this); r.orientation = LinearLayout.HORIZONTAL; r.gravity = Gravity.CENTER_VERTICAL; return r }

    private fun updateTools() {
        if (!::toolsClip.isInitialized || !::timelineView.isInitialized) return
        val sel = onTimelineTab && timelineView.selClip != null
        toolsClip.visibility = if (sel) View.VISIBLE else View.GONE
        toolsAdd.visibility = if (sel) View.GONE else View.VISIBLE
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
            "user" -> { tv.background = bg(0xFF2B4A8B.toInt(), 16); lp.gravity = Gravity.END; tv.textSize = 15f; tv.setTextColor(Color.WHITE); lp.leftMargin = dp(48) }
            "assistant" -> { tv.background = bg(C_CARD, 16); lp.gravity = Gravity.START; tv.textSize = 15f; tv.setTextColor(C_TXT); lp.rightMargin = dp(48) }
            "error" -> { tv.background = bg(0xFF3B1A1A.toInt(), 12); tv.textSize = 13f; tv.setTextColor(0xFFFCA5A5.toInt()) }
            else -> { tv.textSize = 12f; tv.setTextColor(C_DIM) }
        }
        chatList.addView(tv, lp)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun addActionBubble(text: String, vararg actions: Pair<String, () -> Unit>) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(12), dp(8), dp(12), dp(8))
        box.background = bg(0xFF14301F.toInt(), 12)
        val tv = TextView(this)
        tv.text = text; tv.textSize = 13f; tv.setTextColor(0xFFBBF7D0.toInt()); tv.setTextIsSelectable(true)
        box.addView(tv)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        for ((label, f) in actions) row.addView(chip(label) { f() }, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = dp(6); it.rightMargin = dp(6) })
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
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.gravity = Gravity.CENTER; preview.layoutParams = lp; overlay.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER) }
    }

    private fun fmt(t: Double): String { val m = (t / 60).toInt(); return "%d:%04.1f".format(m, t - m * 60) }

    private fun refreshAll() {
        fitPreview()
        preview.setProject(tl.root.toString())
        refreshTime()
        timelineView.requestLayout()
        timelineView.invalidate()
        undoBtn.alpha = if (tl.canUndo()) 1f else 0.4f
        redoBtn.alpha = if (tl.canRedo()) 1f else 0.4f
        updateTools()
        if (::overlay.isInitialized) overlay.invalidate()
    }

    private fun refreshTime() {
        val d = tl.duration()
        timeLabel.text = "%.2f / %.2f".format(java.util.Locale.US, curT, d)
        canvasBtn.text = "\u25A3 " + tl.width + "x" + tl.height + " \u25BE"
        seek.progress = if (d > 0) Math.min(1000, (curT / d * 1000).toInt()) else 0
        timelineView.playhead = curT
        if (::overlay.isInitialized) overlay.invalidate()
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
    override fun onSelect() {
        // selecting a clip jumps the playhead into it so the preview shows it right away
        val p = selected()
        if (p != null && !playing) {
            val s = p.second.optDouble("start", 0.0); val e = s + p.second.optDouble("dur", 0.0)
            if (curT < s || curT >= e) { curT = s + Math.min(0.05, p.second.optDouble("dur", 0.1) / 2); preview.showTime(curT); refreshTime() }
        }
        timelineView.invalidate(); overlay.invalidate(); updateTools()
    }

    /** A tap on the preview picked (or cleared) an element: mirror it in the timeline. */
    private fun pickFromPreview(id: String?) {
        timelineView.selClip = id
        if (id != null) tl.findClip(id)?.first?.let { timelineView.selTrack = it.optString("id") }
        timelineView.invalidate(); overlay.invalidate(); updateTools()
    }
    override fun onCommit() { tl.save(); refreshAll() }
    override fun onAddLane(type: String) {
        when (type) { "text" -> addTextDialog(); "audio" -> pick("audio"); "video" -> pick("video"); else -> AlertDialog.Builder(this).setItems(arrayOf("صورة / Image", "فيديو / Video (overlay)", "شكل / Shape", "ملصق / Sticker & icons")) { _, w -> when (w) { 0 -> pick("image"); 1 -> pick("video"); else -> { showChat(); input.setText(if (w == 2) "أضف شكلاً جميلاً" else "أضف ملصقاً مناسباً"); } } }.show() }
    }
    private fun showChat() { showTab(true) }
    override fun onJunction(clipId: String) {
        val p = tl.findClip(clipId) ?: return
        val names = (listOf("none", "fade", "slide-left", "slide-right", "slide-up", "slide-down", "zoom-in", "zoom-out", "wipe-right", "wipe-left", "wipe-down", "wipe-up", "circle", "spin", "flip-x", "bounce-in", "drop", "blur-in", "glitch", "swipe-fade") + Registry.transitionNames()).toTypedArray()
        val cur = p.second.optString("trans", "none")
        AlertDialog.Builder(this).setTitle("الانتقال / Transition").setSingleChoiceItems(names.map { if (it == "none") "بدون / none" else it }.toTypedArray(), Math.max(0, names.indexOf(cur))) { dlg, w ->
            tl.snapshot()
            if (names[w] == "none") { p.second.remove("trans") } else { p.second.put("trans", names[w]); if (!p.second.has("transDur")) p.second.put("transDur", 0.5) }
            tl.save(); refreshAll(); dlg.dismiss()
        }.setNegativeButton("Cancel", null).show()
    }
    override fun onCover() {
        AlertDialog.Builder(this).setTitle("غلاف / Cover").setMessage("Save the frame at the playhead (" + "%.2f".format(java.util.Locale.US, curT) + "s) as the cover image (JPEG in Pictures/ReelCode).")
            .setPositiveButton("Save") { _, _ ->
                preview.capture(curT, 1080) { bmp ->
                    runOnUiThread {
                        if (bmp == null) { Toast.makeText(this, "Could not render the cover frame", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                        try {
                            val name = "cover_" + (System.currentTimeMillis() / 1000) + ".jpg"
                            val f = File(project.dir, name)
                            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                            tl.root.put("cover", curT); tl.save()
                            var where = f.absolutePath
                            try {
                                val cv = android.content.ContentValues(); cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name); cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                                if (Build.VERSION.SDK_INT >= 29) cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ReelCode")
                                val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                                if (uri != null) { contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }; where = "Pictures/ReelCode/$name" }
                            } catch (_: Throwable) {}
                            Toast.makeText(this, "Cover saved: $where", Toast.LENGTH_LONG).show()
                        } catch (e: Throwable) { Toast.makeText(this, "Cover failed: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- timeline actions
    private fun doUndo() {
        stopPlayback()
        if (tl.undo()) { timelineView.selClip = null; refreshAll() } else Toast.makeText(this, "Nothing to undo", Toast.LENGTH_SHORT).show()
    }

    private fun doRedo() {
        stopPlayback()
        if (tl.redo()) { timelineView.selClip = null; refreshAll() } else Toast.makeText(this, "Nothing to redo", Toast.LENGTH_SHORT).show()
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

    private var pendingExportPack = ""
    private var pendingFileKind = "sound"

    private fun packsDialog() {
        val ps = Registry.packList()
        val labels = ps.map { it.second + "  (" + it.third + ")" }.toMutableList()
        labels.add(0, "\u2795 استيراد حزمة من ملف (json / zip)")
        labels.add(1, "\uD83D\uDD17 استيراد حزمة من رابط https")
        labels.add(2, "\uD83C\uDFB5 إضافة صوت / صورة / Lottie من ملفك")
        AlertDialog.Builder(this).setTitle("الحزم / Packs").setItems(labels.toTypedArray()) { _, i ->
            when (i) {
                0 -> { val it2 = Intent(Intent.ACTION_GET_CONTENT); it2.type = "*/*"; it2.addCategory(Intent.CATEGORY_OPENABLE); startActivityForResult(Intent.createChooser(it2, "Pack"), 9) }
                1 -> {
                    val e = EditText(this); e.hint = "https://.../pack.zip"; e.setSingleLine(true)
                    AlertDialog.Builder(this).setTitle("رابط الحزمة").setView(e).setPositiveButton("Install") { _, _ ->
                        val u = e.text.toString().trim(); addBubble("tool", "\uD83D\uDCE6 downloading...")
                        Thread { val r = Registry.installUrl(u); runOnUiThread { addBubble(if (r.startsWith("error")) "error" else "tool", r) } }.start()
                    }.setNegativeButton("Cancel", null).show()
                }
                2 -> AlertDialog.Builder(this).setTitle("نوع الملف").setItems(arrayOf("صوت / Sound", "صورة / Image", "Lottie json")) { _, k ->
                    pendingFileKind = listOf("sound", "image", "lottie")[k]
                    val it2 = Intent(Intent.ACTION_GET_CONTENT); it2.type = if (k == 0) "audio/*" else if (k == 1) "image/*" else "*/*"; it2.addCategory(Intent.CATEGORY_OPENABLE)
                    startActivityForResult(Intent.createChooser(it2, "File"), 11)
                }.show()
                else -> packDetail(ps[i - 3].first, ps[i - 3].second)
            }
        }.show()
    }

    private fun packDetail(id: String, title: String) {
        val items = Registry.itemsOfPack(id)
        val labels = items.map { it.first.removeSuffix("s") + ": " + it.second }.toMutableList()
        labels.add(0, "\uD83D\uDCE4 تصدير الحزمة (zip)")
        labels.add(1, "\uD83D\uDDD1 حذف الحزمة كلها")
        AlertDialog.Builder(this).setTitle(title).setItems(labels.toTypedArray()) { _, i ->
            when (i) {
                0 -> { pendingExportPack = id; val it2 = Intent(Intent.ACTION_CREATE_DOCUMENT); it2.type = "application/zip"; it2.addCategory(Intent.CATEGORY_OPENABLE); it2.putExtra(Intent.EXTRA_TITLE, id + ".zip"); startActivityForResult(it2, 10) }
                1 -> AlertDialog.Builder(this).setMessage("حذف $title ؟").setPositiveButton("حذف") { _, _ -> Registry.removePack(id); Toast.makeText(this, "تم", Toast.LENGTH_SHORT).show() }.setNegativeButton("Cancel", null).show()
                else -> itemEditor(id, items[i - 2].first, items[i - 2].second)
            }
        }.setNegativeButton("Back") { _, _ -> packsDialog() }.show()
    }

    private fun itemEditor(id: String, kind: String, name: String) {
        val j = Registry.itemJson(id, kind, name) ?: return
        val box = LinearLayout(this); box.orientation = LinearLayout.VERTICAL; box.setPadding(dp(14), dp(8), dp(14), dp(8))
        Registry.previewBitmap(j)?.let { bm -> val iv = android.widget.ImageView(this); iv.setImageBitmap(bm); iv.setBackgroundColor(0xFF444444.toInt()); box.addView(iv, LinearLayout.LayoutParams(dp(120), dp(120))) }
        val e = EditText(this); e.setText(j.toString(2)); e.textSize = 12f; e.typeface = android.graphics.Typeface.MONOSPACE; e.minLines = 6; e.gravity = android.view.Gravity.TOP
        box.addView(e)
        val sv = android.widget.ScrollView(this); sv.addView(box)
        AlertDialog.Builder(this).setTitle(kind.removeSuffix("s") + ": " + name).setView(sv)
            .setPositiveButton("حفظ") { _, _ -> val r = Registry.editItem(id, kind, name, e.text.toString()); Toast.makeText(this, r, Toast.LENGTH_LONG).show() }
            .setNeutralButton("حذف") { _, _ -> val r = Registry.removeItem(id, kind, name); Toast.makeText(this, r, Toast.LENGTH_LONG).show() }
            .setNegativeButton("Close", null).show()
    }

    private fun leaveToProjects() {
        // save a thumbnail of the first frame, then go back to the project list
        val id = project.id
        val latch = CountDownLatch(1)
        try { preview.capture(0.0, 240) { bmp ->
            if (bmp != null) try { Projects.thumb(this, id).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) } } catch (_: Throwable) {}
            latch.countDown() } } catch (_: Throwable) { latch.countDown() }
        Thread { latch.await(2, TimeUnit.SECONDS); runOnUiThread { try { tl.save() } catch (_: Throwable) {}; startActivity(Intent(this, ProjectsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)); finish() } }.start()
    }

    override fun onBackPressed() { leaveToProjects() }

    private fun captionsDialog() {
        val box = LinearLayout(this); box.orientation = LinearLayout.VERTICAL; box.setPadding(dp(16), dp(8), dp(16), dp(8))
        val e = EditText(this); e.hint = "سطر لكل جملة / one line per caption"; e.minLines = 3; box.addView(e)
        val styles = Gen.STYLES.split("|").toTypedArray()
        val sp = android.widget.Spinner(this); sp.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styles); box.addView(sp)
        val d = EditText(this); d.hint = "seconds per line"; d.setText("2.5"); d.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; box.addView(d)
        AlertDialog.Builder(this).setTitle("ترجمة / Captions").setView(box).setPositiveButton("Add") { _, _ ->
            val txt = e.text.toString().trim(); if (txt.isEmpty()) return@setPositiveButton
            val per = d.text.toString().toDoubleOrNull() ?: 2.5
            val lines = txt.split('\n').filter { it.isNotBlank() }
            val st = curT
            val a = JSONObject().put("style", styles[sp.selectedItemPosition]).put("text", txt).put("start", st).put("dur", per * lines.size)
            Thread {
                val r = try { agent.gen.addCaptions(a) } catch (t: Throwable) { "error: ${t.message}" }
                runOnUiThread { if (r.startsWith("error")) addBubble("error", r) else android.widget.Toast.makeText(this, r.take(80), android.widget.Toast.LENGTH_SHORT).show(); refreshAll() }
            }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun fontListDialog() {
        val names = Fonts.names().toTypedArray()
        AlertDialog.Builder(this).setTitle("Fonts").setItems(names) { _, i ->
            val r = tl.tool("set_font", JSONObject().put("name", names[i]))
            android.widget.Toast.makeText(this, r.take(80), android.widget.Toast.LENGTH_SHORT).show(); refreshAll()
        }.show()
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

    /** One-tap volume: slider 0-200% plus fade in/out for the selected audio or video clip, live percentage. */
    private fun quickVolume() {
        val p = selected() ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        val c = p.second; val k = clipKind(p.first, c)
        if (k != "audio" && k != "video") { Toast.makeText(this, "اختر مقطع صوت أو فيديو / pick an audio or video clip", Toast.LENGTH_SHORT).show(); return }
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(18), dp(10), dp(18), dp(4))
        fun slider(label: String, max: Int, init: Int, fmt: (Int) -> String, apply: (Int) -> Unit) {
            val t = TextView(this); t.textSize = 13f; t.text = label + ": " + fmt(init); col.addView(t)
            val sb = SeekBar(this); sb.max = max; sb.progress = init.coerceIn(0, max)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { t.text = label + ": " + fmt(v); if (u) apply(v) }
                override fun onStartTrackingTouch(s: SeekBar?) { tl.snapshot() }
                override fun onStopTrackingTouch(s: SeekBar?) { tl.save(); refreshAll() } })
            col.addView(sb, LinearLayout.LayoutParams(-1, dp(44)))
        }
        slider("\uD83D\uDD0A الصوت / Volume", 200, Math.round(c.optDouble("volume", 1.0) * 100).toInt(), { "$it%" }) { c.put("volume", it / 100.0) }
        slider("\uD83C\uDF9A مستوى المسار كله / Track master", 200, Math.round(p.first.optDouble("volume", 1.0) * 100).toInt(), { "$it%" }) { p.first.put("volume", it / 100.0) }
        slider("\u2197 Fade in", 60, Math.round(c.optDouble("fadeIn", 0.0) * 10).toInt(), { String.format(java.util.Locale.US, "%.1f s", it / 10.0) }) { c.put("fadeIn", it / 10.0) }
        slider("\u2198 Fade out", 60, Math.round(c.optDouble("fadeOut", 0.0) * 10).toInt(), { String.format(java.util.Locale.US, "%.1f s", it / 10.0) }) { c.put("fadeOut", it / 10.0) }
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL
        for ((lab, v) in listOf("كتم / Mute" to 0.0, "50%" to 0.5, "100%" to 1.0, "150%" to 1.5)) {
            val b = Button(this); b.text = lab; b.textSize = 11f; b.setOnClickListener { tl.snapshot(); c.put("volume", v); tl.save(); refreshAll(); Toast.makeText(this, "$lab", Toast.LENGTH_SHORT).show() }
            row.addView(b, LinearLayout.LayoutParams(0, -2, 1f)) }
        col.addView(row)
        AlertDialog.Builder(this).setTitle("الصوت / Volume").setView(col).setPositiveButton("تم", null).show()
    }

    private fun editSelected() {
        val p = selected() ?: run { Toast.makeText(this, "Select a clip first", Toast.LENGTH_SHORT).show(); return }
        val c = p.second
        val type = clipKind(p.first, c)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(8), dp(16), dp(8))
        val fields = LinkedHashMap<String, EditText>()
        fun field(key: String, label: String, multiline: Boolean = false, color: Boolean = false, sMin: Double = 0.0, sMax: Double = 0.0) {
            val tv = TextView(this); tv.text = label; tv.textSize = 12f
            col.addView(tv)
            val e = EditText(this)
            e.setText(if (c.has(key)) c.opt(key).toString() else "")
            if (multiline) { e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE } else e.setSingleLine(true)
            if (color) {
                val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL
                val sw = Colors.swatch(this, Colors.parseOrNull(e.text.toString()) ?: 0x00000000, dp(30))
                row.addView(sw, LinearLayout.LayoutParams(dp(34), dp(34)).also { it.rightMargin = dp(8) })
                row.addView(e, LinearLayout.LayoutParams(0, -2, 1f))
                val b = Button(this); b.text = "\uD83C\uDFA8"; b.setOnClickListener {
                    Colors.pick(this, label, e.text.toString(), key == "bg" || key == "stroke" || key == "strokeColor") { v -> e.setText(v); sw.background = (Colors.swatch(this, Colors.parseOrNull(v) ?: 0x00000000, dp(30))).background } }
                row.addView(b); col.addView(row); fields[key] = e
                return
            }
            if (sMax > sMin) {
                val sb = SeekBar(this); val steps = 200; sb.max = steps
                val cv = e.text.toString().toDoubleOrNull() ?: (if (key == "volume" || key == "contrast" || key == "sat") 1.0 else if (key == "opacity") 1.0 else 0.0)
                sb.progress = (((cv - sMin) / (sMax - sMin)) * steps).toInt().coerceIn(0, steps)
                sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) e.setText(String.format(java.util.Locale.US, "%.2f", sMin + (sMax - sMin) * p / steps)) }
                    override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })
                col.addView(sb)
            }
            col.addView(e); fields[key] = e
        }
        if (type == "text") { field("text", "Text", true); field("size", "Size (px)"); field("color", "اللون / Color", color = true); field("bg", "الخلفية / Background", color = true); field("stroke", "Outline width (px)"); field("strokeColor", "لون الحد / Outline color", color = true); field("align", "Align: left, center, right"); field("y", "Vertical position 0-1"); field("font", "Font: " + Fonts.names().joinToString(", ")) }
        if (type == "image") { field("fit", "Fit: cover (crop) or contain"); field("kbz0", "Ken-burns zoom start (1 = none)"); field("kbz1", "Ken-burns zoom end (e.g. 1.2)"); field("kbx0", "Pan x start (-0.1..0.1)"); field("kbx1", "Pan x end"); field("kby0", "Pan y start"); field("kby1", "Pan y end") }
        if (type == "video") { field("in", "Trim: start inside the file (s)"); field("speed", "Speed 0.25-4"); field("volume", "\uD83D\uDD0A الصوت / Volume (0-2, 1 = normal)", sMin = 0.0, sMax = 2.0); field("fit", "Fit: cover or contain") }
        if (type == "audio") { field("in", "Start inside the file (s)"); field("volume", "\uD83D\uDD0A الصوت / Volume (0-2, 1 = normal)", sMin = 0.0, sMax = 2.0); field("fadeIn", "Fade in (s)", sMin = 0.0, sMax = 6.0); field("fadeOut", "Fade out (s)", sMin = 0.0, sMax = 6.0); field("role", "Role: music, voice or sfx"); field("duck", "Music ducking under speech: level 0-1 (0 = off, 0.25 = quiet)", sMin = 0.0, sMax = 1.0) }
        field("rot", "Rotation (degrees)", sMin = -180.0, sMax = 180.0); field("opacity", "Opacity 0-1", sMin = 0.0, sMax = 1.0)
        field("anim", "Animation: none, fade, zoom, slide-up, slide-left, pop")
        field("trans", "Transition in: none, fade, slide-left, slide-right, slide-up, slide-down, zoom-in, zoom-out, wipe-right, wipe-left, wipe-down, wipe-up, circle"); field("transDur", "Transition seconds")
        if (type != "audio") { field("filter", "Filter: none, bw, warm, cool, vivid, fade, cinema, sepia, noir, cyberpunk, vintage, vhs, dark-psych, dream, golden, doc-grit"); field("bright", "Brightness -1..1", sMin = -1.0, sMax = 1.0); field("contrast", "Contrast 0..2 (1 = normal)", sMin = 0.0, sMax = 2.0); field("sat", "Saturation 0..2 (1 = normal)", sMin = 0.0, sMax = 2.0) }
        field("start", "Start (s)"); field("dur", "Duration (s)")
        val sv = ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("Edit clip").setView(sv).setPositiveButton("Save") { _, _ ->
            tl.snapshot()
            for ((k, e) in fields) {
                val v = e.text.toString().trim()
                if (v.isEmpty()) { if (k == "bg") c.remove("bg"); continue }
                val numeric = k in listOf("size", "y", "volume", "start", "dur", "in", "speed", "kbz0", "kbz1", "kbx0", "kbx1", "kby0", "kby1", "rot", "opacity", "transDur", "bright", "contrast", "sat", "stroke", "fadeIn", "fadeOut", "duck")
                if (numeric) { val d = v.toDoubleOrNull(); if (d != null) c.put(k, d) } else c.put(k, v)
                if (k == "size") c.remove("sz0")
            }
            if (c.optDouble("dur", 0.0) < 0.2) c.put("dur", 0.2)
            if (type == "video" || type == "audio") clampMediaDur(c)
            tl.save(); refreshAll()
        }.setNegativeButton("Cancel", null).show()
    }


    // ---------------------------------------------------------------- layers panel
    private fun layerLabel(tr: JSONObject, c: JSONObject): String {
        val n = c.optString("name")
        if (n.isNotEmpty()) return n
        return when (clipKind(tr, c)) { "text" -> c.optString("text").replace('\n', ' ').take(28); else -> c.optString("src").substringAfterLast('/').substringBeforeLast('.').take(28) }
    }

    private fun kindIcon(k: String) = when (k) { "video" -> "\u25B6"; "image" -> "\u25A3"; "text" -> "T"; "shape" -> "\u25CF"; else -> "\u266A" }
    private fun kindColor(k: String) = when (k) { "video" -> 0xFF3B82F6.toInt(); "image" -> 0xFF10B981.toInt(); "text" -> 0xFFF59E0B.toInt(); "shape" -> 0xFFEC4899.toInt(); else -> 0xFFA855F7.toInt() }

    /** Draw order of every clip, top of the picture first (same rule as the renderer). */
    private fun layerOrder(): List<Triple<JSONObject, JSONObject, Double>> {
        val a = tl.tracks(); val n = a.length(); val out = ArrayList<Triple<JSONObject, JSONObject, Double>>()
        for (ti in 0 until n) { val tr = a.getJSONObject(ti); val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(tr, c); val ly = c.optInt("layer", 0).coerceIn(-9, 9)
                val z = if (k == "audio") -99999.0 else if (k == "video") (n - ti).toDouble() else if (k == "text") (1000 + (n - ti) * 10 + ly).toDouble() else ((n - ti) * 10 + ly).toDouble() + j * 0.001
                out.add(Triple(tr, c, z)) } }
        return out.sortedByDescending { it.third }
    }

    private fun showLayers() {
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(8), dp(6), dp(8), dp(10)); col.setBackgroundColor(C_BG)
        val sv = ScrollView(this); sv.addView(col); sv.setBackgroundColor(C_BG)
        lateinit var dlg: AlertDialog
        fun chip(text: String, on: Boolean, label: String, f: () -> Unit): LinearLayout {
            val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL; b.gravity = Gravity.CENTER; b.setPadding(dp(6), dp(3), dp(6), dp(3))
            b.background = bg(if (on) 0xFF2D3A55.toInt() else C_CARD, 8)
            val t = TextView(this); t.text = text; t.textSize = 15f; t.gravity = Gravity.CENTER; t.setTextColor(if (on) Color.WHITE else 0xFF6B7280.toInt())
            val l = TextView(this); l.text = label; l.textSize = 9f; l.gravity = Gravity.CENTER; l.setTextColor(C_DIM); l.setSingleLine(true)
            b.addView(t); b.addView(l); b.minimumWidth = dp(44); b.setOnClickListener { f() }
            val lp = LinearLayout.LayoutParams(-2, -2); lp.leftMargin = dp(3); b.layoutParams = lp; return b
        }
        fun rename(cur: String, apply: (String) -> Unit) {
            val e = EditText(this); e.setText(cur); e.setSingleLine(true)
            AlertDialog.Builder(this).setTitle("تسمية / Rename").setView(e).setPositiveButton("OK") { _, _ -> tl.snapshot(); apply(TextFix.fix(e.text.toString()).trim()); tl.save(); refreshAll(); showLayersRefresh?.invoke() }.setNegativeButton("Cancel", null).show()
        }
        fun commit() { tl.save(); refreshAll(); showLayersRefresh?.invoke() }
        fun move(tr: JSONObject, c: JSONObject, up: Boolean) {
            val ord = layerOrder(); val i = ord.indexOfFirst { it.second === c }; val j = if (up) i - 1 else i + 1
            if (j < 0 || j >= ord.size) { Toast.makeText(this, if (up) "already on top" else "already at the bottom", Toast.LENGTH_SHORT).show(); return }
            val o = ord[j]; val k1 = clipKind(tr, c); val k2 = clipKind(o.first, o.second)
            if (k1 == "audio" || k2 == "audio") { Toast.makeText(this, "audio has no picture order", Toast.LENGTH_SHORT).show(); return }
            tl.snapshot()
            if (o.first === tr && k1 != "video") {
                val l1 = c.optInt("layer", 0); val l2 = o.second.optInt("layer", 0)
                if (l1 != l2) { c.put("layer", l2); o.second.put("layer", l1) } else c.put("layer", (l1 + (if (up) 1 else -1)).coerceIn(-9, 9))
            } else {
                val a = tl.tracks(); var ia = -1; var ib = -1
                for (x in 0 until a.length()) { if (a.getJSONObject(x) === tr) ia = x; if (a.getJSONObject(x) === o.first) ib = x }
                if (ia >= 0 && ib >= 0 && a.getJSONObject(ia).optString("type") == a.getJSONObject(ib).optString("type")) { val t1 = a.getJSONObject(ia); val t2 = a.getJSONObject(ib); a.put(ia, t2); a.put(ib, t1) }
                else { Toast.makeText(this, "Text sits above images, images above video (fixed order)", Toast.LENGTH_LONG).show(); return }
            }
            commit()
        }
        fun rebuild() {
            col.removeAllViews()
            val ord = layerOrder()
            val hint = TextView(this); hint.text = "الأعلى = فوق في الصورة   |   اضغط = اذهب للعنصر   |   ضغطة مطولة = إعادة تسمية"; hint.textSize = 11f; hint.setTextColor(C_DIM); hint.setPadding(dp(4), 0, dp(4), dp(6)); col.addView(hint)
            if (ord.isEmpty()) { val e = TextView(this); e.text = "لا توجد عناصر بعد"; e.setTextColor(C_DIM); e.setPadding(dp(8), dp(16), dp(8), dp(16)); col.addView(e) }
            for ((idx, o) in ord.withIndex()) {
                val tr = o.first; val c = o.second; val k = clipKind(tr, c)
                val hid = c.optBoolean("hidden") || tr.optBoolean("hidden"); val lk = c.optBoolean("locked") || tr.optBoolean("locked")
                val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.setPadding(dp(8), dp(6), dp(8), dp(6))
                val sel = timelineView.selClip == c.optString("id")
                card.background = bg(if (sel) 0xFF26324A.toInt() else C_CARD, 10)
                val top = LinearLayout(this); top.orientation = LinearLayout.HORIZONTAL; top.gravity = Gravity.CENTER_VERTICAL
                val num = TextView(this); num.text = (idx + 1).toString(); num.textSize = 12f; num.setTextColor(C_DIM); num.minWidth = dp(20); top.addView(num)
                val ic = TextView(this); ic.text = kindIcon(k); ic.textSize = 14f; ic.gravity = Gravity.CENTER; ic.setTextColor(Color.WHITE); ic.background = bg(kindColor(k), 8); ic.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).also { it.rightMargin = dp(8) }; top.addView(ic)
                val nmv = LinearLayout(this); nmv.orientation = LinearLayout.VERTICAL
                val nm = TextView(this); nm.text = TextFix.fix(layerLabel(tr, c)).ifEmpty { k }; nm.textSize = 14f; nm.setSingleLine(true); nm.setTextColor(if (hid) 0xFF6B7280.toInt() else C_TXT); nm.setTypeface(null, Typeface.BOLD)
                val st = c.optDouble("start", 0.0); val du = c.optDouble("dur", 0.0)
                val tm = TextView(this); tm.text = "%.1f".format(java.util.Locale.US, st) + "s \u2192 " + "%.1f".format(java.util.Locale.US, st + du) + "s   (" + "%.1f".format(java.util.Locale.US, du) + "s)" + (if (hid) "   [مخفي]" else "") + (if (lk) "   [مقفل]" else ""); tm.textSize = 11f; tm.setTextColor(C_DIM)
                nmv.addView(nm); nmv.addView(tm); top.addView(nmv, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(top)
                card.setOnClickListener { timelineView.selClip = c.optString("id"); timelineView.selTrack = tr.optString("id"); onSelect(); dlg.dismiss() }
                card.setOnLongClickListener { rename(c.optString("name")) { v -> if (v.isEmpty()) c.remove("name") else c.put("name", v) }; true }
                val acts = LinearLayout(this); acts.orientation = LinearLayout.HORIZONTAL; acts.gravity = Gravity.END; acts.setPadding(0, dp(4), 0, 0)
                acts.addView(chip(if (hid) "\u2014" else "\u25C9", !hid, if (hid) "مخفي" else "ظاهر") { tl.snapshot(); c.put("hidden", !c.optBoolean("hidden")); commit() })
                acts.addView(chip(if (lk) "x" else "o", lk, if (lk) "مقفل" else "حر") { tl.snapshot(); c.put("locked", !c.optBoolean("locked")); commit() })
                acts.addView(chip("\u25B2", idx > 0, "فوق") { move(tr, c, true) })
                acts.addView(chip("\u25BC", idx < ord.size - 1, "تحت") { move(tr, c, false) })
                if (k == "image" || k == "video" || k == "audio") acts.addView(chip("\u21C4", true, "تبديل") { dlg.dismiss(); showReplace(c.optString("id")) })
                card.addView(acts)
                col.addView(card, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(6) })
            }
            val tt = TextView(this); tt.text = "المسارات"; tt.textSize = 12f; tt.setTextColor(C_DIM); tt.setPadding(dp(4), dp(14), dp(4), dp(4)); col.addView(tt)
            val a = tl.tracks()
            for (i in 0 until a.length()) {
                val tr = a.getJSONObject(i)
                val head = LinearLayout(this); head.orientation = LinearLayout.HORIZONTAL; head.gravity = Gravity.CENTER_VERTICAL; head.background = bg(0xFF262B35.toInt(), 8); head.setPadding(dp(6), dp(3), dp(4), dp(3))
                val ic = TextView(this); ic.text = kindIcon(tr.optString("type")); ic.setTextColor(kindColor(tr.optString("type"))); ic.setPadding(dp(4), 0, dp(8), 0); head.addView(ic)
                val nm = TextView(this); nm.text = tr.optString("name"); nm.textSize = 13f; nm.setTextColor(C_TXT); nm.setSingleLine(true)
                nm.setOnClickListener { rename(tr.optString("name")) { tr.put("name", it.ifEmpty { tr.optString("name") }) } }
                head.addView(nm, LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(chip(if (tr.optBoolean("hidden")) "\u2014" else "\u25C9", !tr.optBoolean("hidden"), "عرض") { tl.snapshot(); tr.put("hidden", !tr.optBoolean("hidden")); commit() })
                head.addView(chip(if (tr.optBoolean("locked")) "x" else "o", tr.optBoolean("locked"), "قفل") { tl.snapshot(); tr.put("locked", !tr.optBoolean("locked")); commit() })
                head.addView(chip("S", tr.optBoolean("solo"), "منفرد") { tl.snapshot(); tr.put("solo", !tr.optBoolean("solo")); commit() })
                head.addView(chip(if (tr.optBoolean("muted")) "M" else "\u266A", !tr.optBoolean("muted"), "صوت") { tl.snapshot(); tr.put("muted", !tr.optBoolean("muted")); commit() })
                col.addView(head, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(4) })
            }
        }
        showLayersRefresh = { rebuild() }
        rebuild()
        dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("الطبقات / Layers").setView(sv).setPositiveButton("إغلاق", null).create()
        dlg.show()
        try { dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(C_BG)) } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- replace clip media
    private var codeLast: CodeArt.Out? = null
    /** Code (SVG / HTML+CSS) to element: preview then one-tap insert at the playhead. */
    private fun showCodeDialog() {
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(12), dp(8), dp(12), dp(4))
        val et = EditText(this); et.hint = "الصق كود SVG أو HTML/CSS هنا"; et.setTextColor(C_TXT); et.setHintTextColor(C_DIM); et.textSize = 12f; et.minLines = 5; et.maxLines = 9; et.gravity = Gravity.TOP or Gravity.START
        et.typeface = Typeface.MONOSPACE; et.setHorizontallyScrolling(false)
        val anim = CheckBox(this); anim.text = "متحرك (CSS animation) – حتى 60 إطار"; anim.setTextColor(C_TXT)
        val sz = EditText(this); sz.setText("600"); sz.inputType = android.text.InputType.TYPE_CLASS_NUMBER; sz.setTextColor(C_TXT); sz.hint = "العرض px"
        val secs = EditText(this); secs.setText("2"); secs.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; secs.setTextColor(C_TXT); secs.hint = "المدة s"
        val row = LinearLayout(this); row.addView(sz, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(secs, LinearLayout.LayoutParams(0, -2, 1f))
        val pv = ImageView(this); pv.setBackgroundColor(0xFF444444.toInt()); pv.adjustViewBounds = true; pv.scaleType = ImageView.ScaleType.FIT_CENTER
        val status = TextView(this); status.setTextColor(C_DIM); status.textSize = 12f
        col.addView(et); col.addView(anim); col.addView(row); col.addView(status); col.addView(pv, LinearLayout.LayoutParams(-1, dp(180)))
        val note = TextView(this); note.text = "الحدود: JavaScript المعقد و Lottie يظهران في المعاينة فقط، والمتحرك محدود بـ 60 إطار / 540px للهاتف الضعيف."; note.textSize = 10f; note.setTextColor(C_DIM); col.addView(note)
        codeLast = null
        val sv = ScrollView(this); sv.addView(col)
        val dlg = AlertDialog.Builder(this).setTitle("كود إلى عنصر").setView(sv).setPositiveButton("إدراج", null).setNeutralButton("معاينة", null).setNegativeButton("إغلاق", null).create()
        dlg.show()
        fun run(insert: Boolean) {
            val code = et.text.toString(); val w = sz.text.toString().toIntOrNull() ?: 600; val animated = anim.isChecked; val sec = secs.text.toString().toDoubleOrNull() ?: 2.0
            status.text = "جاري التحويل…"
            Thread {
                val o = try { CodeArt.convert(project, code, w, w, animated, sec, 10) } catch (e: Throwable) { CodeArt.Out(false, "error: ${e.message}") }
                runOnUiThread {
                    if (!o.ok) { status.text = o.message.take(300); return@runOnUiThread }
                    codeLast = o
                    try { val f = project.resolve(o.dirRel + (if (o.still && o.dirRel.endsWith(".png")) "" else "/f0001.png")); if (f != null) pv.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath)) } catch (_: Throwable) {}
                    status.text = if (o.still) "جاهز: صورة ${o.w}x${o.h}" else "جاهز: ${o.frames} إطار ${o.w}x${o.h} (المعاينة = أول إطار)"
                    if (insert) {
                        val cw = tl.width.toDouble(); val ch = tl.height.toDouble(); val wf = Math.min(0.9, o.w / cw)
                        val c = JSONObject().put("track", "image").put("fit", "contain").put("dup_ok", true).put("srcW", o.w).put("srcH", o.h).put("start", curT).put("x", 0.5).put("y", 0.5).put("anim", "none")
                            .put("w", wf).put("h", wf * cw / ch * o.h / Math.max(1, o.w))
                        if (o.still) c.put("src", if (o.dirRel.endsWith(".png")) o.dirRel else o.dirRel + "/f0001.png").put("dur", 3.0)
                        else c.put("kind", "seq").put("src", o.dirRel + "/f0001.png").put("pattern", o.dirRel + "/f%04d.png").put("frames", o.frames).put("fps", o.fps).put("loop", true).put("dur", Math.max(2.0, o.frames / Math.max(1.0, o.fps)))
                        val r = tl.tool("add_clip", c); selectLastAdded(r); refreshAll(); dlg.dismiss()
                        if (r.startsWith("error")) Toast.makeText(this, r.take(160), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { run(false) }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { run(true) }
    }

    private var replaceId: String? = null
    private fun showReplace(id: String) {
        val p = tl.findClip(id) ?: return
        val k = clipKind(p.first, p.second)
        val opts = ArrayList<String>(); opts.add("من ملفات المشروع / Project media"); opts.add("من المعرض / Gallery"); if (k == "image") opts.add("من مكتبة العناصر / Element library")
        AlertDialog.Builder(this).setTitle("تبديل / Replace ($k)").setItems(opts.toTypedArray()) { _, w ->
            when (w) {
                0 -> {
                    val dir = File(project.dir, "assets"); val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile && sniffKind(it, it.name) == k }.sortedByDescending { it.lastModified() }.take(80)
                    if (files.isEmpty()) Toast.makeText(this, "لا توجد ملفات من هذا النوع", Toast.LENGTH_LONG).show()
                    else AlertDialog.Builder(this).setTitle("اختر الملف").setItems(files.map { it.name }.toTypedArray()) { _, i -> doReplace(id, "assets/" + files[i].name) }.show()
                }
                1 -> { replaceId = id; pickKind = k
                    val i = Intent(Intent.ACTION_GET_CONTENT); i.type = when (k) { "video" -> "video/*"; "image" -> "image/*"; else -> "audio/*" }; i.addCategory(Intent.CATEGORY_OPENABLE)
                    startActivityForResult(Intent.createChooser(i, "Replace"), 12) }
                else -> {
                    val names = Registry.elementNames().take(400)
                    AlertDialog.Builder(this).setTitle("عنصر من المكتبة").setItems(names.toTypedArray()) { _, i ->
                        Thread { val r = try { replaceWithElement(id, names[i]) } catch (e: Throwable) { "error: ${e.message}" }; runOnUiThread { Toast.makeText(this, r.take(120), Toast.LENGTH_LONG).show(); refreshAll() } }.start()
                    }.show()
                }
            }
        }.show()
    }
    private fun replaceWithElement(id: String, el: String): String {
        val r = agent.gen.addElement(JSONObject().put("name", el))
        val nid = Regex("clip (c\\w+)").find(r)?.groupValues?.get(1) ?: return r
        val src = tl.findClip(nid)?.second?.optString("src") ?: return "error: element not placed"
        tl.tool("delete_clip", JSONObject().put("id", nid))
        return tl.tool("replace_clip", JSONObject().put("id", id).put("src", src))
    }
    private fun doReplace(id: String, src: String) {
        val r = tl.tool("replace_clip", JSONObject().put("id", id).put("src", src))
        Toast.makeText(this, if (r.startsWith("error")) r.take(140) else "تم التبديل", Toast.LENGTH_LONG).show(); refreshAll()
    }
    private var showLayersRefresh: (() -> Unit)? = null

    // ---------------------------------------------------------------- media picking
    private fun pick(kind: String) {
        pickKind = kind
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = when (kind) { "video" -> "video/*"; "image" -> "image/*"; "file" -> "*/*"; else -> "audio/*" }
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(Intent.createChooser(i, "Add $kind"), 7)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 8 && resultCode == RESULT_OK && data?.data != null) {
            try {
                val u = data.data!!
                var nm = "Imported skill"
                contentResolver.query(u, null, null, null, null)?.use { c -> val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && ix >= 0) nm = (c.getString(ix) ?: nm).substringBeforeLast('.') }
                val txt = contentResolver.openInputStream(u)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                if (txt.isBlank()) Toast.makeText(this, "File is empty", Toast.LENGTH_LONG).show()
                else { Skills.upsert(this, null, nm, txt.take(20000)); Toast.makeText(this, "Skill imported: $nm", Toast.LENGTH_LONG).show(); showSkills() }
            } catch (e: Throwable) { Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
        if (requestCode == 10 && resultCode == RESULT_OK && data?.data != null) {
            val u = data.data!!; val id = pendingExportPack
            Thread { val ok = try { contentResolver.openOutputStream(u)?.use { Registry.exportPack(id, it) } ?: false } catch (_: Throwable) { false }
                runOnUiThread { Toast.makeText(this, if (ok) "تم التصدير" else "فشل التصدير", Toast.LENGTH_LONG).show() } }.start()
            return
        }
        if (requestCode == 11 && resultCode == RESULT_OK && data?.data != null) {
            val u = data.data!!; val kind = pendingFileKind
            var nm = "item"
            contentResolver.query(u, null, null, null, null)?.use { c -> val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && ix >= 0) nm = c.getString(ix) ?: nm }
            val ext = nm.substringAfterLast('.', "bin"); val def = nm.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_\\- ]"), "_").take(30).ifEmpty { "item" }
            val e = EditText(this); e.setText(def); e.setSingleLine(true)
            AlertDialog.Builder(this).setTitle("اسم العنصر (يستخدمه الإيجنت)").setView(e).setPositiveButton("حفظ") { _, _ ->
                Thread {
                    val r = try {
                        val tmp = File(cacheDir, "pk_add." + ext); var total = 0L
                        contentResolver.openInputStream(u)?.use { ins -> tmp.outputStream().use { o -> val buf = ByteArray(65536); while (true) { val n = ins.read(buf); if (n < 0) break; total += n; if (total > 100_000_000L) throw RuntimeException("file larger than 100 MB"); o.write(buf, 0, n) } } }
                        val x = Registry.registerFile(kind, e.text.toString(), tmp); tmp.delete(); x
                    } catch (ex: Throwable) { "error: ${ex.message}" }
                    runOnUiThread { addBubble(if (r.startsWith("error")) "error" else "tool", r) }
                }.start()
            }.setNegativeButton("Cancel", null).show()
            return
        }
        if (requestCode == 9 && resultCode == RESULT_OK && data?.data != null) {
            val u = data.data!!
            Thread {
                val res = try {
                    var nm = "pack"
                    contentResolver.query(u, null, null, null, null)?.use { c -> val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && ix >= 0) nm = c.getString(ix) ?: nm }
                    val tmp = File(cacheDir, "pack_import.tmp")
                    var total = 0L
                    contentResolver.openInputStream(u)?.use { ins -> tmp.outputStream().use { o -> val buf = ByteArray(65536); while (true) { val r = ins.read(buf); if (r < 0) break; total += r; if (total > 150_000_000L) throw RuntimeException("file larger than 150 MB"); o.write(buf, 0, r) } } }
                    val r = Registry.install(tmp, nm); tmp.delete(); r
                } catch (e: Throwable) { "error: ${e.message}" }
                runOnUiThread { addBubble(if (res.startsWith("error")) "error" else "tool", res) }
            }.start()
            return
        }
        if (requestCode == 12 && resultCode == RESULT_OK && data?.data != null) {
            val u = data.data!!; val rid = replaceId; val rk = pickKind
            Thread {
                val rel = try {
                    var name = "file_" + System.currentTimeMillis()
                    contentResolver.query(u, null, null, null, null)?.use { c -> val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && ix >= 0) name = c.getString(ix) ?: name }
                    name = name.replace(Regex("[^A-Za-z0-9._-]"), "_"); if (name.startsWith(".")) name = "f$name"
                    var dest = File(project.dir, "assets/$name"); dest.parentFile?.mkdirs(); var k = 1
                    while (dest.exists()) dest = File(project.dir, "assets/${k++}_$name")
                    contentResolver.openInputStream(u)?.use { ins -> dest.outputStream().use { o -> ins.copyTo(o) } }
                    if (rk == "image") dest = shrinkImage(dest)
                    "assets/" + dest.name
                } catch (e: Throwable) { null }
                runOnUiThread { if (rel == null || rid == null) Toast.makeText(this, "Import failed", Toast.LENGTH_LONG).show() else doReplace(rid, rel) }
            }.start()
            return
        }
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
                    if (name.startsWith(".")) name = "f" + name
                    var dest = File(project.dir, "assets/$name")
                    dest.parentFile?.mkdirs()
                    var k = 1
                    while (dest.exists()) { dest = File(project.dir, "assets/${k++}_$name") }
                    try {
                        var total = 0L
                        contentResolver.openInputStream(u)?.use { ins -> dest.outputStream().use { o ->
                            val buf = ByteArray(65536)
                            while (true) { val r = ins.read(buf); if (r < 0) break; total += r; if (total > 500_000_000L) throw RuntimeException("file is larger than 500 MB"); o.write(buf, 0, r) }
                        } }
                    } catch (e: Throwable) { try { dest.delete() } catch (_: Throwable) {}; throw e }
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
                    if (kind == "file") { pendingAdded.add(src); continue }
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
                if (added.isNotEmpty()) addBubble("tool", (if (kind == "file") "Attached (agent can read it): " else "Added: ") + added.joinToString(", "))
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
        agent.cancel(); agent.journal.finish()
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
        // watchdog: progress based. A turn is stopped only when nothing (no model tokens, no tool step) happened for 12 minutes, or after 3 hours in total.
        val t0 = System.currentTimeMillis()
        ag.lastBeat = t0
        lateinit var dog: Runnable
        dog = Runnable {
            if (Session.gen == gen && Session.busy) {
                val now = System.currentTimeMillis()
                if (now - ag.lastBeat > 12 * 60 * 1000L || now - t0 > 3 * 60 * 60 * 1000L) {
                    ag.cancel()
                    finishTurn(gen, text, sentAdded, null, java.io.IOException("the turn took longer than expected with no progress and was stopped. Press Retry to continue."))
                } else Session.main.postDelayed(dog, 30_000L)
            }
        }
        Session.main.postDelayed(dog, 30_000L)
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
            maybeScriptDialog()
            maybeMediaDialog()
            return
        }
        if (e is Agent.CancelledException) return
        DebugLog.log("turn error: ${e.javaClass.simpleName}: ${e.message}")
        val netErr = (e is java.io.IOException && e !is HttpStatusException) || (e is HttpStatusException && (e.code == 429 || e.code >= 500 || e.code == 408))
        agent.journal.interrupted((if (netErr) "net:" else "") + e.javaClass.simpleName + " " + (e.message ?: ""))
        pendingAdded.addAll(0, sentAdded)
        val timeout = e is java.net.SocketTimeoutException || (e.message ?: "").contains("timeout", true) || (e.message ?: "").contains("took longer")
        val ar = if (timeout) "انتهت مهلة الاتصال بالنموذج. تأكد من الإنترنت أو جرّب نموذجاً أسرع، ثم اضغط إعادة المحاولة. المشروع محفوظ."
        else if (e is HttpStatusException && e.code == 429) "المزوّد يحدّ عدد الطلبات (429). انتظر قليلاً ثم اضغط إعادة المحاولة، سيكمل من حيث توقف دون تكرار."
        else if (e is Agent.EmptyReplyException) "النموذج أرسل رداً فارغاً. جرّب إعادة المحاولة أو نموذجاً آخر."
        else "حدث خطأ أثناء الاتصال بالنموذج. المشروع محفوظ."
        addActionBubble("$ar\n${Think.describe(e)}\n(${e.javaClass.simpleName}: ${e.message})", "إعادة المحاولة / Retry" to { onSend(text) }, "Debug log" to { showDebug() })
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
        if (name == "inspect_frames") return inspectFrames(args)
        if (name == "ask_direction") return askDirection(args)
        if (name == "review_video") return reviewVideo()
        Session.main.post {
            try {
                stopPlayback()
                result = tl.tool(name, args)
                if (name != "get_timeline") refreshAll()
                if (name.startsWith("add_") && result.startsWith("ok")) {
                    // live view: jump the playhead to the new clip so the preview and timeline show it right away
                    Regex("start ([0-9.]+)").find(result)?.groupValues?.get(1)?.toDoubleOrNull()?.let { s -> curT = s + 0.05; preview.showTime(curT); refreshTime(); timelineView.followPlayhead(); timelineView.invalidate() }
                }
            } catch (e: Throwable) { result = "error: ${e.javaClass.simpleName}: ${e.message}" }
            latch.countDown()
        }
        latch.await(30, TimeUnit.SECONDS)
        return result
    }

    /** Asks him which direction the video should take, from the ratings database. Blocks the turn until he picks (or 4 minutes). */
    private fun askDirection(args: JSONObject): String {
        val opts = args.optJSONArray("options") ?: return "ok: no options, decide yourself"
        if (opts.length() == 0) return "ok: no options, decide yourself"
        val labels = ArrayList<String>()
        for (i in 0 until opts.length()) { val o = opts.getJSONObject(i); labels.add(o.optString("ar") + "\n" + o.optString("en")) }
        val latch = CountDownLatch(1)
        var key = "auto"
        Session.main.post {
            try {
                AlertDialog.Builder(this).setTitle("تحب الفيديو يطلع إزاي؟")
                    .setItems(labels.toTypedArray()) { _, i -> key = opts.getJSONObject(i).optString("key"); latch.countDown() }
                    .setNegativeButton("سيبها عليا") { _, _ -> key = "auto"; latch.countDown() }
                    .setCancelable(false).create().show()
            } catch (_: Throwable) { latch.countDown() }
        }
        latch.await(240, TimeUnit.SECONDS)
        Variety.saveDirection(Session.project.dir.parentFile, key, "")
        var en = key
        try { for (i in 0 until opts.length()) if (opts.getJSONObject(i).optString("key") == key) en = opts.getJSONObject(i).optString("en") } catch (_: Throwable) {}
        return "ok: he chose '$en'. Follow that choice."
    }

    /** After an export: waits for the render record, then asks him to rate it. Ratings steer the next videos. */
    private fun maybeRating(t0: Long) {
        val dir = Session.project.dir.parentFile
        val id = Variety.lastRender(dir)?.optString("id").orEmpty()
        if (id.isEmpty()) { DebugLog.log("rating: no render record"); return }
        try {
            val labels = arrayOf("5 \u0646\u062c\u0648\u0645  \u0645\u0645\u062a\u0627\u0632", "4 \u0646\u062c\u0648\u0645  \u062d\u0644\u0648", "3 \u0646\u062c\u0648\u0645  \u0645\u0642\u0628\u0648\u0644", "\u0646\u062c\u0645\u062a\u064a\u0646  \u0636\u0639\u064a\u0641", "\u0646\u062c\u0645\u0629  \u0648\u062d\u0634")
            AlertDialog.Builder(this).setTitle("\u0642\u064a\u0651\u0645 \u0627\u0644\u0641\u064a\u062f\u064a\u0648 (\u0627\u0644\u0648\u0643\u064a\u0644 \u0628\u064a\u062a\u0639\u0644\u0645 \u0630\u0648\u0642\u0643)")
                .setItems(labels) { _, i -> val stars = 5 - i; Variety.rate(Session.app, dir, id, stars); Toast.makeText(this, "\u0627\u062a\u0633\u062c\u0644: $stars/5", Toast.LENGTH_SHORT).show() }
                .setNegativeButton("\u0628\u0639\u062f\u064a\u0646", null).setCancelable(true).show()
        } catch (e: Throwable) { DebugLog.log("rating dialog failed: " + e.message) }
    }

    /** Whole-video review: code metrics + a vision pass over first/boundary/last frames + a storyboard for the controller model. */
    private fun reviewVideo(): String {
        val d = tl.duration(); if (d <= 0.2) return "error: the timeline is empty, nothing to review."
        val code = try { tl.assemblyReport() } catch (e: Throwable) { "assembly metrics failed: ${e.message}\n" }
        val ts = tl.reviewTimes()
        val vis = StringBuilder()
        if (!prefs.visionOn) vis.append("vision check is switched off in Settings, so judge the flow from the metrics and the storyboard only.\n")
        else {
            val batches = ts.chunked(4)
            for ((bi, b) in batches.withIndex()) {
                val prompt = "You are a senior film editor reviewing the ASSEMBLY of a ${"%.1f".format(java.util.Locale.US, d)}s video (canvas ${tl.width}x${tl.height}), not single scenes. These frames are in time order at " + b.joinToString(", ") { "%.1fs".format(java.util.Locale.US, it) } + " (part ${bi + 1} of ${batches.size}; frames close together are the two sides of a cut). Judge the whole. Also flag as HIGH any visible literal backslash-n, backslash, raw markup or {placeholder} text:\n" +
                    "1 CONTINUITY across a cut: same palette, brightness, fonts and title position, or a jarring jump?\n2 FLOW: does each frame lead to the next, is the cut or transition motivated, is there a visual rhyme?\n3 CONSISTENCY: one visual identity, one text style, one photo treatment (do some photos look colour graded differently?).\n4 REPETITION: same layout or image repeated.\n5 HOOK and ENDING: first frame grabs, last frame closes.\n6 PACING hints from how much changes between frames.\n" +
                    "4 STYLE FIT: does each frame's drawing or photo match what that moment is about, or is it a generic/unrelated picture? Do consecutive frames reuse the same layout or the same drawing? Flag each as 'S | time | what is wrong | fix'.\n" +
                    "Answer max 140 words, one finding per line: 'W | time range | issue | exact fix (which clip property or which tool)'. If it all flows write 'OK: flows well'."
                val r = visionAsk(prompt, b)
                vis.append("VISION (part ${bi + 1}/${batches.size}, frames ${b.joinToString(",") { "%.1fs".format(java.util.Locale.US, it) }}): ").append(r).append("\n")
            }
        }
        return code + Styles.lint(Session.project.dir.parentFile, tl.root) + "\nVISION FLOW REVIEW:\n" + vis + "\nNOW (you are the controller): (1) read the metrics, the storyboard and the vision findings together; (2) judge the story order, pacing, repetition, transitions and consistency yourself; (3) fix EVERY real issue with tool calls (update_clip trans/anim/dur/start/colour/font, delete or replace a repeated visual, add a closing scene, adjust audio volume or fades, add a hook); (4) call review_video once more; stop after at most 2 rounds; (5) in your final reply tell the user what the review found and what you changed, and what you left because it is a style choice."
    }

    /** One vision-model request over the given times. Returns the critique text or a readable error (never throws). */
    private fun visionAsk(prompt: String, ts: List<Double>): String {
        val base = if (prefs.visionBase.isNotEmpty()) prefs.visionBase else prefs.baseUrl
        val key = if (prefs.visionKey.isNotEmpty()) prefs.visionKey else prefs.apiKey
        val model = if (prefs.visionModel.isNotEmpty()) prefs.visionModel else "nvidia/nemotron-3.5-super-vl-120b-a12b"
        if (key.isEmpty() || base.isEmpty()) return "error: no vision key configured (Settings > Vision)."
        val d = tl.duration(); val content = JSONArray(); content.put(JSONObject().put("type", "text").put("text", prompt)); var got = 0
        for (t in ts) {
            val latch = CountDownLatch(1); var jpg: ByteArray? = null
            Session.main.post { try { preview.capture(t.coerceIn(0.0, Math.max(0.0, d - 0.01)), 480) { bmp -> if (bmp != null) { val bo = java.io.ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 70, bo); jpg = bo.toByteArray(); bmp.recycle() }; latch.countDown() } } catch (_: Throwable) { latch.countDown() } }
            latch.await(8, TimeUnit.SECONDS)
            val b = jpg ?: continue; got++
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP))))
        }
        if (got == 0) return "error: could not render frames (preview not ready)."
        val body = JSONObject().put("model", model).put("max_tokens", 450).put("temperature", 0.2).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        return try {
            val (code, text) = Http.request("$base/chat/completions", key, body.toString(), 90000)
            if (code !in 200..299) { DebugLog.log("vision HTTP $code ${text.take(200)}"); "error: vision model HTTP $code. Continue from the metrics." }
            else JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim().take(1200)
        } catch (e: Throwable) { "error: vision call failed (${e.javaClass.simpleName}: ${e.message}). Continue from the metrics." }
    }

    /** Vision sub-agent: render a few small frames from the GL compositor and ask a separate vision model for a short critique. Optional and never fatal. */
    private fun inspectFrames(args: JSONObject): String {
        if (!prefs.visionOn) return "error: vision check is switched off in Settings. Use check_timeline instead."
        val base = if (prefs.visionBase.isNotEmpty()) prefs.visionBase else prefs.baseUrl
        val key = if (prefs.visionKey.isNotEmpty()) prefs.visionKey else prefs.apiKey
        val model = if (prefs.visionModel.isNotEmpty()) prefs.visionModel else "nvidia/nemotron-3.5-super-vl-120b-a12b"
        if (key.isEmpty() || base.isEmpty()) return "error: no vision key configured (Settings > Vision). Use check_timeline instead."
        val ts = ArrayList<Double>()
        val arr = args.optJSONArray("times")
        if (arr != null) for (i in 0 until Math.min(4, arr.length())) ts.add(arr.optDouble(i, 0.0))
        if (ts.isEmpty()) ts.add(0.0)
        val d = tl.duration()
        val content = JSONArray()
        val focus = args.optString("focus")
        // what is on screen at those times, so the reviewer can name clip ids and compare real colours with what it sees
        val onScreen = StringBuilder()
        try {
            val tr = tl.tracks()
            for (i in 0 until tr.length()) { val t0 = tr.getJSONObject(i); val cs = t0.getJSONArray("clips")
                for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(t0, c); if (k != "text" && k != "image" && k != "video") continue
                    val s0 = c.optDouble("start", 0.0); val e0 = s0 + c.optDouble("dur", 0.0)
                    if (ts.none { it >= s0 - 0.01 && it <= e0 + 0.01 }) continue
                    if (onScreen.length > 2200) continue
                    onScreen.append("- ${c.optString("id")} $k " + (if (k == "text") "\"${c.optString("text").take(40).replace("\n", " ")}\" color ${c.optString("color").ifEmpty { "#FFFFFF" }} size ${c.optInt("size", 64)} at x ${"%.2f".format(java.util.Locale.US, c.optDouble("x", 0.5))} y ${"%.2f".format(java.util.Locale.US, c.optDouble("y", 0.5))}" else (c.optString("src").takeLast(34) + " layer ${c.optInt("layer", 0)}")) + "\n") } }
        } catch (_: Throwable) {}
        content.put(JSONObject().put("type", "text").put("text",
            "You are a senior video QA reviewer (motion designer and colourist). Canvas ${tl.width}x${tl.height} (" + (if (tl.height > tl.width) "vertical, keep the top 10% and bottom 18% free of key text" else "horizontal") + "). You get ${ts.size} frames at " + ts.joinToString(", ") { "%.1fs".format(java.util.Locale.US, it) } + " of a ${"%.1f".format(java.util.Locale.US, d)}s video, in that order.\n" +
            "Clips on screen at those times (ids, text colour, size):\n$onScreen\n" +
            "Check EVERY item for EVERY frame and look carefully at the actual pixels:\n" +
            "1 CONTRAST: compare each text with the pixels directly behind it. White text on a white or bright area, dark on dark, light text on a bright photo, thin text on a busy photo are defects (need ratio 4.5, 3 for huge text). If you cannot read a text, it is a defect even if its colour value looks fine.\n" +
            "2 LEGIBILITY: text too small (under 4.5% of the short side), too many lines or words, crowded.\n" +
            "3 CROPPING: subject, face or text cut by the frame edge, stretched or distorted photo.\n" +
            "4 OVERLAP: text over text, text over a face or the focal point, elements stacked at the same place.\n" +
            "5 SAFE AREA: key text outside the 8% margins or inside platform UI zones.\n" +
            "6 BLANK: black, empty or flat areas, missing background, tiny lonely element.\n" +
            "7 REAL VS FAKE: if the request was for real photos, any cartoon, SVG or crude drawn map, fake flag, invented portrait, wrong-subject picture or AI-looking artefact is a defect. Say what the image really shows.\n" +
            "8 ARABIC: wrong direction, unjoined or reversed letters, missing glyph boxes.\n" +
            "9 STYLE: inconsistent palette, fonts, title position; weak hierarchy.\n" +
            "10 ESCAPES: any visible backslash, a literal \\n, raw markup, braces like {title} or placeholder text on screen is a HIGH defect. Name the scene and the text.\n" +
            "11 SPARSE (always HIGH): a scene with fewer than 5 visible items besides text, or large empty areas, or one or two small elements lost on a plain background. A professional explainer frame is full: backdrop, ground, subject, supporting props, depth.\n" +
            "12 FLOATING (always HIGH): any character or object hovering with nothing under it, not standing or sitting on a ground, floor, log, bench or surface.\n" +
            "13 FLAT BACKGROUND (always HIGH): one plain colour or a bare gradient behind the scene with no scenery, pattern or texture.\n" +
            "14 CRUDE ART (HIGH): shapes that look like placeholders (plain circles for a tree, a blob for an apple), wrong proportions, items that do not match the idea of the scene.\n" +
            "15 TITLE/CAPTION COLLISION (always HIGH): two texts touching, overlapping or closer than one line height.\n" +
            "16 SCORED: rate 0-10 each: richness (how full, layered and deep each scene is), variety (do the scenes differ from each other in layout, backdrop and subject), relevance (does the art show what the words say), motion (is something moving in every scene), captions (readable, short lines, no collision, right position). Be strict: 10 only for professional work.\n" +
            "Before the verdict line write exactly one line: 'SCORES: richness=N, variety=N, relevance=N, motion=N, captions=N'.\n" +
            "Be a harsh art director: never praise, never say 'good enough'. The last line must be 'VERDICT: PASS' only if there is no HIGH finding, otherwise 'VERDICT: REJECT, rebuild the scene'.\n" +
            "Answer in this exact format, max 230 words: one line per finding 'F<frame> | <clip id or area> | <check name> | HIGH or LOW | <what is wrong> | <exact fix: which property to set, to what value>'. HIGH = unreadable, cut off, fake or broken. If a check passes write nothing for it. If there are no findings write exactly 'OK: all 9 checks passed' and name the frames you looked at. " + (if (focus.isNotEmpty()) "Extra focus: $focus" else "")))
        var got = 0
        for (t in ts) {
            val latch = CountDownLatch(1)
            var jpg: ByteArray? = null
            Session.main.post {
                try { preview.capture(t.coerceIn(0.0, Math.max(0.0, d - 0.01)), 480) { bmp ->
                    if (bmp != null) { val bo = java.io.ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 70, bo); jpg = bo.toByteArray(); bmp.recycle() }
                    latch.countDown() } } catch (_: Throwable) { latch.countDown() }
            }
            latch.await(8, TimeUnit.SECONDS)
            val b = jpg ?: continue
            got++
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP))))
        }
        if (got == 0) return "error: could not render frames (preview not ready). Continue with check_timeline."
        val body = JSONObject().put("model", model).put("max_tokens", 500).put("temperature", 0.2)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        return try {
            val (code, text) = Http.request("$base/chat/completions", key, body.toString(), 90000)
            if (code !in 200..299) { DebugLog.log("vision HTTP $code ${text.take(200)}"); "error: vision model HTTP $code (${text.take(160)}). Not blocking: continue with check_timeline." }
            else {
                val msg = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                "vision review of $got frame(s) (the vision model DID run): " + msg.optString("content").trim().take(1500) + "\nIf the verdict is REJECT you MUST rebuild the scene before moving on: do not mark it done. NOW: act on EVERY finding (HIGH first) with tool calls using the suggested fix: update_clip colour/size/position, add a dark overlay shape (opacity 0.45) under text, move text into the safe area, replace a fake or wrong image by a real one via wiki_images / search_media, delete empty clutter. Text must be its own text clip, never typed into a shape. If you disagree with a finding, say why in your reply. Then call inspect_frames again on the same times; repeat until OK (max 3 rounds). In your final reply tell the user what vision found and what you changed."
            }
        } catch (e: Throwable) { "error: vision call failed (${e.javaClass.simpleName}: ${e.message}). Not blocking: continue with check_timeline." }
    }

    // ---------------------------------------------------------------- export
    private fun selfTest() {
        if (Session.busy || Session.exporting) { Toast.makeText(this, "Wait for the agent or export to finish first", Toast.LENGTH_SHORT).show(); return }
        Session.exporting = true
        val w = addBubble("tool", "\uD83E\uDDEA self-test running (about 8 s of video, a minute or less)...")
        SelfTest.run { report ->
            Session.exporting = false
            try { chatList.removeView(w) } catch (_: Throwable) {}
            DebugLog.log("selftest: " + report.take(600))
            addBubble(if (report.startsWith("\u2705")) "tool" else "error", report)
            AlertDialog.Builder(this).setTitle("اختبار النظام / Self-test").setMessage(report)
                .setPositiveButton("OK", null)
                .setNeutralButton("Share") { _, _ -> val i = Intent(Intent.ACTION_SEND); i.type = "text/plain"; i.putExtra(Intent.EXTRA_TEXT, "ReelCode self-test\n$report"); startActivity(Intent.createChooser(i, "Share report")) }.show()
        }
    }

    private fun maybeMediaDialog() {
        if (!agent.mediaPending()) return
        val items = agent.mediaItems(); if (items.length() == 0) return
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(12), dp(8), dp(12), dp(8))
        val note = TextView(this); note.text = "اختر الصور المناسبة (شيل العلامة عن الغلط). الصور المرفوضة بتتمسح. / Untick wrong photos."; note.textSize = 13f; col.addView(note)
        val boxes = ArrayList<Pair<String, android.widget.CheckBox>>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i); val path = it.optString("path")
            val row = LinearLayout(this); row.orientation = LinearLayout.VERTICAL; row.setPadding(0, dp(8), 0, dp(4))
            val iv = ImageView(this); iv.scaleType = ImageView.ScaleType.CENTER_CROP
            try { val f = Session.project.resolve(path); if (f != null) { val op = android.graphics.BitmapFactory.Options(); op.inSampleSize = 4; val bm = android.graphics.BitmapFactory.decodeFile(f.absolutePath, op); if (bm != null) iv.setImageBitmap(bm) } } catch (_: Throwable) {}
            row.addView(iv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)))
            val cb = android.widget.CheckBox(this); cb.isChecked = true; cb.text = it.optString("title").take(70) + "\n" + it.optString("by").take(40) + " | " + it.optString("license").take(40); cb.textSize = 12f
            row.addView(cb); col.addView(row); boxes.add(path to cb)
        }
        val sv = android.widget.ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("الصور / Photos (${items.length()})").setView(sv)
            .setPositiveButton("تأكيد وابنِ الفيديو") { _, _ ->
                val keep = boxes.filter { it.second.isChecked }.map { it.first }.toSet()
                agent.finishMedia(keep)
                input.setText("تمت الموافقة على ${keep.size} صورة" + (if (keep.size < boxes.size) " وتم حذف ${boxes.size - keep.size} صورة غير مناسبة" else "") + ". ابنِ الفيديو الآن من الصور المعتمدة فقط."); onSend(null)
            }
            .setNegativeButton("اطلب غيرها (اكتب ملاحظاتك)") { _, _ -> input.requestFocus() }
            .setCancelable(false).show()
    }

    private fun showSources() {
        val f = java.io.File(Session.project.dir, "assets/credits.txt")
        val pf = java.io.File(Session.project.dir, "assets/paths.txt")
        val pubs = HashMap<String, String>(); if (pf.exists()) pf.readLines().forEach { l -> val p = l.split(" | "); if (p.size >= 2) pubs[p[0].trim()] = p[1].trim() }
        val lines = if (f.exists()) f.readLines().filter { it.isNotBlank() } else emptyList()
        val sb = StringBuilder("\uD83D\uDCC1 مكان الملفات على الموبايل / Where the files are:\nمدير الملفات > التخزين الداخلي > Pictures / Movies / Music > ReelCode > Fetched\n(Internal storage > Pictures|Movies|Music > ReelCode > Fetched)\n\n")
        for (l in lines) { val p = l.split(" | "); if (p.size >= 4) {
            sb.append("\u2022 ").append(p[1]).append("\n   ").append(p[2]).append("  |  ").append(p[3]).append(if (p.size > 4) "\n   " + p[4] else "")
            val pub = pubs[p[0].trim()]; if (pub != null) sb.append("\n   \uD83D\uDCC2 ").append(pub) else if (p[0].trim().startsWith("assets/")) sb.append("\n   (inside the app: ").append(p[0].trim()).append(")")
            sb.append("\n\n") } }
        val txt = if (lines.isEmpty()) "No fetched media or text yet. / لسه مفيش مصادر." else sb.toString()
        val tv = TextView(this); tv.text = txt; tv.setPadding(dp(18), dp(10), dp(18), dp(6)); tv.textSize = 13f; tv.setTextIsSelectable(true)
        val sv = android.widget.ScrollView(this); sv.addView(tv)
        AlertDialog.Builder(this).setTitle("المصادر / Sources (${lines.size})").setView(sv).setPositiveButton("OK", null)
            .setNeutralButton("Copy") { _, _ -> (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("sources", txt)); Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show() }.show()
    }

    private fun showCredits() {
        val tv = TextView(this); tv.text = Credits.text(this); tv.setPadding(dp(18), dp(10), dp(18), dp(6)); tv.textSize = 13f; tv.setTextIsSelectable(true)
        val sv = android.widget.ScrollView(this); sv.addView(tv)
        AlertDialog.Builder(this).setTitle("Open-source credits").setView(sv).setPositiveButton("OK", null).show()
    }

    /** Global media library: everything fetched in any project. Tap = actions (reject / delete / un-reject), search box filters by topic words. */
    private fun showLibrary(q: String) {
        val all = MediaLib.all(); val qt = MediaLib.tokens(q)
        val list = if (qt.isEmpty()) all else all.filter { e -> val t = HashSet<String>(); val ta = e.getJSONArray("tags"); for (i in 0 until ta.length()) t.add(ta.getString(i)); qt.any { it in t } || e.optString("title").lowercase().contains(q.lowercase()) }
        val labels = list.take(300).map { e ->
            val k = when (e.optString("kind")) { "audio" -> "\uD83C\uDFB5"; "video" -> "\uD83C\uDFAC"; else -> "\uD83D\uDDBC" }
            val rj = e.optJSONArray("rejected")?.length() ?: 0
            k + " " + e.optString("title").take(50) + "\n   " + e.optString("license").take(30) + " | used " + e.optInt("uses") + (if (rj > 0) " | REJECTED x$rj" else "")
        }
        val box = android.widget.EditText(this); box.hint = "search topic / ابحث"; box.setText(q); box.setSingleLine(true)
        val lv = android.widget.ListView(this); lv.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(14), dp(6), dp(14), 0)
        col.addView(box); col.addView(lv, LinearLayout.LayoutParams(-1, dp(380)))
        val dlg = AlertDialog.Builder(this).setTitle("المكتبة / Library (${all.size}, ${MediaLib.totalBytes() / 1048576} MB)").setView(col)
            .setPositiveButton("Search") { _, _ -> showLibrary(box.text.toString()) }.setNegativeButton("Close", null).show()
        lv.setOnItemClickListener { _, _, pos, _ ->
            val e = list[pos]
            AlertDialog.Builder(this).setTitle(e.optString("title").take(60)).setMessage(MediaLib.describe(e) + "\n" + e.optString("page"))
                .setPositiveButton("Reject (never offer again)") { _, _ -> MediaLib.reject(e.optString("id"), box.text.toString().ifBlank { e.optString("title") }); dlg.dismiss(); showLibrary(q) }
                .setNeutralButton("Delete") { _, _ -> MediaLib.delete(e.optString("id")); dlg.dismiss(); showLibrary(q) }
                .setNegativeButton("Allow again") { _, _ -> MediaLib.unreject(e.optString("id")); dlg.dismiss(); showLibrary(q) }.show()
        }
    }

    private fun maybeScriptDialog() {
        if (!agent.scriptPending()) return
        val tv = TextView(this); tv.text = agent.scriptDisplay(); tv.setPadding(dp(18), dp(10), dp(18), dp(6)); tv.textSize = 14f
        val sv = android.widget.ScrollView(this); sv.addView(tv)
        AlertDialog.Builder(this).setTitle("السكريبت / Script").setView(sv)
            .setPositiveButton("موافق، ابنِ الفيديو") { _, _ ->
                agent.approveScript()
                input.setText("تمت الموافقة على السكريبت. ابنِ الفيديو الآن كاملاً حسب السكريبت المعتمد."); onSend(null)
            }
            .setNegativeButton("تعديل (اكتب ملاحظاتك)") { _, _ -> input.requestFocus() }
            .setCancelable(false).show()
    }

    private fun startExportUi() {
        if (Session.exporting) { exporter.cancel(); return }
        val w = tl.root.optInt("width", 720); val h = tl.root.optInt("height", 1280); val fps = tl.root.optInt("fps", 30)
        val dur = tl.duration()
        val perf = Session.app.getSharedPreferences("rc_misc", 0).getFloat("export_fps", 0f)   // frames/s measured at 720x1280
        fun est(pixels: Double): String = if (perf <= 0f) "الوقت غير معروف بعد (شغّل زر الاختبار مرة)" else { val sec = dur * fps / (perf * (720.0 * 1280.0 / pixels)); "الوقت المتوقع حوالي " + (if (sec < 90) "${sec.toInt()} ث" else "${(sec / 60).toInt() + 1} د") }
        val k = 540.0 / Math.min(w, h)
        val items = ArrayList<String>(); items.add("كامل ${w}x$h: " + est(w.toDouble() * h))
        if (k < 1.0) items.add("مسودة سريعة (540p): " + est(w * k * h * k))
        AlertDialog.Builder(this).setTitle("تصدير / Export  (${"%.0f".format(dur)}s)").setItems(items.toTypedArray()) { _, i ->
            startExport("reel_" + (System.currentTimeMillis() / 1000) + (if (i == 1) "_draft" else ""), i == 1) { }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun draftRoot(src: JSONObject): JSONObject {
        val r = JSONObject(src.toString()); val w = r.optInt("width", 720); val h = r.optInt("height", 1280)
        val k = 540.0 / Math.min(w, h); if (k >= 1.0) return r
        fun ev(x: Double) = (Math.round(x / 2.0) * 2).toInt().coerceAtLeast(2)
        r.put("width", ev(w * k)).put("height", ev(h * k))
        val tr = r.optJSONArray("tracks") ?: return r
        for (i in 0 until tr.length()) { val t = tr.getJSONObject(i); val cs = t.optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j)
                for (key in listOf("size", "stroke", "strokeW", "shadowR")) if (c.has(key) && c.optDouble(key, 0.0) > 0) c.put(key, Math.max(1.0, Math.round(c.optDouble(key) * k * 10) / 10.0)) } }
        return r
    }

    private fun startExport(rawName: String, draft: Boolean = false, finish: (String) -> Unit) {
        if (Session.exporting) { finish("error: already exporting"); return }
        if (tl.duration() <= 0.0) { finish("error: timeline is empty"); addBubble("error", "Timeline is empty."); return }
        stopPlayback()
        Session.exporting = true
        exportBtn.text = "Cancel"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val name = rawName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "reel" }
        val tmp = File(project.outDir, "$name.mp4")
        val snap = if (draft) draftRoot(tl.root) else JSONObject(tl.root.toString())
        val spec: AudioSpec? = null
        val progLine = addBubble("tool", "Exporting 0%")
        Notif.begin(Session.app, "Exporting video 0%")
        DebugLog.log("export start ${snap.optInt("width")}x${snap.optInt("height")} dur=${tl.duration()}")
        var lastPct = -1
        val expT0 = System.currentTimeMillis()
        exporter.start(snap, tmp, spec, { f, total ->
            val pct = f * 100 / Math.max(1, total)
            progLine.text = "Exporting $pct%"
            if (pct != lastPct && pct % 5 == 0) { lastPct = pct; Notif.update(Session.app, "Exporting video $pct%") }
        }) { res ->
            Notif.end(Session.app)
            DebugLog.log("export finished: " + res.take(160))
            try { if (res.startsWith("ok:")) { val secs = Math.max(0.5, (System.currentTimeMillis() - expT0) / 1000.0); val frames = tl.duration() * snap.optInt("fps", 30); val fpsNow = frames / secs * (snap.optInt("width", 720).toDouble() * snap.optInt("height", 1280) / (720.0 * 1280.0)); if (fpsNow > 0.5) Session.app.getSharedPreferences("rc_misc", 0).edit().putFloat("export_fps", fpsNow.toFloat()).apply() } } catch (_: Throwable) {}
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
                        try { val pj = File(Session.project.dir.parentFile, "plan.json"); val plan0 = if (pj.exists()) JSONObject(pj.readText()) else null
                            Variety.record(Session.app, Session.project.dir.parentFile, Session.tl.root, plan0, "export $name") } catch (e: Throwable) { DebugLog.log("record failed: " + e.message) }
                        try { Cleanup.afterExport(Session.project, Session.tl.root) } catch (e: Throwable) { DebugLog.log("cleanup failed: " + e.message) }
                        maybeRating(expT0)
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
    private fun showSkills() {
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(12), dp(8), dp(12), dp(8))
        val note = TextView(this); note.textSize = 12f
        note.text = "Skills are instructions the agent follows. Switch each on or off. Tap a name to read or edit it. More active skills use more of the model's context."
        col.addView(note)
        lateinit var dlg: AlertDialog
        fun rebuild() {
            while (col.childCount > 1) col.removeViewAt(1)
            for (s in Skills.all(this)) {
                val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL
                val cb = android.widget.CheckBox(this); cb.isChecked = s.enabled
                cb.setOnCheckedChangeListener { _, on -> Skills.setEnabled(this, s, on) }
                row.addView(cb)
                val nm = TextView(this); nm.text = (if (s.builtin) "\u2605 " else "") + s.name; nm.textSize = 15f; nm.setTextColor(0xFF111827.toInt())
                nm.setOnClickListener { skillEditor(s) { dlg.dismiss(); showSkills() } }
                row.addView(nm, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                col.addView(row)
            }
        }
        rebuild()
        val sv = ScrollView(this); sv.addView(col)
        dlg = AlertDialog.Builder(this).setTitle("Skills").setView(sv)
            .setPositiveButton("Add") { _, _ -> skillEditor(null) { showSkills() } }
            .setNeutralButton("Import file") { _, _ ->
                val i = Intent(Intent.ACTION_GET_CONTENT); i.type = "*/*"; i.addCategory(Intent.CATEGORY_OPENABLE)
                startActivityForResult(Intent.createChooser(i, "Import skill (.txt / .md)"), 8)
            }
            .setNegativeButton("Close", null).show()
    }

    private fun skillEditor(s: Skills.Skill?, after: () -> Unit) {
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(16), dp(8), dp(16), dp(8))
        val name = EditText(this); name.hint = "Skill name"; name.setText(s?.name ?: ""); name.setSingleLine(true)
        val text = EditText(this); text.hint = "Instructions the agent should follow"; text.setText(s?.text ?: ""); text.minLines = 8; text.gravity = Gravity.TOP
        text.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        if (s?.builtin == true) { name.isEnabled = false; text.isEnabled = false }
        col.addView(name); col.addView(text)
        val sv = ScrollView(this); sv.addView(col)
        val b = AlertDialog.Builder(this).setTitle(if (s == null) "New skill" else "Skill").setView(sv)
        if (s?.builtin != true) {
            b.setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "Skill" }
                Skills.upsert(this, s?.id, n, text.text.toString()); after()
            }
            if (s != null) b.setNeutralButton("Delete") { _, _ -> Skills.delete(this, s.id); after() }
        }
        b.setNegativeButton("Close") { _, _ -> after() }.show()
    }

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
        val lim0 = prefs.limits(prefs.model)
        val limInfo = TextView(this); limInfo.textSize = 11f
        limInfo.text = prefs.limitsInfo(prefs.model)
        col.addView(limInfo)
        val ctxOv = field("Context length override (leave empty = automatic)", if (prefs.ctxOverride > 0) prefs.ctxOverride.toString() else "", false)
        val outOv = field("Max output tokens override (leave empty = automatic)", if (prefs.outOverride > 0) prefs.outOverride.toString() else "", false)
        val eff = field("Thinking level: smart (default, the app picks per step), off, low, medium, high. High = deep reasoning with a long time limit (up to 15 min per step), low/off = fast.", prefs.effort, false)
        val sep = TextView(this); sep.text = "Free media sources (optional keys, typed here only). Openverse, Wikimedia and Iconify need no key."; sep.textSize = 12f; sep.setPadding(0, dp(12), 0, 0); col.addView(sep)
        val kPexels = field("Pexels API key (photos + videos)", prefs.keyOf("pexels"), true)
        val kPixabay = field("Pixabay API key (photos + videos)", prefs.keyOf("pixabay"), true)
        val kUnsplash = field("Unsplash Access Key (photos)", prefs.keyOf("unsplash"), true)
        val kFreesound = field("Freesound API key (sound effects + music)", prefs.keyOf("freesound"), true)
        val kGiphy = field("Giphy API key (animated stickers/clips, \"Powered by GIPHY\")", prefs.keyOf("giphy"), true)
        val vsep = TextView(this); vsep.text = "Vision checker (optional): a separate model that looks at a few rendered frames and critiques layout. Leave base URL and key empty to reuse the main provider."; vsep.textSize = 12f; vsep.setPadding(0, dp(12), 0, 0)
        col.addView(vsep)
        val vOn = field("Vision on/off (on or off)", if (prefs.visionOn) "on" else "off", false)
        val vBase = field("Vision base URL (empty = same as above)", prefs.visionBase, false)
        val vKey = field("Vision API key (empty = same key)", prefs.visionKey, true)
        val vModel = field("Vision model (empty = nvidia/nemotron-3.5-super-vl-120b-a12b)", prefs.visionModel, false)
        val aOn = field("Sound director on/off (on or off). It only DECIDES music mood/tempo/effects and ranks tracks; it never makes audio", if (prefs.audioOn) "on" else "off", false)
        val aBase = field("Sound director base URL", prefs.audioBase, false)
        val aKey = field("Sound director API key (empty = vision key, then main key)", prefs.audioKey, true)
        val aModel = field("Sound director model", prefs.audioModel, false)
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
                        AlertDialog.Builder(this).setTitle("${list.size} models").setItems(list.toTypedArray()) { _, which ->
                            model.setText(list[which])
                            val mt = Http.lastMeta[list[which]]
                            if (mt != null && (mt.ctx > 0 || mt.out > 0)) prefs.learn(list[which], mt.ctx, mt.out)
                            limInfo.text = prefs.limitsInfo(list[which])
                        }.show()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { fetch.isEnabled = true; Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }
        col.addView(fetch, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = dp(8) })
        val sv = ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("AI provider").setView(sv)
            .setPositiveButton("Save") { _, _ ->
                prefs.baseUrl = base.text.toString(); prefs.apiKey = key.text.toString(); prefs.model = model.text.toString()
                prefs.ctxOverride = ctxOv.text.toString().trim().toIntOrNull() ?: 0
                prefs.outOverride = outOv.text.toString().trim().toIntOrNull() ?: 0
                prefs.effort = Think.norm(eff.text.toString())
                prefs.visionOn = vOn.text.toString().trim().lowercase() != "off"; prefs.visionBase = vBase.text.toString(); prefs.visionKey = vKey.text.toString(); prefs.visionModel = vModel.text.toString()
                prefs.audioOn = aOn.text.toString().trim().lowercase() != "off"; prefs.audioBase = aBase.text.toString(); prefs.audioKey = aKey.text.toString(); prefs.audioModel = aModel.text.toString()
                prefs.setKey("pexels", kPexels.text.toString()); prefs.setKey("pixabay", kPixabay.text.toString())
                prefs.setKey("unsplash", kUnsplash.text.toString()); prefs.setKey("freesound", kFreesound.text.toString()); prefs.setKey("giphy", kGiphy.text.toString())
            }
            .setNegativeButton("Cancel", null).show()
    }
}
