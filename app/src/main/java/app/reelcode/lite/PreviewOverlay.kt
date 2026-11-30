package app.reelcode.lite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject

/**
 * Transparent layer over the video preview: tap an element to select it, drag to move, drag the round handle (or pinch/twist with two fingers)
 * to scale and rotate. Edits keyframes instead of the static value when the clip already has keyframes for that property.
 * Geometry mirrors Gl.drawLayer (centre x,y as canvas fractions, scale, rot). Text size is estimated since the real bitmap lives on the GL thread.
 */
class PreviewOverlay(ctx: Context, private val tl: Timeline,
                     private val time: () -> Double,
                     private val selected: () -> String?,
                     private val onPick: (String?) -> Unit,
                     private val onLive: () -> Unit,
                     private val onCommit: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private enum class M { NONE, MOVE, HANDLE, PINCH, SIDE, CORNER }
    private var mode = M.NONE
    private var downX = 0f; private var downY = 0f
    private var moved = false
    private var snapped = false
    private var oX = 0.5; private var oY = 0.5; private var oS = 1.0; private var oR = 0.0
    private var pD0 = 1f; private var pA0 = 0f
    private var clip: JSONObject? = null
    private var guideX = false; private var guideY = false
    private val gxs = ArrayList<Double>(); private val gys = ArrayList<Double>()   // guide lines in canvas pixels
    private var side = 0                      // 0 left, 1 right, 2 top, 3 bottom
    private var oW = 1.0; private var oH = 1.0; private var oWrap = 0.9
    private var dX = 0.0; private var dY = 0.0 // pointer-down in canvas px

    /** Edge/centre snap targets: canvas edges and centre plus the other visible clips' edges and centres. */
    private fun targets(self: JSONObject, vertical: Boolean): List<Double> {
        val W = tl.width.toDouble(); val H = tl.height.toDouble(); val t = time()
        val out = ArrayList<Double>()
        if (vertical) { out.add(0.0); out.add(W / 2); out.add(W) } else { out.add(0.0); out.add(H / 2); out.add(H) }
        val tr = tl.tracks()
        for (i in 0 until tr.length()) { val track = tr.getJSONObject(i); val cs = track.getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); if (c === self || c.optString("id") == self.optString("id")) continue
                val s0 = c.optDouble("start", 0.0); if (t < s0 || t > s0 + c.optDouble("dur", 0.0) || c.optBoolean("hidden", false)) continue
                val b = boxOf(track, c, t) ?: continue
                val r = Math.toRadians(b.rot); val ex = Math.abs(b.hw * Math.cos(r)) + Math.abs(b.hh * Math.sin(r)); val ey = Math.abs(b.hw * Math.sin(r)) + Math.abs(b.hh * Math.cos(r))
                if (b.hw >= W * 0.49 && b.hh >= H * 0.49) continue   // full-screen backgrounds are not useful targets
                if (vertical) { out.add(b.cx); out.add(b.cx - ex); out.add(b.cx + ex) } else { out.add(b.cy); out.add(b.cy - ey); out.add(b.cy + ey) } } }
        return out
    }
    /** Returns the snapped centre and records guide lines; the caller passes the RAW position so dragging past the threshold releases. */
    private fun snapAxis(raw: Double, half: Double, tg: List<Double>, thr: Double, guides: ArrayList<Double>): Double {
        var best = raw; var bd = thr + 1; var gl = 0.0
        for (x in tg) for (off in doubleArrayOf(0.0, -half, half)) { val dd = Math.abs(raw + off - x); if (dd < bd && dd <= thr) { bd = dd; best = x - off; gl = x } }
        if (bd <= thr) guides.add(gl)
        return best
    }

    private fun num(c: JSONObject, k: String, def: Double) = if (c.has(k) && !c.isNull(k)) c.optDouble(k, def) else def
    private fun prop(c: JSONObject, k: String, def: Double, u: Double) = kfValue(c, k, u) ?: num(c, k, def)

    /** Box of a clip in canvas pixels: centre, half sizes, rotation. */
    private class Box(val cx: Double, val cy: Double, val hw: Double, val hh: Double, val rot: Double)

    private fun boxOf(tr: JSONObject, c: JSONObject, t: Double): Box? {
        val kind = clipKind(tr, c)
        if (kind == "audio") return null
        val W = tl.width.toDouble(); val H = tl.height.toDouble()
        val u = t - c.optDouble("start", 0.0)
        val sc = prop(c, "scale", 1.0, u)
        var bw: Double; var bh: Double
        if (kind == "text") {
            val size = num(c, "size", 64.0)
            val wrapW = num(c, "w", 0.9) * W
            val lines = c.optString("text").split("\n")
            var rows = 0; var maxW = 0.0
            for (ln in lines) { val lw = ln.length * size * 0.58; maxW = Math.max(maxW, Math.min(lw, wrapW)); rows += Math.max(1, Math.ceil(lw / Math.max(1.0, wrapW)).toInt()) }
            bw = maxW + size * 0.4; bh = rows * size * 1.3 + size * 0.2
        } else {
            bw = num(c, "w", 1.0) * W; bh = num(c, "h", 1.0) * H
            if (c.optString("fit", "cover") == "contain") {
                val sw = c.optDouble("srcW", 0.0); val sh = c.optDouble("srcH", 0.0)
                if (sw > 0 && sh > 0) { val sa = sw / sh; val ba = bw / bh; if (sa > ba) bh = bw / sa else bw = bh * sa }
            }
        }
        return Box(prop(c, "x", 0.5, u) * W, prop(c, "y", 0.5, u) * H, bw * sc / 2, bh * sc / 2, prop(c, "rot", 0.0, u))
    }

    private fun contains(b: Box, px: Double, py: Double): Boolean {
        val r = Math.toRadians(-b.rot)
        val dx = px - b.cx; val dy = py - b.cy
        val lx = dx * Math.cos(r) - dy * Math.sin(r); val ly = dx * Math.sin(r) + dy * Math.cos(r)
        return Math.abs(lx) <= b.hw + 6 && Math.abs(ly) <= b.hh + 6
    }

    private fun scaleF() = width.toDouble() / Math.max(1, tl.width)

    private fun pickAt(px: Double, py: Double): JSONObject? {
        val t = time()
        val tr = tl.tracks()
        var best: JSONObject? = null; var bestLayer = -99.0
        for (i in 0 until tr.length()) {
            val track = tr.getJSONObject(i); val cs = track.getJSONArray("clips")
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                val s = c.optDouble("start", 0.0)
                if (t < s || t > s + c.optDouble("dur", 0.0) || c.optBoolean("hidden", false) || track.optBoolean("hidden", false)) continue
                val b = boxOf(track, c, t) ?: continue
                if (!contains(b, px, py)) continue
                val ly = i * 10 + num(c, "layer", 0.0)
                if (ly >= bestLayer) { bestLayer = ly; best = c }   // later tracks and higher layers draw on top
            }
        }
        return best
    }

    private fun trackOf(id: String): JSONObject? = tl.findClip(id)?.first
    private fun selClipObj(): JSONObject? = selected()?.let { tl.findClip(it)?.second }

    override fun onDraw(c: Canvas) {
        val sid = selected() ?: return
        val p = tl.findClip(sid) ?: return
        val cl = p.second
        val t = time()
        val s = cl.optDouble("start", 0.0)
        if (t < s || t > s + cl.optDouble("dur", 0.0)) return
        val b = boxOf(p.first, cl, t) ?: return
        val k = scaleF().toFloat()
        if (gxs.isNotEmpty() || gys.isNotEmpty()) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f * d; paint.color = 0xFFFDE047.toInt()
            for (gx in gxs) c.drawLine((gx * k).toFloat(), 0f, (gx * k).toFloat(), height.toFloat(), paint)
            for (gy in gys) c.drawLine(0f, (gy * k).toFloat(), width.toFloat(), (gy * k).toFloat(), paint)
        }
        c.save()
        c.translate((b.cx * k).toFloat(), (b.cy * k).toFloat())
        c.rotate(b.rot.toFloat())
        val r = RectF((-b.hw * k).toFloat(), (-b.hh * k).toFloat(), (b.hw * k).toFloat(), (b.hh * k).toFloat())
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f * d; paint.color = 0xFFFFFFFF.toInt()
        c.drawRect(r, paint)
        paint.style = Paint.Style.FILL
        for (px in listOf(r.left, r.right)) for (py in listOf(r.top, r.bottom)) {
            if (px == r.right && py == r.bottom) continue
            c.drawCircle(px, py, 6f * d, paint)   // corner handles: proportional resize
        }
        paint.color = 0xFFFFFFFF.toInt()
        val isText = clipKind(p.first, cl) == "text"
        val mx = (r.left + r.right) / 2; val my = (r.top + r.bottom) / 2
        c.drawRoundRect(RectF(r.left - 3f * d, my - 9f * d, r.left + 3f * d, my + 9f * d), 3f * d, 3f * d, paint)
        c.drawRoundRect(RectF(r.right - 3f * d, my - 9f * d, r.right + 3f * d, my + 9f * d), 3f * d, 3f * d, paint)
        if (!isText) {
            c.drawRoundRect(RectF(mx - 9f * d, r.top - 3f * d, mx + 9f * d, r.top + 3f * d), 3f * d, 3f * d, paint)
            c.drawRoundRect(RectF(mx - 9f * d, r.bottom - 3f * d, mx + 9f * d, r.bottom + 3f * d), 3f * d, 3f * d, paint)
        }
        // scale and rotate handle at the bottom-right corner
        paint.color = 0xFF3B82F6.toInt()
        c.drawCircle(r.right, r.bottom, 13f * d, paint)
        txt.color = 0xFFFFFFFF.toInt(); txt.textSize = 15f * d; txt.textAlign = Paint.Align.CENTER
        c.drawText("\u21BB", r.right, r.bottom + 5f * d, txt)
        c.restore()
    }

    /** Sets a property: into the keyframe at the playhead when the clip has keyframes for it, else the plain value. */
    private fun setProp(c: JSONObject, k: String, v: Double, u: Double) {
        val kf = c.optJSONObject("kf")
        val arr = kf?.optJSONArray(k)
        if (kf != null && arr != null && arr.length() > 0) {
            val list = ArrayList<JSONObject>()
            for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (Math.abs(o.optDouble("t") - u) > 0.04) list.add(o) }
            list.add(JSONObject().put("t", Math.round(u * 100) / 100.0).put("v", v).put("e", "inout"))
            list.sortBy { it.optDouble("t") }
            kf.put(k, JSONArray(list))
        } else c.put(k, v)
    }

    private var snapDone = false
    private fun begin() { if (!snapDone) { tl.snapshot(); snapDone = true } }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val k = scaleF()
        val W = tl.width.toDouble(); val H = tl.height.toDouble()
        val t = time()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; moved = false; snapDone = false; guideX = false; guideY = false; gxs.clear(); gys.clear()
                val cur = selClipObj()
                if (cur != null) {
                    val tr = trackOf(cur.optString("id"))
                    val b = if (tr != null) boxOf(tr, cur, t) else null
                    if (b != null) {
                        // handle hit test in view pixels
                        val r = Math.toRadians(b.rot)
                        val hx = b.cx * k + (b.hw * k * Math.cos(r) - b.hh * k * Math.sin(r))
                        val hy = b.cy * k + (b.hw * k * Math.sin(r) + b.hh * k * Math.cos(r))
                        if (Math.hypot(e.x - hx, e.y - hy) < 26 * d) {
                            val u = t - cur.optDouble("start", 0.0)
                            clip = cur; mode = M.HANDLE
                            oS = prop(cur, "scale", 1.0, u); oR = prop(cur, "rot", 0.0, u)
                            pD0 = Math.hypot(e.x - b.cx * k, e.y - b.cy * k).toFloat().coerceAtLeast(10f)
                            pA0 = Math.toDegrees(Math.atan2(e.y - b.cy * k, e.x - b.cx * k)).toFloat()
                            return true
                        }
                        // corners (proportional) and sides (stretch), in the clip's rotated frame
                        val rr = Math.toRadians(b.rot); val cs = Math.cos(rr); val sn = Math.sin(rr)
                        fun toView(lx: Double, ly: Double) = Pair(b.cx * k + lx * cs - ly * sn, b.cy * k + lx * sn + ly * cs)
                        val hwK = b.hw * k; val hhK = b.hh * k
                        val isText = clipKind(tr!!, cur) == "text"
                        val u = t - cur.optDouble("start", 0.0)
                        for ((sx, sy) in listOf(Pair(-1, -1), Pair(1, -1), Pair(-1, 1))) {
                            val (px, py) = toView(sx * hwK, sy * hhK)
                            if (Math.hypot(e.x - px, e.y - py) < 22 * d) {
                                clip = cur; mode = M.CORNER; oS = prop(cur, "scale", 1.0, u)
                                pD0 = Math.hypot(px - b.cx * k, py - b.cy * k).toFloat().coerceAtLeast(10f); return true
                            }
                        }
                        val sides = listOf(Triple(0, -hwK, 0.0), Triple(1, hwK, 0.0), Triple(2, 0.0, -hhK), Triple(3, 0.0, hhK))
                        for ((si, lx, ly) in sides) {
                            if (isText && si >= 2) continue
                            val (px, py) = toView(lx, ly)
                            if (Math.hypot(e.x - px, e.y - py) < 22 * d) {
                                clip = cur; mode = M.SIDE; side = si; dX = e.x / k.toDouble(); dY = e.y / k.toDouble()
                                oX = prop(cur, "x", 0.5, u); oY = prop(cur, "y", 0.5, u); oS = prop(cur, "scale", 1.0, u)
                                oW = num(cur, "w", 1.0); oH = num(cur, "h", 1.0); oWrap = num(cur, "w", 0.9); return true
                            }
                        }
                    }
                }
                val hit = pickAt(e.x / k, e.y / k)
                if (hit != null) {
                    if (hit.optString("id") != selected()) onPick(hit.optString("id"))
                    clip = hit; mode = M.MOVE
                    val u = t - hit.optDouble("start", 0.0)
                    oX = prop(hit, "x", 0.5, u); oY = prop(hit, "y", 0.5, u)
                } else { clip = null; mode = M.NONE }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val c = clip ?: selClipObj()
                if (c != null && e.pointerCount == 2) {
                    clip = c; mode = M.PINCH; begin()
                    val u = t - c.optDouble("start", 0.0)
                    oS = prop(c, "scale", 1.0, u); oR = prop(c, "rot", 0.0, u)
                    pD0 = Math.hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble()).toFloat().coerceAtLeast(10f)
                    pA0 = Math.toDegrees(Math.atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val c = clip ?: return true
                val u = t - c.optDouble("start", 0.0)
                if (Math.abs(e.x - downX) > 4 * d || Math.abs(e.y - downY) > 4 * d) moved = true
                when (mode) {
                    M.MOVE -> if (moved && !c.optBoolean("locked", false)) {
                        begin()
                        var nx = oX + (e.x - downX) / k / W; var ny = oY + (e.y - downY) / k / H
                        gxs.clear(); gys.clear()
                        val tr0 = trackOf(c.optString("id")); val bb = if (tr0 != null) boxOf(tr0, c, t) else null
                        if (bb != null) {
                            val rr = Math.toRadians(bb.rot); val ex = Math.abs(bb.hw * Math.cos(rr)) + Math.abs(bb.hh * Math.sin(rr)); val ey = Math.abs(bb.hw * Math.sin(rr)) + Math.abs(bb.hh * Math.cos(rr))
                            val thr = 8 * d / k
                            nx = snapAxis(nx * W, ex, targets(c, true), thr, gxs) / W
                            ny = snapAxis(ny * H, ey, targets(c, false), thr, gys) / H
                        }
                        setProp(c, "x", nx, u); setProp(c, "y", ny, u); onLive()
                    }
                    M.HANDLE -> if (!c.optBoolean("locked", false)) {
                        begin()
                        val tr = trackOf(c.optString("id")); val b = if (tr != null) boxOf(tr, c, t) else null
                        if (b != null) {
                            val dist = Math.hypot(e.x - b.cx * k, e.y - b.cy * k)
                            val ang = Math.toDegrees(Math.atan2(e.y - b.cy * k, e.x - b.cx * k))
                            setProp(c, "scale", (oS * dist / pD0).coerceIn(0.05, 20.0), u)
                            var nr = oR + (ang - pA0); if (Math.abs(nr % 90) < 2.5) nr = Math.round(nr / 90.0) * 90.0
                            setProp(c, "rot", nr, u); onLive()
                        }
                    }
                    M.CORNER -> if (!c.optBoolean("locked", false)) {
                        begin()
                        val tr = trackOf(c.optString("id")); val b = if (tr != null) boxOf(tr, c, t) else null
                        if (b != null) { val dist = Math.hypot(e.x - b.cx * k, e.y - b.cy * k); setProp(c, "scale", (oS * dist / pD0).coerceIn(0.05, 20.0), u); onLive() }
                    }
                    M.SIDE -> if (!c.optBoolean("locked", false)) {
                        begin()
                        val tr = trackOf(c.optString("id")); val isText = tr != null && clipKind(tr, c) == "text"
                        val dx = e.x / k - dX; val dy = e.y / k - dY
                        val rr = Math.toRadians(prop(c, "rot", 0.0, u)); val cs = Math.cos(rr); val sn = Math.sin(rr)
                        val lx = dx * cs + dy * sn; val ly = -dx * sn + dy * cs      // drag in the clip's own axes
                        val horiz = side < 2
                        val dl = if (horiz) (if (side == 1) lx else -lx) else (if (side == 3) ly else -ly)   // growth of the dragged edge
                        val base = if (horiz) (if (isText) oWrap * W else oW * W) * oS else oH * H * oS
                        val grow = Math.max(0.05 * (if (horiz) W else H) * oS - base, dl)
                        val key = if (horiz) "w" else "h"
                        val nv = ((base + grow) / (oS * (if (horiz) W else H)))
                        c.put(key, Math.max(0.05, Math.round(nv * 1000) / 1000.0))
                        val shift = grow / 2 * (if (side == 1 || side == 3) 1 else -1)
                        val ax = if (horiz) cs else -sn; val ay = if (horiz) sn else cs
                        setProp(c, "x", oX + shift * ax / W, u); setProp(c, "y", oY + shift * ay / H, u)
                        onLive()
                    }
                    M.PINCH -> if (e.pointerCount >= 2 && !c.optBoolean("locked", false)) {
                        val dist = Math.hypot((e.getX(0) - e.getX(1)).toDouble(), (e.getY(0) - e.getY(1)).toDouble())
                        val ang = Math.toDegrees(Math.atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble()))
                        setProp(c, "scale", (oS * dist / pD0).coerceIn(0.05, 20.0), u)
                        setProp(c, "rot", oR + (ang - pA0), u); onLive()
                    }
                    else -> {}
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == M.NONE && !moved && e.actionMasked == MotionEvent.ACTION_UP) onPick(null)
                val changed = snapDone
                mode = M.NONE; clip = null; guideX = false; guideY = false; gxs.clear(); gys.clear()
                if (changed) onCommit()
                invalidate()
            }
        }
        return true
    }
}
