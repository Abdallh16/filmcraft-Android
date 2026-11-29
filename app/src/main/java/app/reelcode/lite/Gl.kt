package app.reelcode.lite

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix as GMatrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

private fun fbuf(a: FloatArray): FloatBuffer {
    val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    b.put(a); b.position(0); return b
}

private fun num(o: JSONObject, k: String, d: Double): Double = if (o.has(k) && !o.isNull(k)) o.optDouble(k, d) else d
private fun clamp(v: Double, a: Double, b: Double) = Math.max(a, Math.min(b, v))
private fun outCubic(x: Double) = 1 - Math.pow(1 - x, 3.0)
private fun outBack(x: Double): Double { val c1 = 1.70158; val c3 = c1 + 1; return 1 + c3 * Math.pow(x - 1, 3.0) + c1 * Math.pow(x - 1, 2.0) }

/** Cubic bezier easing like CSS cubic-bezier(x1,y1,x2,y2). */
private fun bezier(x1: Double, y1: Double, x2: Double, y2: Double, x: Double): Double {
    if (x <= 0) return 0.0; if (x >= 1) return 1.0
    var lo = 0.0; var hi = 1.0; var t = x
    for (i in 0 until 24) {
        val cx = 3 * (1 - t) * (1 - t) * t * x1 + 3 * (1 - t) * t * t * x2 + t * t * t
        if (cx < x) lo = t else hi = t
        t = (lo + hi) / 2
    }
    return 3 * (1 - t) * (1 - t) * t * y1 + 3 * (1 - t) * t * t * y2 + t * t * t
}

private fun ease(e: String, x: Double): Double = if (e.startsWith("bezier")) {
    val n = e.substringAfter(':', "").split(',').mapNotNull { it.trim().toDoubleOrNull() }
    if (n.size == 4) bezier(n[0], n[1], n[2], n[3], x) else x
} else when (e) {
    "back" -> outBack(x)
    "bounce" -> { var t = x; val n1 = 7.5625; val d1 = 2.75
        if (t < 1 / d1) n1 * t * t else if (t < 2 / d1) { t -= 1.5 / d1; n1 * t * t + 0.75 } else if (t < 2.5 / d1) { t -= 2.25 / d1; n1 * t * t + 0.9375 } else { t -= 2.625 / d1; n1 * t * t + 0.984375 } }
    "elastic" -> if (x <= 0) 0.0 else if (x >= 1) 1.0 else Math.pow(2.0, -10 * x) * Math.sin((x * 10 - 0.75) * (2 * Math.PI / 3)) + 1
    "expo" -> if (x >= 1) 1.0 else 1 - Math.pow(2.0, -10 * x)
    "cubic-in" -> x * x * x
    "cubic-out" -> 1 - Math.pow(1 - x, 3.0)
    "in" -> x * x
    "out" -> 1 - (1 - x) * (1 - x)
    "inout" -> if (x < 0.5) 2 * x * x else 1 - 2 * (1 - x) * (1 - x)
    "hold" -> 0.0
    else -> x
}

/** Keyframed value of prop at clip-relative time u, or null when the clip has no keyframes for it. */
fun kfValue(c: JSONObject, prop: String, u: Double): Double? {
    val arr = c.optJSONObject("kf")?.optJSONArray(prop) ?: return null
    val n = arr.length()
    if (n == 0) return null
    val first = arr.getJSONObject(0)
    if (u <= first.optDouble("t") || n == 1) return first.optDouble("v")
    for (i in 1 until n) {
        val b = arr.getJSONObject(i)
        if (u <= b.optDouble("t")) {
            val a = arr.getJSONObject(i - 1)
            val span = b.optDouble("t") - a.optDouble("t")
            val x = if (span <= 0) 1.0 else (u - a.optDouble("t")) / span
            return a.optDouble("v") + (b.optDouble("v") - a.optDouble("v")) * ease(a.optString("e", "inout"), x)
        }
    }
    return arr.getJSONObject(n - 1).optDouble("v")
}

/** Decodes a video file with the hardware decoder straight into a GL external texture. GL thread only. */
class VideoSource(path: String, val texId: Int) {
    private val st = SurfaceTexture(texId)
    private val surface = Surface(st)
    private val extractor = MediaExtractor()
    private var decoder: MediaCodec? = null
    val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    var width = 0
    var height = 0
    private var lastPts = -1L
    private var inputDone = false
    private var ended = false
    private val lock = Object()
    @Volatile private var avail = false

