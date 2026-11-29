package app.reelcode.lite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject

class TimelineView(ctx: Context, private val tl: Timeline, private val cb: Callbacks) : View(ctx) {
    interface Callbacks {
        fun onSeek(t: Double)
        fun onSelect()
        fun onCommit()
    }

    private val d = resources.displayMetrics.density
    private val labelW = 72 * d
    private val rulerH = 28 * d
    private val rowH = 54 * d
    private val handleW = 14 * d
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

    private fun colorFor(type: String): Int = when (type) {
        "video" -> 0xFF3B82F6.toInt(); "image" -> 0xFF10B981.toInt()
        "text" -> 0xFFF59E0B.toInt(); else -> 0xFFA855F7.toInt()
    }

    private fun xOf(t: Double) = labelW + ((t - scrollSec) * pps).toFloat()
    private fun tOf(x: Float) = (x - labelW) / pps + scrollSec

    override fun onMeasure(w: Int, h: Int) {
        val rows = Math.max(1, tl.tracks().length())
        setMeasuredDimension(MeasureSpec.getSize(w), (rulerH + rows * rowH + 8 * d).toInt())
    }

    fun followPlayhead() {
        val x = xOf(playhead)
        if (x > width - 40 * d || x < labelW) scrollSec = Math.max(0.0, playhead - 1.0)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF1B1D24.toInt())
        val tracks = tl.tracks()
        // rows
        for (i in 0 until tracks.length()) {
            val top = rulerH + i * rowH
            paint.color = if (i % 2 == 0) 0xFF23262F.toInt() else 0xFF1F222A.toInt()
            c.drawRect(0f, top, width.toFloat(), top + rowH, paint)
            val tr = tracks.getJSONObject(i)
            val type = tr.optString("type")
            val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) {
                val cl = cs.getJSONObject(j)
                val x0 = xOf(cl.optDouble("start", 0.0))
                val x1 = xOf(cl.optDouble("start", 0.0) + cl.optDouble("dur", 0.0))
                if (x1 < labelW || x0 > width) continue
                rect.set(Math.max(x0, labelW), top + 4 * d, x1, top + rowH - 4 * d)
                paint.color = colorFor(type)
                paint.alpha = if (tr.optBoolean("muted", false)) 90 else 255
                c.drawRoundRect(rect, 6 * d, 6 * d, paint)
                paint.alpha = 255
                val sel = cl.optString("id") == selClip
                if (sel) {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.5f * d; paint.color = 0xFFFFFFFF.toInt()
                    c.drawRoundRect(rect, 6 * d, 6 * d, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = 0xFFFFFFFF.toInt()
                    c.drawRect(rect.left, rect.top, rect.left + 5 * d, rect.bottom, paint)
                    c.drawRect(rect.right - 5 * d, rect.top, rect.right, rect.bottom, paint)
                }
                c.save()
                c.clipRect(rect.left + 8 * d, rect.top, rect.right - 8 * d, rect.bottom)
                text.color = 0xFF111111.toInt()
                val label = when (type) {
                    "text" -> cl.optString("text").replace('\n', ' ')
                    else -> cl.optString("src").substringAfterLast('/')
                }
                c.drawText(label, rect.left + 10 * d, rect.centerY() + 4 * d, text)
                c.restore()
            }
        }
        // labels
        for (i in 0 until tracks.length()) {
            val top = rulerH + i * rowH
            val tr = tracks.getJSONObject(i)
            paint.color = if (tr.optString("id") == selTrack) 0xFF38405A.toInt() else 0xFF2B2E38.toInt()
            c.drawRect(0f, top, labelW, top + rowH, paint)
            paint.color = colorFor(tr.optString("type"))
            c.drawRect(0f, top, 4 * d, top + rowH, paint)
            text.color = 0xFFE5E7EB.toInt()
            c.drawText(tr.optString("name").take(9), 10 * d, top + rowH / 2 - 2 * d, text)
            text.color = 0xFF9CA3AF.toInt()
            c.drawText(if (tr.optBoolean("muted", false)) "muted" else tr.optString("type"), 10 * d, top + rowH / 2 + 14 * d, text)
        }
        // ruler
        paint.color = 0xFF14161B.toInt()
        c.drawRect(0f, 0f, width.toFloat(), rulerH, paint)
        text.color = 0xFF9CA3AF.toInt()
        var s = Math.floor(scrollSec).toInt()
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
        // playhead
        val px = xOf(playhead)
        if (px >= labelW) {
            paint.color = 0xFFEF4444.toInt()
            c.drawRect(px - 1 * d, 0f, px + 1 * d, height.toFloat(), paint)
            val p = Path()
            p.moveTo(px - 7 * d, 0f); p.lineTo(px + 7 * d, 0f); p.lineTo(px, 10 * d); p.close()
            c.drawPath(p, paint)
        }
    }

    private fun rowAt(y: Float): Int {
        if (y < rulerH) return -1
        val r = ((y - rulerH) / rowH).toInt()
        return if (r < tl.tracks().length()) r else -1
    }

    private fun clipAt(row: Int, x: Float): JSONObject? {
        if (row < 0) return null
        val cs = tl.tracks().getJSONObject(row).getJSONArray("clips")
        // prefer the selected clip when edges overlap
        var best: JSONObject? = null
        for (j in 0 until cs.length()) {
            val cl = cs.getJSONObject(j)
            val x0 = xOf(cl.optDouble("start", 0.0)) - if (cl.optString("id") == selClip) handleW else 0f
            val x1 = xOf(cl.optDouble("start", 0.0) + cl.optDouble("dur", 0.0)) + if (cl.optString("id") == selClip) handleW else 0f
            if (x >= x0 && x <= x1) { best = cl; if (cl.optString("id") == selClip) return cl }
        }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                origScroll = scrollSec
                val row = rowAt(e.y)
                if (e.y < rulerH && e.x > labelW) {
                    mode = Mode.SCRUB
                    playhead = Math.max(0.0, tOf(e.x)); cb.onSeek(playhead); invalidate()
                } else if (e.x < labelW && row >= 0) {
                    selTrack = tl.tracks().getJSONObject(row).optString("id")
                    selClip = null
                    mode = Mode.NONE
                    cb.onSelect(); invalidate()
                } else {
                    val cl = clipAt(row, e.x)
                    if (cl != null && e.x > labelW) {
                        selClip = cl.optString("id")
                        selTrack = tl.tracks().getJSONObject(row).optString("id")
                        dragClip = cl; dragTrackIdx = row
                        origStart = cl.optDouble("start", 0.0)
                        origDur = cl.optDouble("dur", 0.0)
                        origIn = cl.optDouble("in", 0.0)
                        val x0 = xOf(origStart)
                        val x1 = xOf(origStart + origDur)
                        mode = if (e.x <= x0 + handleW) Mode.TRIM_L else if (e.x >= x1 - handleW) Mode.TRIM_R else Mode.MOVE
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
                    Mode.SCRUB -> { playhead = Math.max(0.0, tOf(e.x)); cb.onSeek(playhead); invalidate() }
                    Mode.PAN -> { scrollSec = Math.max(0.0, origScroll - dx / pps); invalidate() }
                    Mode.MOVE -> { val c = dragClip; if (c != null && moved) {
                        c.put("start", snap(Math.max(0.0, origStart + dx / pps)))
                        invalidate() } }
                    Mode.TRIM_L -> { val c = dragClip; if (c != null && moved) {
                        val end = origStart + origDur
                        val ns = snap(clamp(origStart + dx / pps, 0.0, end - 0.2))
                        val delta = ns - origStart
                        if (c.has("in") || isMedia(c)) c.put("in", Math.max(0.0, origIn + delta))
                        c.put("start", ns); c.put("dur", end - ns)
                        invalidate() } }
                    Mode.TRIM_R -> { val c = dragClip; if (c != null && moved) {
                        var nd = snap(Math.max(0.2, origDur + dx / pps))
                        val src = c.optDouble("srcDur", 0.0)
                        if (src > 0) nd = Math.min(nd, Math.max(0.2, src - c.optDouble("in", 0.0)))
                        c.put("dur", nd)
                        invalidate() } }
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PAN && !moved) {
                    selClip = null
                    playhead = Math.max(0.0, tOf(e.x)); cb.onSeek(playhead); cb.onSelect()
                }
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

    private fun isMedia(c: JSONObject) = c.has("srcDur")
    private fun clamp(v: Double, a: Double, b: Double) = Math.max(a, Math.min(b, v))
    private fun snap(v: Double) = Math.round(v * 20.0) / 20.0

    private fun maybeChangeTrack(y: Float) {
        val c = dragClip ?: return
        val row = rowAt(y)
        if (row < 0 || row == dragTrackIdx) return
        val from = tl.tracks().getJSONObject(dragTrackIdx)
        val to = tl.tracks().getJSONObject(row)
        if (from.optString("type") != to.optString("type")) return
        val cs = from.getJSONArray("clips")
        val keep = org.json.JSONArray()
        for (i in 0 until cs.length()) if (cs.getJSONObject(i).optString("id") != c.optString("id")) keep.put(cs.getJSONObject(i))
        from.put("clips", keep)
        to.getJSONArray("clips").put(c)
        selTrack = to.optString("id")
    }
}
