package app.reelcode.lite

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.File
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject

object Thumbs {
    private val cache = android.util.LruCache<String, Bitmap>(48)
    private val busy = HashSet<String>()
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    fun get(dir: File, src: String, kind: String, inSec: Double, onLoaded: () -> Unit): Bitmap? {
        val key = "$src@${inSec.toInt()}"
        cache.get(key)?.let { return it }
        if (!busy.add(key)) return null
        pool.execute {
            var out: Bitmap? = null
            try {
                val f = File(dir, src)
                if (kind == "image") {
                    val op = BitmapFactory.Options(); op.inJustDecodeBounds = true
                    BitmapFactory.decodeFile(f.absolutePath, op)
                    var ss = 1
                    while (op.outWidth / (ss * 2) >= 160) ss *= 2
                    val o2 = BitmapFactory.Options(); o2.inSampleSize = ss
                    out = BitmapFactory.decodeFile(f.absolutePath, o2)
                } else if (kind == "video") {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(f.absolutePath)
                        val b = r.getFrameAtTime((inSec * 1_000_000).toLong(), android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (b != null) { val w = 160; val h = Math.max(1, b.height * w / Math.max(1, b.width)); out = Bitmap.createScaledBitmap(b, w, h, true); if (out !== b) b.recycle() }
                    } finally { try { r.release() } catch (_: Throwable) {} }
                }
            } catch (_: Throwable) {}
            if (out != null) cache.put(key, out)
            ui.post { busy.remove(key); if (out != null) onLoaded() }
        }
        return null
    }
}

object Waves {
    const val BARS = 400
    private val cache = HashMap<String, FloatArray>()
    private val busy = HashSet<String>()
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    fun get(dir: File, src: String, onLoaded: () -> Unit): FloatArray? {
        synchronized(cache) { cache[src]?.let { return it } }
        if (!busy.add(src)) return null
        pool.execute {
            val p = try { AudioMix.peaks(File(dir, src), BARS) } catch (_: Throwable) { null }
            if (p != null) synchronized(cache) { cache[src] = p }
            ui.post { if (p != null) onLoaded() }
        }
        return null
    }
}