    init {
        try {
            extractor.setDataSource(path)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) { idx = i; fmt = f; break }
            }
            if (idx < 0 || fmt == null) throw RuntimeException("no video track in $path")
            extractor.selectTrack(idx)
            width = fmt.getInteger(MediaFormat.KEY_WIDTH)
            height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
            if (fmt.containsKey("rotation-degrees")) {
                val r = fmt.getInteger("rotation-degrees")
                if (r == 90 || r == 270) { val t = width; width = height; height = t }
            }
            st.setOnFrameAvailableListener { synchronized(lock) { avail = true; lock.notifyAll() } }
            val d = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            d.configure(fmt, surface, null, 0)
            d.start()
            decoder = d
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    fun frameAt(tUs: Long) {
        if (ended && lastPts >= 0 && tUs >= lastPts) return
        if (lastPts >= 0) {
            if (tUs < lastPts - 250_000 || tUs - lastPts > 1_500_000) seek(tUs)
            else if (lastPts >= tUs - 40_000) return
        }
        decodeTo(tUs - 40_000)
    }

    private fun seek(tUs: Long) {
        extractor.seekTo(Math.max(0L, tUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        decoder!!.flush()
        inputDone = false; ended = false; lastPts = -1
    }

    private fun decodeTo(target: Long) {
        val dec = decoder!!
        val info = MediaCodec.BufferInfo()
        var guard = 0
        while (guard++ < 3000) {
            if (!inputDone) {
                val ii = dec.dequeueInputBuffer(0)
                if (ii >= 0) {
                    val buf = dec.getInputBuffer(ii)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { dec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val oi = dec.dequeueOutputBuffer(info, 4000)
            if (oi >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    dec.releaseOutputBuffer(oi, false); ended = true; return
                }
                val render = info.presentationTimeUs >= target
                dec.releaseOutputBuffer(oi, render)
                if (render) { awaitImage(); lastPts = info.presentationTimeUs; return }
            }
        }
        throw RuntimeException("video decode stalled")
    }

    private fun awaitImage() {
        synchronized(lock) {
            val end = System.currentTimeMillis() + 1500
            while (!avail) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) throw RuntimeException("video frame timeout")
                lock.wait(left)
            }
            avail = false
        }
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)
    }

    fun release() {
        try { decoder?.stop() } catch (_: Throwable) {}
        try { decoder?.release() } catch (_: Throwable) {}
        try { extractor.release() } catch (_: Throwable) {}
        try { surface.release() } catch (_: Throwable) {}
        try { st.release() } catch (_: Throwable) {}
        decoder = null
    }
}

class GlLayer(
    val type: String, val clip: JSONObject, val z: Int, var texId: Int, val oes: Boolean,
    var srcW: Int, var srcH: Int, val video: VideoSource?
) {
    val start = clip.optDouble("start", 0.0)
    val dur = clip.optDouble("dur", 3.0)
    var dead = false
}

/** Draws the whole timeline for time t with one GL pass. Create/use/release on one GL thread. */
class Compositor(private val projectDir: File) {
    private var prog2d = 0
    private var progOes = 0
    private val layers = ArrayList<GlLayer>()
    private val posBuf = fbuf(floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f))
    private val uvBuf = fbuf(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    private val uvBufFlip = fbuf(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))
    private val proj = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val ident = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    var canvasW = 720
    var canvasH = 1280
    var error: String? = null

