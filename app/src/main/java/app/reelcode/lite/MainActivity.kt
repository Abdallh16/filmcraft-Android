package app.reelcode.lite

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity(), Host {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var project: Project
    private lateinit var agent: Agent
    private lateinit var webView: WebView
    private lateinit var previewBox: FrameLayout
    private lateinit var renderer: Renderer
    private lateinit var chatList: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: Button
    private lateinit var playBtn: Button
    private lateinit var seek: SeekBar
    private lateinit var timeLabel: TextView

    private var compW = 720
    private var compH = 1280
    private var duration = 3.0
    private var playing = false
    private var playStartMs = 0L
    private var rendering = false
    private var busy = false
    private var pageLatch: CountDownLatch? = null
    private val consoleErrors = ArrayList<String>()
    private val pendingAdded = ArrayList<String>()
    private val compUrl get() = "file://" + File(project.dir, "composition.html").absolutePath

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    inner class Bridge {
        @JavascriptInterface
        fun frameReady(g: Int) { handler.post { renderer.onFrameReady(g) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        prefs = Prefs(this)
        project = Project(this)
        project.ensureDefault()
        agent = Agent(prefs, project, this)
        buildUi()
        renderer = Renderer(webView, handler)
        applySize(compW, compH)
        webView.loadUrl(compUrl)
        for ((role, text) in agent.displayHistory()) addBubble(role, text)
        if (Build.VERSION.SDK_INT in 23..28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        val crash = CrashLog.take(this)
        if (crash != null) showCrash(crash)
        if (prefs.apiKey.isEmpty() || prefs.model.isEmpty()) addBubble("tool", "Open ⚙ and set the API base URL, key and model first.")
    }

    private fun showCrash(text: String) {
        val tv = TextView(this)
        tv.text = text.take(3000)
        tv.setTextIsSelectable(true)
        tv.textSize = 11f
        tv.setPadding(dp(12), dp(8), dp(12), dp(8))
        val sv = ScrollView(this); sv.addView(tv)
        AlertDialog.Builder(this).setTitle("App crashed last time").setView(sv)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("crash", text))
            }
            .setNegativeButton("Close", null).show()
    }

    // ---------- UI ----------
    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.WHITE)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(4), dp(8), dp(4))
        val title = TextView(this)
        title.text = "ReelCode"
        title.textSize = 18f
        title.setTypeface(null, Typeface.BOLD)
        bar.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun tb(label: String, f: () -> Unit): Button {
            val b = Button(this); b.text = label; b.isAllCaps = false
            b.setOnClickListener { f() }
            bar.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)))
            return b
        }
        tb("+Media") { pickMedia() }
        tb("Clear chat") { agent.clear(); chatList.removeAllViews() }
        tb("⚙") { showSettings() }
        root.addView(bar)

        previewBox = FrameLayout(this)
        previewBox.setBackgroundColor(Color.BLACK)
        previewBox.clipChildren = true
        webView = WebView(this)
        webView.setBackgroundColor(Color.BLACK)
        val s = webView.settings
        s.javaScriptEnabled = true
        s.allowFileAccess = true
        s.allowFileAccessFromFileURLs = true
        s.allowUniversalAccessFromFileURLs = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        s.useWideViewPort = true
        s.loadWithOverviewMode = false
        s.cacheMode = WebSettings.LOAD_NO_CACHE
        webView.addJavascriptInterface(Bridge(), "RC")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR && consoleErrors.size < 10)
                    consoleErrors.add("${cm.message()} (line ${cm.lineNumber()})")
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                pageLatch?.countDown()
                if (!rendering) readMeta { o -> if (o != null) onMeta(o) }
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Toast.makeText(this@MainActivity, "WebView process died, restart the app", Toast.LENGTH_LONG).show()
                CrashLog.note(this@MainActivity, "WebView render process gone (crashed=${detail.didCrash()})")
                return true
            }
        }
        previewBox.addView(webView, FrameLayout.LayoutParams(compW, compH))
        root.addView(previewBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 5f))
        previewBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }

        val tl = LinearLayout(this)
        tl.orientation = LinearLayout.HORIZONTAL
        tl.gravity = Gravity.CENTER_VERTICAL
        tl.setPadding(dp(8), 0, dp(8), 0)
        playBtn = Button(this)
        playBtn.text = "▶"
        playBtn.setOnClickListener { togglePlay() }
        tl.addView(playBtn, LinearLayout.LayoutParams(dp(56), dp(44)))
        seek = SeekBar(this)
        seek.max = 1000
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && !rendering) { seekTo(duration * p / 1000.0) }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { stopPlayback() }
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        tl.addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeLabel = TextView(this)
        timeLabel.text = "0.0 / 0.0"
        timeLabel.textSize = 12f
        tl.addView(timeLabel)
        val renderBtn = Button(this); renderBtn.text = "Render"; renderBtn.isAllCaps = false
        renderBtn.setOnClickListener { manualRender() }
        tl.addView(renderBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)))
        root.addView(tl)

        chatScroll = ScrollView(this)
        chatList = LinearLayout(this)
        chatList.orientation = LinearLayout.VERTICAL
        chatList.setPadding(dp(8), dp(4), dp(8), dp(4))
        chatScroll.addView(chatList)
        root.addView(chatScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 4f))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(dp(8), dp(4), dp(8), dp(4))
        input = EditText(this)
        input.hint = "Tell the agent what to make..."
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.maxLines = 4
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sendBtn = Button(this)
        sendBtn.text = "Send"
        sendBtn.isAllCaps = false
        sendBtn.setOnClickListener { onSend() }
        row.addView(sendBtn)
        root.addView(row)
        setContentView(root)
    }

    private fun addBubble(role: String, text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(10), dp(6), dp(10), dp(6))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(4)
        when (role) {
            "user" -> { tv.setBackgroundColor(0xFFDCEBFF.toInt()); lp.gravity = Gravity.END; tv.textSize = 15f }
            "assistant" -> { tv.setBackgroundColor(0xFFEFEFEF.toInt()); lp.gravity = Gravity.START; tv.textSize = 15f }
            "error" -> { tv.setBackgroundColor(0xFFFFE0E0.toInt()); tv.textSize = 12f }
            else -> { tv.setTextColor(0xFF666666.toInt()); tv.textSize = 12f }
        }
        chatList.addView(tv, lp)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    // ---------- preview ----------
    private fun applySize(w: Int, h: Int) {
        compW = w; compH = h
        webView.layoutParams = FrameLayout.LayoutParams(w, h)
        fit()
    }

    private fun fit() {
        val bw = previewBox.width.toFloat()
        val bh = previewBox.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val sc = Math.min(bw / compW, bh / compH)
        webView.pivotX = 0f
        webView.pivotY = 0f
        webView.scaleX = sc
        webView.scaleY = sc
        webView.translationX = (bw - compW * sc) / 2f
        webView.translationY = (bh - compH * sc) / 2f
    }

    private fun unwrap(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return try { JSONTokener(raw).nextValue() as? String } catch (_: Throwable) { null }
    }

    private val metaJs = "(function(){var r={};try{r.w=window.WIDTH;r.h=window.HEIGHT;r.fps=window.FPS;r.d=window.DURATION;r.seek=typeof window.seek}catch(e){r.err=String(e)};return JSON.stringify(r)})()"

    private fun readMeta(cb: (JSONObject?) -> Unit) {
        webView.evaluateJavascript(metaJs) { raw ->
            val s = unwrap(raw)
            cb(try { if (s == null) null else JSONObject(s) } catch (_: Throwable) { null })
        }
    }

    private fun onMeta(o: JSONObject) {
        val w = o.optInt("w", 0)
        val h = o.optInt("h", 0)
        val d = o.optDouble("d", 0.0)
        if (w in 64..2000 && h in 64..2000 && (w != compW || h != compH)) {
            applySize(w, h)
        }
        if (d > 0 && !d.isNaN()) duration = d
        updateTime(0.0)
    }

    private fun seekTo(t: Double) {
        webView.evaluateJavascript("try{window.seek($t)}catch(e){console.error('seek: '+e)}", null)
        updateTime(t)
    }

    private fun updateTime(t: Double) {
        timeLabel.text = "%.1f / %.1f".format(t, duration)
        if (!rendering) seek.progress = if (duration > 0) Math.min(1000, (t / duration * 1000).toInt()) else 0
    }

    private val playTick = object : Runnable {
        override fun run() {
            if (!playing || rendering) return
            val el = (SystemClock.elapsedRealtime() - playStartMs) / 1000.0
            val t = if (duration > 0) el % duration else 0.0
            seekTo(t)
            handler.postDelayed(this, 40)
        }
    }

    private fun togglePlay() { if (playing) stopPlayback() else startPlayback() }
    private fun startPlayback() {
        if (rendering) return
        playing = true
        playBtn.text = "⏸"
        playStartMs = SystemClock.elapsedRealtime() - (seek.progress / 1000.0 * duration * 1000).toLong()
        handler.post(playTick)
    }
    private fun stopPlayback() { playing = false; playBtn.text = "▶" }

    // ---------- chat ----------
    private fun onSend() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || busy) return
        if (prefs.apiKey.isEmpty() || prefs.model.isEmpty() || prefs.baseUrl.isEmpty()) { showSettings(); return }
        var msg = text
        if (pendingAdded.isNotEmpty()) {
            msg = "[Files the user added to the project: ${pendingAdded.joinToString(", ")}]\n$text"
            pendingAdded.clear()
        }
        input.setText("")
        addBubble("user", text)
        busy = true
        sendBtn.isEnabled = false
        val waiting = addBubble("tool", "…")
        Thread {
            try {
                val reply = agent.send(msg)
                runOnUiThread {
                    chatList.removeView(waiting)
                    if (reply.isNotEmpty()) addBubble("assistant", reply)
                    webView.loadUrl(compUrl)
                }
            } catch (e: Throwable) {
                runOnUiThread { chatList.removeView(waiting); addBubble("error", "${e.javaClass.simpleName}: ${e.message}") }
            } finally {
                runOnUiThread { busy = false; sendBtn.isEnabled = true }
            }
        }.start()
    }

    override fun say(text: String) { runOnUiThread { addBubble("tool", text) } }

    // ---------- Host: tools needing the UI ----------
    override fun previewCheck(): String {
        val latch = CountDownLatch(1)
        runOnUiThread { stopPlayback(); consoleErrors.clear(); pageLatch = latch; webView.loadUrl(compUrl) }
        if (!latch.await(20, TimeUnit.SECONDS)) return "error: page did not finish loading"
        Thread.sleep(600)
        val got = CountDownLatch(1)
        var result = ""
        runOnUiThread {
            webView.evaluateJavascript("(function(){var r={};try{r.w=window.WIDTH;r.h=window.HEIGHT;r.fps=window.FPS;r.d=window.DURATION;r.seek=typeof window.seek;if(r.seek==='function'){var d=r.d||1;window.seek(0);window.seek(d/2);window.seek(d);window.seek(0)}}catch(e){r.err=String(e)};return JSON.stringify(r)})()") { raw ->
                result = unwrap(raw) ?: "{}"
                got.countDown()
            }
        }
        if (!got.await(10, TimeUnit.SECONDS)) return "error: page script did not respond"
        Thread.sleep(300)
        val o = try { JSONObject(result) } catch (_: Throwable) { JSONObject() }
        val problems = ArrayList<String>()
        if (o.optString("seek") != "function") problems.add("window.seek is not defined as a function")
        if (o.optInt("w", 0) < 64 || o.optInt("h", 0) < 64) problems.add("window.WIDTH / window.HEIGHT missing")
        if (o.optDouble("d", 0.0) <= 0.0) problems.add("window.DURATION missing")
        if (o.has("err")) problems.add("script error: " + o.optString("err"))
        if (o.optInt("w", 0) % 2 != 0 || o.optInt("h", 0) % 2 != 0) problems.add("WIDTH and HEIGHT must be even numbers")
        problems.addAll(consoleErrors.map { "console error: $it" })
        return if (problems.isEmpty()) "ok: ${o.optInt("w")}x${o.optInt("h")} @${o.optInt("fps", 30)}fps, ${o.optDouble("d")}s"
        else "problems:\n" + problems.joinToString("\n")
    }

    override fun render(args: JSONObject): String {
        val latch = CountDownLatch(1)
        var result = "error: render timed out"
        runOnUiThread { doRender(args) { r -> result = r; latch.countDown() } }
        if (!latch.await(25, TimeUnit.MINUTES)) { runOnUiThread { renderer.cancel() }; return result }
        return result
    }

    private fun manualRender() {
        if (rendering || busy) return
        addBubble("tool", "Rendering…")
        doRender(JSONObject().put("name", "reel_" + (System.currentTimeMillis() / 1000))) { r ->
            addBubble(if (r.startsWith("ok")) "tool" else "error", r)
        }
    }

    private fun doRender(args: JSONObject, finish: (String) -> Unit) {
        if (rendering || renderer.running) { finish("error: already rendering"); return }
        stopPlayback()
        readMeta { o ->
            try {
                if (o == null) { finish("error: composition not loaded"); return@readMeta }
                val w = o.optInt("w", 0)
                val h = o.optInt("h", 0)
                val d = o.optDouble("d", 0.0)
                if (o.optString("seek") != "function") { finish("error: window.seek missing"); return@readMeta }
                if (w < 64 || h < 64 || d <= 0.0) { finish("error: composition must define WIDTH, HEIGHT, DURATION"); return@readMeta }
                if (w % 2 != 0 || h % 2 != 0 || w > 1920 || h > 1920 || w.toLong() * h > 2_100_000L) {
                    finish("error: size ${w}x$h not supported (even numbers, max 1920 side, max ~2MP)"); return@readMeta
                }
                if (d > 600) { finish("error: duration too long (max 600 s)"); return@readMeta }
                val fps = (if (args.has("fps")) args.optInt("fps", 30) else o.optInt("fps", 30)).coerceIn(5, 30)
                val audio = args.optString("audio", "").let { if (it.isBlank()) null else project.resolve(it) }
                if (audio != null && !audio.exists()) { finish("error: audio file not found"); return@readMeta }
                val name = args.optString("name", "video").replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "video" }
                val canPublic = Build.VERSION.SDK_INT >= 29 ||
                    checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                val outFile = if (canPublic && Build.VERSION.SDK_INT <= 28)
                    File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "ReelCode"), "$name.mp4")
                else File(project.outDir, "$name.mp4")
                rendering = true
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                applySize(w, h)
                timeLabel.text = "rendering 0%"
                handler.postDelayed({
                    renderer.start(outFile, w, h, fps, d, audio,
                        { f, tot -> timeLabel.text = "rendering ${f * 100 / tot}%" },
                        { res ->
                            rendering = false
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            webView.setLayerType(View.LAYER_TYPE_NONE, null)
                            if (res.startsWith("ok")) MediaScannerConnection.scanFile(this, arrayOf(outFile.absolutePath), arrayOf("video/mp4"), null)
                            seekTo(0.0)
                            finish(if (res.startsWith("ok") && !canPublic) "$res (saved in app folder, storage permission not granted)" else res)
                        })
                }, 700)
            } catch (e: Throwable) {
                rendering = false
                finish("error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    // ---------- media ----------
    private fun pickMedia() {
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = "*/*"
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(Intent.createChooser(i, "Add media"), 7)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7 || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.data?.let { uris.add(it) }
        val cd = data.clipData
        if (cd != null) for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri)
        Thread {
            for (u in uris.distinct()) {
                try {
                    var name = "file_" + System.currentTimeMillis()
                    contentResolver.query(u, null, null, null, null)?.use { c ->
                        val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && ix >= 0) name = c.getString(ix) ?: name
                    }
                    name = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(project.dir, "assets/$name")
                    dest.parentFile?.mkdirs()
                    contentResolver.openInputStream(u)?.use { ins -> dest.outputStream().use { ins.copyTo(it) } }
                    runOnUiThread { pendingAdded.add("assets/$name"); addBubble("tool", "Added assets/$name (${dest.length() / 1024} KB)") }
                } catch (e: Throwable) {
                    runOnUiThread { addBubble("error", "Add media failed: ${e.message}") }
                }
            }
        }.start()
    }

    // ---------- settings ----------
    private fun showSettings() {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(8), dp(16), dp(8))
        fun field(label: String, value: String, pw: Boolean): EditText {
            val tv = TextView(this); tv.text = label; tv.textSize = 12f
            col.addView(tv)
            val e = EditText(this)
            e.setText(value)
            e.setSingleLine(true)
            e.inputType = if (pw) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            col.addView(e)
            return e
        }
        val base = field("Base URL (OpenAI compatible)", prefs.baseUrl, false)
        val key = field("API key", prefs.apiKey, true)
        val model = field("Model", prefs.model, false)
        val fetch = Button(this)
        fetch.text = "Fetch models"
        fetch.isAllCaps = false
        fetch.setOnClickListener {
            prefs.baseUrl = base.text.toString(); prefs.apiKey = key.text.toString()
            fetch.isEnabled = false
            Thread {
                try {
                    val list = Http.listModels(prefs.baseUrl, prefs.apiKey)
                    runOnUiThread {
                        fetch.isEnabled = true
                        if (list.isEmpty()) { Toast.makeText(this, "No models returned", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                        AlertDialog.Builder(this).setTitle("${list.size} models")
                            .setItems(list.toTypedArray()) { _, which -> model.setText(list[which]) }.show()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { fetch.isEnabled = true; Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }
        col.addView(fetch)
        val sv = ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("AI provider").setView(sv)
            .setPositiveButton("Save") { _, _ ->
                prefs.baseUrl = base.text.toString(); prefs.apiKey = key.text.toString(); prefs.model = model.text.toString()
            }
            .setNegativeButton("Cancel", null).show()
    }

    override fun onPause() { super.onPause(); stopPlayback() }
}