class TimelineView(ctx: Context, private val tl: Timeline, private val cb: Callbacks) : View(ctx) {
    var projectDir: File? = null
    private val pinch = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
            val f = d.scaleFactor
            val focusSec = tOf(d.focusX)
            pps = (pps * f).coerceIn(20f, 500f)
            scaling = true
            invalidate(); return true
        }
    })
    private var scaling = false
    interface Callbacks {
        fun onSeek(t: Double)
        fun onSelect()
        fun onCommit()
        fun onAddLane(type: String)
        fun onJunction(clipId: String)
        fun onCover()
    }

    private val d = resources.displayMetrics.density
    private val labelW = 96 * d
    private val rulerH = 28 * d
    private val rowH = 78 * d
    private val handleW = 24 * d
    // lanes: clips of one track that overlap in time get their own lane so nothing is drawn on top of anything else
    private var rowTop = FloatArray(0); private var rowHt = FloatArray(0); private var laneCnt = IntArray(0)
    private val laneOf = HashMap<String, Int>()
    private var totalH = 0f
    private fun laneH(i: Int) = if (laneCnt[i] > 1) 54 * d else rowH
    private fun layout() {
        val tr = tl.tracks(); val n = tr.length()
        rowTop = FloatArray(n); rowHt = FloatArray(n); laneCnt = IntArray(n); laneOf.clear()
        var y = rulerH
        for (i in 0 until n) {
            val t = tr.getJSONObject(i); val cs = t.getJSONArray("clips")
            val list = ArrayList<JSONObject>(); for (j in 0 until cs.length()) list.add(cs.getJSONObject(j))
            list.sortBy { it.optDouble("start", 0.0) }
            val tol = if (t.optString("type") == "video") 0.35 else 0.03
            val ends = ArrayList<Double>()
            for (c in list) {
                val st = c.optDouble("start", 0.0); var ln = -1
                for (k in ends.indices) if (ends[k] <= st + tol) { ln = k; break }
                if (ln < 0) { if (ends.size < 6) { ends.add(0.0); ln = ends.size - 1 } else ln = 5 }
                ends[ln] = st + c.optDouble("dur", 0.0)
                laneOf[c.optString("id")] = ln
            }
            laneCnt[i] = Math.max(1, ends.size)
            rowTop[i] = y
            rowHt[i] = if (laneCnt[i] > 1) laneCnt[i] * 54 * d + 4 * d else rowH
            y += rowHt[i]
        }
        totalH = y
    }
    private var lastTotal = -1f
    var pps = 90f            // pixels per second
    var scrollSec = 0.0
    var playhead = 0.0
    var selClip: String? = null
    var selTrack: String? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private enum class Mode { NONE, SCRUB, PAN, MOVE, TRIM_L, TRIM_R }
    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var origStart = 0.0
    private var origDur = 0.0
    private var origIn = 0.0
    private var origScroll = 0.0
    private var dragClip: JSONObject? = null
    private var dragTrackIdx = 0

    init { text.textSize = 12 * d }

    private fun badge(kind: String) = when (kind) { "video" -> "\u25B6"; "image" -> "\u25A3"; "text" -> "T"; else -> "\u266A" }

    private fun colorFor(type: String): Int = when (type) {
        "video" -> 0xFF3B82F6.toInt(); "image" -> 0xFF10B981.toInt()
        "text" -> 0xFFF59E0B.toInt(); else -> 0xFFA855F7.toInt()
    }

    /** VN style: the playhead is fixed at the centre of the lane area and the timeline scrolls under it. */
    private fun cx() = labelW + (width - labelW) * 0.2f
    private fun xOf(t: Double) = cx() + ((t - playhead) * pps).toFloat()
    private fun tOf(x: Float) = (x - cx()) / pps + playhead
    private var origPlayhead = 0.0
    private var pendingSel: JSONObject? = null
    private var pendingRow = 0

    private fun hint(type: String) = when (type) { "text" -> "استخدم + على اليسار لإضافة نص / ترجمة"; "image" -> "استخدم + على اليسار لإضافة ملصق / تراكب"; "video" -> "استخدم + على اليسار لإضافة فيديو"; else -> "استخدم + على اليسار لإضافة موسيقى" }

    /** Junction "+" markers: between touching clips (transition) and after the last clip of a track (add more). */
    private inline fun forJunctions(block: (x: Float, cy: Float, clip: JSONObject?, type: String, row: Int) -> Unit) {
        layout()
        val tracks = tl.tracks()
        for (i in 0 until tracks.length()) {
            val tr = tracks.getJSONObject(i); val type = tr.optString("type"); if (type == "audio" || type == "text") continue
            val cs = tr.getJSONArray("clips"); val list = ArrayList<JSONObject>()
            for (j in 0 until cs.length()) list.add(cs.getJSONObject(j))
            if (list.isEmpty()) continue
            list.sortBy { it.optDouble("start", 0.0) }
            val cy = rowTop[i] + rowH / 2
            for (k in 1 until list.size) {
                val a = list[k - 1]; val b = list[k]
                if (Math.abs(a.optDouble("start", 0.0) + a.optDouble("dur", 0.0) - b.optDouble("start", 0.0)) < 0.08) block(xOf(b.optDouble("start", 0.0)), cy, b, type, i)
            }
            val last = list.last()
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        layout()
        setMeasuredDimension(MeasureSpec.getSize(w), (Math.max(totalH, rulerH + rowH) + 8 * d).toInt())
    }

    fun followPlayhead() {
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF1B1D24.toInt())
        layout()
        if (totalH != lastTotal) { lastTotal = totalH; post { requestLayout() } }
        val tracks = tl.tracks()
        // rows
        for (i in 0 until tracks.length()) {
            val top = rowTop[i]
            paint.color = if (i % 2 == 0) 0xFF23262F.toInt() else 0xFF1F222A.toInt()
            c.drawRect(0f, top, width.toFloat(), top + rowHt[i], paint)
            if (laneCnt[i] > 1) { paint.color = 0xFF2E3340.toInt(); for (q in 1 until laneCnt[i]) c.drawRect(labelW, top + q * laneH(i), width.toFloat(), top + q * laneH(i) + 1.5f * d, paint) }
            val tr = tracks.getJSONObject(i)
            val type = tr.optString("type")
            val cs = tr.getJSONArray("clips")
            if (cs.length() == 0) {
                paint.color = 0xFF2A3040.toInt()
                c.drawRoundRect(RectF(labelW + 8 * d, top + 6 * d, width - 8 * d, top + rowH - 6 * d), 8 * d, 8 * d, paint)
                text.color = 0xFF8B93A5.toInt(); text.textSize = 13 * d
                c.drawText(hint(type), labelW + 22 * d, top + rowH / 2 + 5 * d, text); text.textSize = 12 * d
            }
            for (j in 0 until cs.length()) {
                val cl = cs.getJSONObject(j)
                val x0 = xOf(cl.optDouble("start", 0.0))
                val x1 = xOf(cl.optDouble("start", 0.0) + cl.optDouble("dur", 0.0))
                if (x1 < labelW || x0 > width) continue
                val lt = top + (laneOf[cl.optString("id")] ?: 0) * laneH(i); rect.set(Math.max(x0, labelW), lt + 4 * d, x1, lt + laneH(i) - 4 * d)
                val kind = clipKind(tr, cl)
                paint.color = colorFor(kind)
                paint.alpha = if (tr.optBoolean("muted", false) || tr.optBoolean("hidden", false) || cl.optBoolean("hidden", false)) 90 else 255
                c.drawRoundRect(rect, 6 * d, 6 * d, paint)
                paint.alpha = 255
                // thumbnail strip for image and video clips
                val dir = projectDir
                if ((kind == "image" || kind == "video") && dir != null) {
                    val th = Thumbs.get(dir, cl.optString("src"), kind, cl.optDouble("in", 0.0)) { invalidate() }
                    if (th != null) {
                        c.save()
                        c.clipRect(rect.left + 2 * d, rect.top + 2 * d, rect.right - 2 * d, rect.bottom - 2 * d)
                        val h = rect.height() - 4 * d
                        val w = h * th.width / Math.max(1, th.height)
                        var x = x0
                        while (x < rect.right) {
                            if (x + w > rect.left) c.drawBitmap(th, null, RectF(x, rect.top + 2 * d, x + w, rect.top + 2 * d + h), null)
                            x += w
                        }
                        c.restore()
                    }
                }
                if (kind == "audio" && dir != null) {
                    val pk = Waves.get(dir, cl.optString("src")) { invalidate() }
                    val sd = cl.optDouble("srcDur", 0.0)
                    if (pk != null && sd > 0) {
                        paint.color = 0xCCFFFFFF.toInt()
                        val mid = (rect.top + rect.bottom - 16 * d) / 2
                        val amp = (rect.height() - 20 * d) / 2
                        var x = Math.max(x0, rect.left)
                        val sp = cl.optDouble("speed", 1.0)
                        while (x < rect.right) {
                            val st = cl.optDouble("in", 0.0) + (x - x0) / pps * sp
                            val bi = (st / sd * Waves.BARS).toInt()
                            if (bi in 0 until Waves.BARS) { val a = Math.max(1f, pk[bi] * amp); c.drawRect(x, mid - a, x + 2 * d, mid + a, paint) }
                            x += 3 * d
                        }
                    }
                }
                val sel = cl.optString("id") == selClip
                if (sel) {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.5f * d; paint.color = 0xFFFFFFFF.toInt()
                    c.drawRoundRect(rect, 6 * d, 6 * d, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = 0xFFFFFFFF.toInt()
                    val gh = Math.min(26 * d, rect.height() - 10 * d)
                    val gy = (rect.top + rect.bottom) / 2 - gh / 2
                    c.drawRoundRect(RectF(rect.left, rect.top, rect.left + 12 * d, rect.bottom), 6 * d, 6 * d, paint)
                    c.drawRoundRect(RectF(rect.right - 12 * d, rect.top, rect.right, rect.bottom), 6 * d, 6 * d, paint)
                    paint.color = 0xFF374151.toInt()
                    text.color = 0xFF374151.toInt(); text.textSize = 16 * d; text.textAlign = Paint.Align.CENTER
                    c.drawText("\u2212", rect.left + 6 * d, (rect.top + rect.bottom) / 2 + 6 * d, text)
                    c.drawText("+", rect.right - 6 * d, (rect.top + rect.bottom) / 2 + 6 * d, text)
                    text.textAlign = Paint.Align.LEFT; text.textSize = 12 * d
                }
                c.save()
                c.clipRect(rect.left + 12 * d, rect.top, rect.right - 12 * d, rect.bottom)
                val label = when (kind) {
                    "text" -> cl.optString("text").replace('\n', ' ')
                    else -> cl.optString("name").ifEmpty { cl.optString("src").substringAfterLast('/') }
                }
                val extra = if (kind == "video" && cl.optDouble("speed", 1.0) != 1.0) " ${cl.optDouble("speed")}x" else ""
                val lh = 16 * d
                paint.color = 0xB3000000.toInt()
                c.drawRect(rect.left, rect.bottom - lh, rect.right, rect.bottom, paint)
                text.color = 0xFFFFFFFF.toInt(); text.textSize = 11 * d
                c.drawText(badge(kind) + "  " + label.substringBeforeLast('.') + extra, rect.left + 14 * d, rect.bottom - 4 * d, text)
                text.textSize = 12 * d
                c.restore()
                if (rect.width() > 46 * d) {
                    val dtxt = String.format(java.util.Locale.US, "%.1f", cl.optDouble("dur", 0.0))
                    text.textSize = 10 * d; val tw = text.measureText(dtxt)
                    paint.color = 0xCC000000.toInt(); c.drawRoundRect(RectF(Math.max(rect.left, x0) + 14 * d, rect.top + 4 * d, Math.max(rect.left, x0) + 14 * d + tw + 10 * d, rect.top + 18 * d), 7 * d, 7 * d, paint)
                    text.color = 0xFFFFFFFF.toInt(); c.drawText(dtxt, Math.max(rect.left, x0) + 19 * d, rect.top + 15 * d, text); text.textSize = 12 * d
                }
                // keyframe diamonds
                val kf = cl.optJSONObject("kf")
                if (kf != null) {
                    paint.color = 0xFFFDE047.toInt()
                    for (p in kf.keys()) {
                        val arr = kf.getJSONArray(p)
                        for (q in 0 until arr.length()) {
                            val kx = xOf(cl.optDouble("start", 0.0) + arr.getJSONObject(q).optDouble("t"))
                            if (kx < labelW || kx > width) continue
                            val ky = rect.top + 8 * d
                            val dp = Path(); dp.moveTo(kx, ky - 5 * d); dp.lineTo(kx + 5 * d, ky); dp.lineTo(kx, ky + 5 * d); dp.lineTo(kx - 5 * d, ky); dp.close()
                            c.drawPath(dp, paint)
                        }
                    }
                }
            }
        }
        // labels
        for (i in 0 until tracks.length()) {
            val top = rowTop[i]; val rowH = rowHt[i]
            val tr = tracks.getJSONObject(i)
            paint.color = if (tr.optString("id") == selTrack) 0xFF38405A.toInt() else 0xFF2B2E38.toInt()
            c.drawRect(0f, top, labelW, top + rowH, paint)
            paint.color = colorFor(tr.optString("type"))
            c.drawRect(0f, top, 4 * d, top + rowH, paint)
            val cy = top + rowH / 2
            paint.color = colorFor(tr.optString("type"))
            c.drawCircle(24 * d, cy, 14 * d, paint)
            text.color = 0xFFFFFFFF.toInt(); text.textSize = 13 * d; text.textAlign = Paint.Align.CENTER
            c.drawText(badge(tr.optString("type")), 24 * d, cy + 5 * d, text)
            paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(36 * d, cy + 11 * d, 7 * d, paint)
            text.color = 0xFF111827.toInt(); text.textSize = 12 * d; c.drawText("+", 36 * d, cy + 15 * d, text)
            if (tr.optString("type") == "video") {
                paint.color = 0xFF2F3544.toInt(); c.drawRoundRect(RectF(50 * d, top + 8 * d, labelW - 4 * d, top + rowH - 8 * d), 8 * d, 8 * d, paint)
                text.color = 0xFFE5E7EB.toInt(); text.textSize = 10 * d; c.drawText("\u270E", 73 * d, cy - 2 * d, text); c.drawText("غلاف", 73 * d, cy + 12 * d, text)
            }
            text.textAlign = Paint.Align.LEFT; text.textSize = 12 * d
            if (tr.optBoolean("muted", false)) { text.color = 0xFFF87171.toInt(); text.textSize = 9 * d; text.textAlign = Paint.Align.CENTER; c.drawText("muted", 24 * d, cy - 18 * d, text); text.textAlign = Paint.Align.LEFT; text.textSize = 12 * d }
        }
        // ruler
        paint.color = 0xFF14161B.toInt()
        c.drawRect(0f, 0f, width.toFloat(), rulerH, paint)
        text.color = 0xFF9CA3AF.toInt()
        var s = Math.max(0.0, Math.floor(tOf(labelW))).toInt()
        val step = if (pps < 40) 5 else if (pps < 70) 2 else 1
        s -= s % step
        while (xOf(s.toDouble()) < width) {
            val x = xOf(s.toDouble())
            if (x >= labelW) {
                paint.color = 0xFF4B5563.toInt()
                c.drawRect(x, rulerH - 8 * d, x + 1.5f * d, rulerH, paint)
                c.drawText("${s}s", x + 3 * d, rulerH - 12 * d, text)
            }
            s += step
        }
        paint.color = 0xFF2B2E38.toInt()
        c.drawRect(0f, 0f, labelW, rulerH, paint)
        // junction markers
        forJunctions { x, cy, clip, _, _ ->
            if (x > labelW - 4 * d && x < width + 10 * d) {
                paint.color = if (clip != null && clip.optString("trans", "none") != "none") 0xFFFDE047.toInt() else 0xFFFFFFFF.toInt()
                c.drawCircle(x, cy, 17 * d, paint)
                text.color = 0xFF111827.toInt(); text.textSize = 22 * d; text.textAlign = Paint.Align.CENTER
                c.drawText(if (clip != null && clip.optString("trans", "none") != "none") "\u22C8" else "+", x, cy + 8f * d, text)
                text.textAlign = Paint.Align.LEFT; text.textSize = 12 * d
            }
        }
        // fixed centre playhead
        val px = cx()
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRect(px - 1 * d, 0f, px + 1 * d, height.toFloat(), paint)
        c.drawCircle(px, 4 * d, 4 * d, paint)
    }

    private fun rowAt(y: Float): Int {
        if (y < rulerH) return -1
        layout()
        for (i in rowTop.indices) if (y >= rowTop[i] && y < rowTop[i] + rowHt[i]) return i
        return -1
    }

    private fun clipAt(row: Int, x: Float, y: Float = -1f): JSONObject? {
        if (row < 0) return null
        layout()
        val wantLane = if (y >= 0 && laneCnt[row] > 1) Math.min(laneCnt[row] - 1, ((y - rowTop[row]) / laneH(row)).toInt()) else -1
        val cs = tl.tracks().getJSONObject(row).getJSONArray("clips")
        // prefer the selected clip when edges overlap
        var best: JSONObject? = null
        for (j in 0 until cs.length()) {
            val cl = cs.getJSONObject(j)
            if (wantLane >= 0 && (laneOf[cl.optString("id")] ?: 0) != wantLane) continue
            val x0 = xOf(cl.optDouble("start", 0.0)) - if (cl.optString("id") == selClip) handleW else 0f
            val x1 = xOf(cl.optDouble("start", 0.0) + cl.optDouble("dur", 0.0)) + if (cl.optString("id") == selClip) handleW else 0f
            if (x >= x0 && x <= x1) { best = cl; if (cl.optString("id") == selClip) return cl }
        }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        if (e.pointerCount > 1 || scaling) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) scaling = false
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                origScroll = scrollSec; origPlayhead = playhead
                val row = rowAt(e.y)
                var jhit: JSONObject? = null; var jend: String? = null
                forJunctions { x, cy, clip, type, _ -> if (Math.abs(e.x - x) < 26 * d && Math.abs(e.y - cy) < 34 * d) { if (clip != null) jhit = clip else jend = type } }
                if (e.y < rulerH && e.x > labelW) {
                    mode = Mode.SCRUB
                } else if (jhit != null) {
                    mode = Mode.NONE; cb.onJunction(jhit!!.optString("id"))
                } else if (e.x < labelW && row >= 0) {
                    val trk = tl.tracks().getJSONObject(row)
                    selTrack = trk.optString("id")
                    selClip = null
                    mode = Mode.NONE
                    if (trk.optString("type") == "video" && e.x > 50 * d) cb.onCover() else cb.onAddLane(trk.optString("type"))
                    cb.onSelect(); invalidate()
                } else {
                    val cl = clipAt(row, e.x, e.y)
                    pendingSel = null
                    if (cl != null && e.x > labelW && cl.optString("id") != selClip) {
                        // an unselected clip: dragging scrolls the timeline, a tap selects it (VN behaviour)
                        pendingSel = cl; pendingRow = row
                        mode = Mode.PAN
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (cl != null && e.x > labelW) {
                        selClip = cl.optString("id")
                        selTrack = tl.tracks().getJSONObject(row).optString("id")
                        dragClip = cl; dragTrackIdx = row
                        origStart = cl.optDouble("start", 0.0)
                        origDur = cl.optDouble("dur", 0.0)
                        origIn = cl.optDouble("in", 0.0)
                        val x0 = xOf(origStart)
                        val x1 = xOf(origStart + origDur)
                        mode = if (cl.optBoolean("locked", false) || tl.tracks().getJSONObject(row).optBoolean("locked", false)) Mode.NONE else if (e.x <= x0 + handleW) Mode.TRIM_L else if (e.x >= x1 - handleW) Mode.TRIM_R else Mode.MOVE
                        cb.onSelect()
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else {
                        mode = Mode.PAN
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                if (Math.abs(dx) > 6 * d || Math.abs(e.y - downY) > 6 * d) moved = true
                when (mode) {
                    Mode.SCRUB, Mode.PAN -> { playhead = Math.max(0.0, origPlayhead - dx / pps); cb.onSeek(playhead); invalidate() }
                    Mode.MOVE -> { val c = dragClip; if (c != null && moved) {
                        c.put("start", snap(Math.max(0.0, origStart + dx / pps), origDur))
                        invalidate() } }
                    Mode.TRIM_L -> { val c = dragClip; if (c != null && moved) {
                        val end = origStart + origDur
                        val ns = snap(clamp(origStart + dx / pps, 0.0, end - 0.2))
                        val delta = ns - origStart
                        if (isMedia(c)) c.put("in", Math.max(0.0, origIn + delta * c.optDouble("speed", 1.0)))
                        c.put("start", ns); c.put("dur", end - ns)
                        invalidate() } }
                    Mode.TRIM_R -> { val c = dragClip; if (c != null && moved) {
                        var nd = snap(Math.max(0.2, origDur + dx / pps))
                        val src = c.optDouble("srcDur", 0.0)
                        if (src > 0) nd = Math.min(nd, Math.max(0.2, (src - c.optDouble("in", 0.0)) / Math.max(0.1, c.optDouble("speed", 1.0))))
                        c.put("dur", nd)
                        invalidate() } }
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PAN && !moved) {
                    val p = pendingSel
                    if (p != null) { selClip = p.optString("id"); selTrack = tl.tracks().getJSONObject(pendingRow).optString("id"); cb.onSelect() }
                    else { selClip = null; cb.onSelect() }
                }
                pendingSel = null
                if ((mode == Mode.MOVE || mode == Mode.TRIM_L || mode == Mode.TRIM_R) && moved) {
                    // moving to another track of the same type
                    if (mode == Mode.MOVE) maybeChangeTrack(e.y)
                    cb.onCommit()
                }
                mode = Mode.NONE
                invalidate()
            }
        }
        return true
    }

    private fun isMedia(c: JSONObject) = c.has("srcDur") && c.optString("kind") != "image"
    private fun clamp(v: Double, a: Double, b: Double) = Math.max(a, Math.min(b, v))
    /** Snaps to the playhead, zero and other clips' edges when within ~10dp, otherwise to a 0.05 s grid. */
    private fun snap(v: Double, len: Double = 0.0): Double {
        val tol = (10 * d / pps).toDouble()
        var best = v; var bd = tol
        val pts = ArrayList<Double>(); pts.add(0.0); pts.add(playhead)
        val tr = tl.tracks()
        for (i in 0 until tr.length()) { val cs = tr.getJSONObject(i).getJSONArray("clips")
            for (j in 0 until cs.length()) { val o = cs.getJSONObject(j); if (o.optString("id") == dragClip?.optString("id")) continue
                pts.add(o.optDouble("start", 0.0)); pts.add(o.optDouble("start", 0.0) + o.optDouble("dur", 0.0)) } }
        for (p in pts) {
            if (Math.abs(p - v) < bd) { bd = Math.abs(p - v); best = p }
            if (len > 0 && Math.abs(p - (v + len)) < bd) { bd = Math.abs(p - (v + len)); best = p - len }
        }
        return if (best != v) Math.max(0.0, best) else Math.round(v * 20.0) / 20.0
    }

    private fun maybeChangeTrack(y: Float) {
        val c = dragClip ?: return
        val row = rowAt(y)
        if (row < 0 || row == dragTrackIdx) return
        val from = tl.tracks().getJSONObject(dragTrackIdx)
        val to = tl.tracks().getJSONObject(row)
        if (from.optString("type") != to.optString("type") || from.optString("type") != clipKind(from, c)) return
        val cs = from.getJSONArray("clips")
        val keep = org.json.JSONArray()
        for (i in 0 until cs.length()) if (cs.getJSONObject(i).optString("id") != c.optString("id")) keep.put(cs.getJSONObject(i))
        from.put("clips", keep)
        to.getJSONArray("clips").put(c)
        selTrack = to.optString("id")
    }
}