    private val vsh = "attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uMvp; uniform mat4 uTex; uniform vec2 uUvS; uniform vec2 uUvO; varying vec2 vUv; varying vec2 vQ;" +
        "void main(){ vQ = aPos + 0.5; gl_Position = uMvp*vec4(aPos,0.0,1.0); vUv = (uTex*vec4(aUv*uUvS+uUvO,0.0,1.0)).xy; }"
    private val adj = "uniform vec3 uAdj; uniform vec3 uTint; uniform float uAdjOn; uniform vec2 uMask; varying vec2 vQ;" +
        "float maskv(){ if (uMask.x < 0.5) return 1.0; float p = uMask.y; float e = 0.02; float d;" +
        "if (uMask.x < 1.5) d = vQ.x; else if (uMask.x < 2.5) d = 1.0 - vQ.x; else if (uMask.x < 3.5) d = vQ.y; else if (uMask.x < 4.5) d = 1.0 - vQ.y; else d = length(vQ - 0.5) / 0.75;" +
        "return 1.0 - smoothstep(p - e, p + e, d); }" +
        "vec3 adjust(vec3 c){ c = c*uTint; c = (c-0.5)*uAdj.y+0.5+uAdj.x; float l = dot(c, vec3(0.299,0.587,0.114)); return clamp(mix(vec3(l), c, uAdj.z), 0.0, 1.0); }"
    private val fsh2d = "precision mediump float; varying vec2 vUv; uniform sampler2D uS; uniform float uA;" + adj +
        "void main(){ vec4 c = texture2D(uS,vUv); if (uAdjOn > 0.5 && c.a > 0.001) { c.rgb = adjust(c.rgb / c.a) * c.a; } gl_FragColor = c*uA*maskv(); }"
    private val fshOes = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 vUv; uniform samplerExternalOES uS; uniform float uA;" + adj +
        "void main(){ vec4 c = texture2D(uS,vUv); if (uAdjOn > 0.5) { c.rgb = adjust(c.rgb); } gl_FragColor = vec4(c.rgb*uA, uA)*maskv(); }"

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun program(v: String, f: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, v))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, f))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    fun init() {
        // the effects shaders are new and untested on real devices: fall back to plain shaders instead of failing
        val plainV = "attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uMvp; uniform mat4 uTex; uniform vec2 uUvS; uniform vec2 uUvO; varying vec2 vUv;" +
            "void main(){ gl_Position = uMvp*vec4(aPos,0.0,1.0); vUv = (uTex*vec4(aUv*uUvS+uUvO,0.0,1.0)).xy; }"
        prog2d = try { program(vsh, fsh2d) } catch (e: Throwable) {
            error = "effects shader off: " + (e.message ?: "").take(120)
            program(plainV, "precision mediump float; varying vec2 vUv; uniform sampler2D uS; uniform float uA; void main(){ gl_FragColor = texture2D(uS,vUv)*uA; }")
        }
        progOes = try { program(vsh, fshOes) } catch (e: Throwable) {
            error = "effects shader off: " + (e.message ?: "").take(120)
            program(plainV, "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 vUv; uniform samplerExternalOES uS; uniform float uA; void main(){ vec4 c = texture2D(uS,vUv); gl_FragColor = vec4(c.rgb*uA, uA); }")
        }
    }

    private fun newTex(target: Int): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(target, t[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun upload(bmp: Bitmap): Int {
        val id = newTex(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        return id
    }

    private fun loadImage(f: File, maxSide: Int): Bitmap {
        val op = BitmapFactory.Options()
        op.inJustDecodeBounds = true
        BitmapFactory.decodeFile(f.absolutePath, op)
        var ss = 1
        while (op.outWidth / (ss * 2) >= maxSide || op.outHeight / (ss * 2) >= maxSide) ss *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = ss
        var bmp = BitmapFactory.decodeFile(f.absolutePath, o2) ?: throw RuntimeException("cannot decode ${f.name}")
        try {
            val ex = ExifInterface(f.absolutePath)
            val m = GMatrix()
            when (ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                else -> {}
            }
            if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } catch (_: Throwable) {}
        return bmp
    }

    private fun parseColor(s: String?, d: Int): Int = try { if (s.isNullOrBlank()) d else Color.parseColor(s.trim()) } catch (_: Throwable) { d }

    private fun renderText(c: JSONObject): Bitmap {
        val size = num(c, "size", 64.0).toFloat()
        val width = Math.max(32, (num(c, "w", 0.9) * canvasW).toInt())
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = size
        p.color = parseColor(c.optString("color"), Color.WHITE)
        val boldW = c.optString("weight", "bold") != "normal"
        p.typeface = Fonts.get(c.optString("font"), boldW) ?: (if (!boldW) Typeface.DEFAULT else Typeface.DEFAULT_BOLD)
        val bg = c.optString("bg", "")
        val pad = if (bg.isNotEmpty()) (size * 0.3f) else (size * 0.2f)
        if (bg.isEmpty()) p.setShadowLayer(size * 0.12f, 0f, size * 0.04f, 0x99000000.toInt())
        val inner = (width - 2 * pad).toInt().coerceAtLeast(16)
        @Suppress("DEPRECATION")
        val lay = StaticLayout(c.optString("text", ""), p, inner, (when (c.optString("align", "center")) { "left" -> Layout.Alignment.ALIGN_NORMAL; "right" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_CENTER }), 1.2f, 0f, false)
        val bw = (inner + 2 * pad).toInt()
        val bh = (lay.height + 2 * pad).toInt().coerceIn(8, 4096)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        if (bg.isNotEmpty()) {
            val bp = Paint(Paint.ANTI_ALIAS_FLAG)
            bp.color = parseColor(bg, 0x99000000.toInt())
            cv.drawRoundRect(0f, 0f, bw.toFloat(), bh.toFloat(), size * 0.25f, size * 0.25f, bp)
        }
        cv.translate(pad, pad)
        val sw = num(c, "stroke", 0.0).toFloat()
        if (sw > 0f) {
            val keepColor = p.color
            p.style = Paint.Style.STROKE; p.strokeWidth = sw * 2; p.color = parseColor(c.optString("strokeColor"), Color.BLACK)
            p.clearShadowLayer()
            lay.draw(cv)
            p.style = Paint.Style.FILL; p.color = keepColor
        }
        lay.draw(cv)
        return bmp
    }

    fun rebuild(root: JSONObject) {
        for (l in layers) freeLayer(l)
        layers.clear()
        error = null
        canvasW = root.optInt("width", 720)
        canvasH = root.optInt("height", 1280)
        val tracks = root.getJSONArray("tracks")
        val n = tracks.length()
        for (ti in 0 until n) {
            val tr = tracks.getJSONObject(ti)
            val cs = tr.getJSONArray("clips")
            val off = trackOff(root, tr)
            for (ci in 0 until cs.length()) {
                val c = cs.getJSONObject(ci)
                val type = clipKind(tr, c)
                if (off || c.optBoolean("hidden", false)) continue
                // video tracks always sit at the bottom; text always on top of everything; earlier tracks are higher
                val z = if (type == "video") (n - ti) + c.optInt("layer", 0).coerceIn(-9, 9) * 0 else if (type == "text") 1000 + (n - ti) * 10 + c.optInt("layer", 0).coerceIn(-9, 9) else (n - ti) * 10 + c.optInt("layer", 0).coerceIn(-9, 9)
                try {
                    when (type) {
                        "image" -> {
                            val f = File(projectDir, c.optString("src"))
                            val bmp = loadImage(f, Math.max(canvasW, canvasH))
                            layers.add(GlLayer(type, c, z, upload(bmp), false, bmp.width, bmp.height, null))
                            bmp.recycle()
                        }
                        "text" -> {
                            val bmp = renderText(c)
                            layers.add(GlLayer(type, c, z, upload(bmp), false, bmp.width, bmp.height, null))
                            bmp.recycle()
                        }
                        "video" -> {
                            val tex = newTex(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                            val vs = VideoSource(File(projectDir, c.optString("src")).absolutePath, tex)
                            layers.add(GlLayer(type, c, z, tex, true, vs.width, vs.height, vs))
                        }
                        else -> {}
                    }
                } catch (e: Throwable) {
                    error = "${c.optString("id")}: ${e.javaClass.simpleName}: ${e.message}"
                }
            }
        }
        layers.sortBy { it.z }
    }

    private fun freeLayer(l: GlLayer) {
        l.video?.release()
        try { GLES20.glDeleteTextures(1, intArrayOf(l.texId), 0) } catch (_: Throwable) {}
    }

    fun release() {
        for (l in layers) freeLayer(l)
        layers.clear()
        try { if (prog2d != 0) GLES20.glDeleteProgram(prog2d); if (progOes != 0) GLES20.glDeleteProgram(progOes) } catch (_: Throwable) {}
        prog2d = 0; progOes = 0
    }

    fun draw(t: Double, vpW: Int, vpH: Int) {
        GLES20.glViewport(0, 0, vpW, vpH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        Matrix.orthoM(proj, 0, 0f, canvasW.toFloat(), canvasH.toFloat(), 0f, -1f, 1f)
        for (l in layers) {
            if (l.dead) continue
            val u = t - l.start
            if (u < 0 || u >= l.dur) continue
            try { drawLayer(l, t, u) } catch (e: Throwable) {
                l.dead = true
                error = "${l.clip.optString("id")}: ${e.javaClass.simpleName}: ${e.message}"
            }
        }
    }

    private fun drawLayer(l: GlLayer, t: Double, u: Double) {
        val c = l.clip
        val W = canvasW.toDouble()
        val H = canvasH.toDouble()
        var sc = num(c, "scale", 1.0)
        var tx = 0.0
        var ty = 0.0
        var op = 1.0
        val a = c.optString("anim", "none")
        val fadeIn = clamp(u / 0.4, 0.0, 1.0)
        val fadeOut = clamp((l.dur - u) / 0.4, 0.0, 1.0)
        var maskT = 0f; var maskP = 1f
        var animRot = 0.0
        when (a) {
            "typewriter", "typewriter-rtl" -> {
                val td = Math.max(0.3, num(c, "typing", Math.min(l.dur * 0.6, Math.max(0.5, c.optString("text").length * 0.06))))
                maskT = if (a == "typewriter") 1f else 2f; maskP = clamp(u / td, 0.0, 1.0).toFloat(); op = fadeOut
            }
            "reveal-up" -> { maskT = 4f; maskP = outCubic(clamp(u / 0.6, 0.0, 1.0)).toFloat(); op = fadeOut }
            "bounce" -> { ty = -Math.abs(Math.sin(u * Math.PI * 2.5)) * 50 * Math.exp(-u * 1.8); op = Math.min(fadeIn, fadeOut) }
            "shake" -> { tx = Math.sin(u * 45) * 8 * clamp(1 - u / 0.7, 0.0, 1.0); op = Math.min(fadeIn, fadeOut) }
            "pulse" -> { sc *= 1 + 0.06 * Math.sin(u * Math.PI * 2); op = Math.min(fadeIn, fadeOut) }
            "float" -> { ty = Math.sin(u * 2.0) * 12; op = Math.min(fadeIn, fadeOut) }
            "spin-in" -> { animRot = (1 - outCubic(clamp(u / 0.7, 0.0, 1.0))) * -180; sc *= 0.5 + 0.5 * outCubic(clamp(u / 0.7, 0.0, 1.0)); op = fadeOut }
            "fade" -> op = Math.min(fadeIn, fadeOut)
            "zoom" -> { sc *= 1 + 0.15 * (u / l.dur); op = Math.min(fadeIn, fadeOut) }
            "slide-up" -> { ty = (1 - outCubic(clamp(u / 0.5, 0.0, 1.0))) * 80; op = Math.min(fadeIn, fadeOut) }
            "slide-left" -> { tx = (1 - outCubic(clamp(u / 0.5, 0.0, 1.0))) * 140; op = Math.min(fadeIn, fadeOut) }
            "pop" -> { sc *= 0.6 + 0.4 * outBack(clamp(u / 0.45, 0.0, 1.0)); op = fadeOut }
        }
        // transition into the clip
        val tr = c.optString("trans", "none")
        if (tr != "none") {
            val td = Math.max(0.1, num(c, "transDur", 0.5))
            val p = outCubic(clamp(u / td, 0.0, 1.0))
            when (tr) {
                "fade" -> op *= p
                "slide-left" -> tx += (1 - p) * W
                "slide-right" -> tx -= (1 - p) * W
                "slide-up" -> ty += (1 - p) * H
                "slide-down" -> ty -= (1 - p) * H
                "zoom-in" -> { sc *= 0.6 + 0.4 * p; op *= p }
                "zoom-out" -> { sc *= 1.5 - 0.5 * p; op *= p }
                "wipe-right" -> { maskT = 1f; maskP = p.toFloat() }
                "wipe-left" -> { maskT = 2f; maskP = p.toFloat() }
                "wipe-down" -> { maskT = 3f; maskP = p.toFloat() }
                "wipe-up" -> { maskT = 4f; maskP = p.toFloat() }
                "circle" -> { maskT = 5f; maskP = p.toFloat() }
            }
        }
        // ken burns (images mostly): zoom and pan from start to end over the clip
        val kbz0 = num(c, "kbz0", 1.0); val kbz1 = num(c, "kbz1", kbz0)
        val kp = if (l.dur > 0) u / l.dur else 0.0
        if (kbz0 != 1.0 || kbz1 != 1.0) sc *= kbz0 + (kbz1 - kbz0) * kp
        tx += (num(c, "kbx0", 0.0) + (num(c, "kbx1", num(c, "kbx0", 0.0)) - num(c, "kbx0", 0.0)) * kp) * W
        ty += (num(c, "kby0", 0.0) + (num(c, "kby1", num(c, "kby0", 0.0)) - num(c, "kby0", 0.0)) * kp) * H
        var rot = num(c, "rot", 0.0) + animRot
        op *= num(c, "opacity", 1.0)
        // user keyframes override the static values
        kfValue(c, "scale", u)?.let { sc = it * (sc / num(c, "scale", 1.0).let { b -> if (b == 0.0) 1.0 else b }) }
        kfValue(c, "rot", u)?.let { rot = it }
        kfValue(c, "opacity", u)?.let { op *= it }
        val cx = (kfValue(c, "x", u) ?: num(c, "x", 0.5)) * W + tx
        val cy = (kfValue(c, "y", u) ?: num(c, "y", 0.5)) * H + ty
        var dw: Double
        var dh: Double
        var us = 1f; var vs = 1f; var uo = 0f; var vo = 0f
        if (l.type == "text") {
            dw = l.srcW.toDouble(); dh = l.srcH.toDouble()
        } else {
            val bw = num(c, "w", 1.0) * W
            val bh = num(c, "h", 1.0) * H
            val sa = l.srcW.toDouble() / Math.max(1, l.srcH)
            val ba = bw / bh
            if (c.optString("fit", "cover") == "contain") {
                if (sa > ba) { dw = bw; dh = bw / sa } else { dh = bh; dw = bh * sa }
            } else {
                dw = bw; dh = bh
                if (sa > ba) { us = (ba / sa).toFloat(); uo = (1f - us) / 2f } else { vs = (sa / ba).toFloat(); vo = (1f - vs) / 2f }
            }
        }
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, cx.toFloat(), cy.toFloat(), 0f)
        if (rot != 0.0) Matrix.rotateM(model, 0, rot.toFloat(), 0f, 0f, 1f)
        Matrix.scaleM(model, 0, (dw * sc).toFloat(), (dh * sc).toFloat(), 1f)
        Matrix.multiplyMM(mvp, 0, proj, 0, model, 0)

        val prog = if (l.oes) progOes else prog2d
        GLES20.glUseProgram(prog)
        var texM = ident
        if (l.oes) {
            val vsrc = l.video!!
            vsrc.frameAt(((u * num(c, "speed", 1.0) + num(c, "in", 0.0)) * 1_000_000).toLong())
            texM = vsrc.texMatrix
        }
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTex"), 1, false, texM, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uUvS"), us, vs)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uUvO"), uo, vo)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uA"), clamp(op, 0.0, 1.0).toFloat())
        var br = num(c, "bright", 0.0); var ct = num(c, "contrast", 1.0); var sa2 = num(c, "sat", 1.0)
        var tr3 = floatArrayOf(1f, 1f, 1f)
        when (c.optString("filter", "none")) {
            "bw" -> sa2 *= 0.0
            "warm" -> { tr3 = floatArrayOf(1.08f, 1.0f, 0.9f); sa2 *= 1.1 }
            "cool" -> tr3 = floatArrayOf(0.92f, 1.0f, 1.1f)
            "vivid" -> { ct *= 1.15; sa2 *= 1.4 }
            "fade" -> { br += 0.05; ct *= 0.85; sa2 *= 0.8 }
            "cinema" -> { ct *= 1.2; sa2 *= 0.85; tr3 = floatArrayOf(0.95f, 1.02f, 1.08f) }
            "sepia" -> { sa2 *= 0.4; tr3 = floatArrayOf(1.15f, 1.0f, 0.8f) }
        }
        val adjOn = br != 0.0 || ct != 1.0 || sa2 != 1.0 || tr3[0] != 1f || tr3[2] != 1f
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uTint"), tr3[0], tr3[1], tr3[2])
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uMask"), maskT, maskP)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uAdjOn"), if (adjOn) 1f else 0f)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uAdj"), br.toFloat(), ct.toFloat(), sa2.toFloat())
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val target = if (l.oes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        GLES20.glBindTexture(target, l.texId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uS"), 0)
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aUv = GLES20.glGetAttribLocation(prog, "aUv")
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, if (l.oes) uvBufFlip else uvBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
    }
}
