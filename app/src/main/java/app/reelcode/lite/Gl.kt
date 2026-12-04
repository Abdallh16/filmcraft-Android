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
import android.os.Build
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
    private fun wph(c: JSONObject) = ((c.optString("id").hashCode() and 255) / 40.0)
    /** Slow paper wiggle: sum of two sines, amplitude amp, per-clip phase. */
    private fun wig(c: JSONObject, u: Double, amp: Double, k: Int): Double { val p = wph(c) + k * 2.1; return amp * (0.6 * Math.sin(u * (0.9 + 0.35 * k) + p) + 0.4 * Math.sin(u * (2.3 + 0.5 * k) + p * 1.7)) }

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
    var curFrame = -1
    var lastText: String? = null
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
    /** Clips that were skipped (bad image, decode failure). Reported, never fatal: the export continues without them. */
    var warn: String? = null

    private val vsh = "attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uMvp; uniform mat4 uTex; uniform vec2 uUvS; uniform vec2 uUvO; varying vec2 vUv; varying vec2 vQ;" +
        "void main(){ vQ = aPos + 0.5; gl_Position = uMvp*vec4(aPos,0.0,1.0); vUv = (uTex*vec4(aUv*uUvS+uUvO,0.0,1.0)).xy; }"
    private val adj = "uniform vec3 uAdj; uniform vec3 uTint; uniform float uAdjOn; uniform vec2 uMask; varying vec2 vQ; uniform vec4 uKey; uniform vec4 uMask2; uniform vec4 uCrop; uniform float uBlur;" +
        "float mask2(){ float t = uMask2.x; if (t < 0.5) return 1.0; float inv = step(9.5, t); t -= inv * 10.0; float s = max(uMask2.y, 0.002); float asp = uMask2.w; vec2 p = vQ; float m = 1.0;" +
        "if (t < 1.5) { vec2 q = (p - 0.5) * vec2(asp, 1.0); float r = 0.5 * min(asp, 1.0); m = 1.0 - smoothstep(-s, s, length(q) - r); }" +
        "else if (t < 2.5) { float d = (length((p - 0.5) / 0.5) - 1.0) * 0.5; m = 1.0 - smoothstep(-s, s, d); }" +
        "else if (t < 3.5) { vec2 hs = vec2(asp, 1.0) * 0.5; vec2 q = abs(p - 0.5) * vec2(asp, 1.0) - (hs - uMask2.z); float d = length(max(q, 0.0)) - uMask2.z + min(max(q.x, q.y), 0.0); m = 1.0 - smoothstep(-s, s, d); }" +
        "else if (t < 4.5) { float d = (abs(p.x - 0.5) + abs(p.y - 0.5) - 0.5); m = 1.0 - smoothstep(-s, s, d); }" +
        "else if (t < 5.5) { m = smoothstep(0.0, s * 4.0, p.x) * smoothstep(0.0, s * 4.0, 1.0 - p.x); }" +
        "else if (t < 6.5) { m = smoothstep(0.0, s * 4.0, p.y) * smoothstep(0.0, s * 4.0, 1.0 - p.y); }" +
        "else { float d = length((p - 0.5) / 0.5); m = 1.0 - smoothstep(1.0 - s * 6.0, 1.0, d); }" +
        "return mix(m, 1.0 - m, inv); }" +
        "float cropm(){ return step(uCrop.x, vQ.x) * step(vQ.x, 1.0 - uCrop.z) * step(uCrop.y, vQ.y) * step(vQ.y, 1.0 - uCrop.w); }" +
        "float keyA(vec3 rgb){ vec3 k = uKey.rgb; float cb1 = -0.169*rgb.r - 0.331*rgb.g + 0.5*rgb.b; float cr1 = 0.5*rgb.r - 0.419*rgb.g - 0.081*rgb.b; float cb2 = -0.169*k.r - 0.331*k.g + 0.5*k.b; float cr2 = 0.5*k.r - 0.419*k.g - 0.081*k.b; float dist = length(vec2(cb1 - cb2, cr1 - cr2)); return smoothstep(uKey.w, uKey.w * 1.6 + 0.02, dist); }" +
        "float maskv(){ if (uMask.x < 0.5) return 1.0; float p = uMask.y; float e = 0.02; float d;" +
        "if (uMask.x < 1.5) d = vQ.x; else if (uMask.x < 2.5) d = 1.0 - vQ.x; else if (uMask.x < 3.5) d = vQ.y; else if (uMask.x < 4.5) d = 1.0 - vQ.y; else d = length(vQ - 0.5) / 0.75;" +
        "return 1.0 - smoothstep(p - e, p + e, d); }" +
        "vec3 adjust(vec3 c){ c = c*uTint; c = (c-0.5)*uAdj.y+0.5+uAdj.x; float l = dot(c, vec3(0.299,0.587,0.114)); return clamp(mix(vec3(l), c, uAdj.z), 0.0, 1.0); }"
    private val fsh2d = "precision mediump float; varying vec2 vUv; uniform sampler2D uS; uniform float uA;" + adj +
        "vec4 smp(vec2 uv){ if (uBlur <= 0.0) return texture2D(uS, uv); vec4 s = vec4(0.0); for (int i = -2; i <= 2; i++) { for (int j = -2; j <= 2; j++) { s += texture2D(uS, uv + vec2(float(i), float(j)) * uBlur * 0.5); } } return s / 25.0; }" +
        "void main(){ vec4 c = smp(vUv); if (uKey.w > 0.0 && c.a > 0.001) { c *= keyA(c.rgb / c.a); } if (uAdjOn > 0.5 && c.a > 0.001) { c.rgb = adjust(c.rgb / c.a) * c.a; } gl_FragColor = c*uA*maskv()*mask2()*cropm(); }"
    private val fshOes = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 vUv; uniform samplerExternalOES uS; uniform float uA;" + adj +
        "vec4 smp(vec2 uv){ if (uBlur <= 0.0) return texture2D(uS, uv); vec4 s = vec4(0.0); for (int i = -2; i <= 2; i++) { for (int j = -2; j <= 2; j++) { s += texture2D(uS, uv + vec2(float(i), float(j)) * uBlur * 0.5); } } return s / 25.0; }" +
        "void main(){ vec4 c = smp(vUv); float ka = 1.0; if (uKey.w > 0.0) { ka = keyA(c.rgb); } if (uAdjOn > 0.5) { c.rgb = adjust(c.rgb); } gl_FragColor = vec4(c.rgb*ka*uA, ka*uA)*maskv()*mask2()*cropm(); }"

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
        var bmp: Bitmap? = null
        var tries = 0
        while (bmp == null && tries < 3) {
            try {
                val o2 = BitmapFactory.Options(); o2.inSampleSize = ss * (1 shl tries)
                bmp = BitmapFactory.decodeFile(f.absolutePath, o2)
            } catch (_: OutOfMemoryError) {}
            tries++
        }
        if (bmp == null && Build.VERSION.SDK_INT >= 28) {
            try { bmp = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(f)) { d, info, _ ->
                d.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE)
                val m = Math.max(info.size.width, info.size.height); if (m > maxSide) d.setTargetSampleSize(Math.max(1, m / maxSide)) } } catch (_: Throwable) {}
        }
        if (bmp == null) {
            try { val bytes = f.readBytes(); if (bytes.size > 100) bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) } catch (_: Throwable) {}
        }
        if (bmp == null) throw RuntimeException("image invalid or unsupported (${f.name}, ${f.length()} bytes). Replace it with another image")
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
        return bmp!!
    }

    private fun parseColor(s: String?, d: Int): Int = try { if (s.isNullOrBlank()) d else Colors.parse(s.trim()) } catch (_: Throwable) { d }

    /** Text with optional per-word colours: hl = index of the highlighted word, *word* markup = emphasis colour, upper = uppercase. */
    private fun styledText(c: JSONObject, hlCol: Int, emCol: Int): CharSequence {
        var t = TextFix.fix(c.optString("text", ""))
        if (c.optBoolean("upper", false)) t = t.uppercase()
        val sb = android.text.SpannableStringBuilder()
        val words = t.split(' ')
        val hl = if (c.has("hl")) c.optInt("hl", -1) else -1
        var wi = 0
        for ((i, w0) in words.withIndex()) {
            var w = w0; var em = false
            if (w.length > 2 && w.startsWith("*") && w.endsWith("*")) { w = w.substring(1, w.length - 1); em = true }
            else if (w.contains('*')) w = w.replace("*", "")
            val st = sb.length
            sb.append(w)
            if (w.isNotEmpty()) {
                if (wi == hl) sb.setSpan(android.text.style.ForegroundColorSpan(hlCol), st, sb.length, 0)
                else if (em) sb.setSpan(android.text.style.ForegroundColorSpan(emCol), st, sb.length, 0)
                wi++
            }
            if (i < words.size - 1) sb.append(' ')
        }
        return sb
    }

    /** Animated number text: the string for clip-relative time u. */
    private fun counterText(c: JSONObject, u: Double, dur: Double): String? {
        val ct = c.optJSONObject("counter") ?: return null
        val from = ct.optDouble("from", 0.0); val to = ct.optDouble("to", 100.0)
        val over = Math.max(0.2, ct.optDouble("over", dur * 0.8))
        val p = ease(ct.optString("ease", "out"), clamp(u / over, 0.0, 1.0))
        val v = from + (to - from) * p
        val dec = ct.optInt("decimals", 0).coerceIn(0, 4)
        var s = if (ct.optBoolean("commas", true)) String.format(java.util.Locale.US, "%,.${dec}f", v) else String.format(java.util.Locale.US, "%.${dec}f", v)
        if (ct.optBoolean("arabicDigits", false)) s = s.map { ch -> if (ch in '0'..'9') ('\u0660' + (ch - '0')) else if (ch == '.') '\u066B' else if (ch == ',') '\u066C' else ch }.joinToString("")
        return ct.optString("prefix") + s + ct.optString("suffix")
    }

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
        val glow = c.optString("glow", "")
        if (glow.isNotEmpty()) p.setShadowLayer(size * 0.35f, 0f, 0f, parseColor(glow, Color.CYAN))
        else if (bg.isEmpty() && !c.optBoolean("noShadow", false)) p.setShadowLayer(size * 0.12f, 0f, size * 0.04f, 0x99000000.toInt())
        val inner = (width - 2 * pad).toInt().coerceAtLeast(16)
        @Suppress("DEPRECATION")
        val lay = StaticLayout(styledText(c, parseColor(c.optString("hlColor"), 0xFFFFD60A.toInt()), parseColor(c.optString("emphColor"), 0xFFFFD60A.toInt())), p, inner, (when (c.optString("align", "center")) { "left" -> Layout.Alignment.ALIGN_NORMAL; "right" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_CENTER }), 1.2f, 0f, false)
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
        if (c.optString("color2").isNotEmpty() && !c.has("hl") && !c.optString("text").contains('*')) {
            try { p.shader = android.graphics.LinearGradient(0f, 0f, 0f, lay.height.toFloat(), p.color, parseColor(c.optString("color2"), p.color), android.graphics.Shader.TileMode.CLAMP) } catch (_: Throwable) {}
        }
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
        error = null; warn = null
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
                        "seq" -> {
                            val f = File(projectDir, c.optString("src"))
                            val bmp = loadImage(f, Math.max(canvasW, canvasH))
                            val gl = GlLayer("seq", c, z, upload(bmp), false, bmp.width, bmp.height, null)
                            gl.curFrame = 0
                            layers.add(gl)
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
                    warn = (warn?.let { it + "\n" } ?: "") + "skipped ${c.optString("id")}: ${e.javaClass.simpleName}: ${e.message}"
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
                warn = (warn?.let { it + "\n" } ?: "") + "skipped ${l.clip.optString("id")}: ${e.javaClass.simpleName}: ${e.message}"
            }
        }
    }

    /** Source time after a speed ramp: integral of the keyframed speed over clip time u. */
    private fun rampTime(c: JSONObject, u: Double): Double {
        var t = 0.0; var s = 0.0
        while (s < u) { val h = Math.min(0.05, u - s); t += (kfValue(c, "speed", s + h / 2) ?: 1.0).coerceIn(0.05, 8.0) * h; s += h }
        return t
    }

    private fun updateDynamic(l: GlLayer, u: Double) {
        val c = l.clip
        if (l.type == "seq") {
            val n = Math.max(1, c.optInt("frames", 1)); val fps = Math.max(1.0, c.optDouble("fps", 15.0))
            var fi = (u * fps).toInt()
            fi = if (c.optBoolean("loop", true)) fi % n else Math.min(n - 1, fi)
            if (c.optBoolean("reverse", false)) fi = n - 1 - fi
            if (fi != l.curFrame) {
                val f = File(projectDir, String.format(java.util.Locale.US, c.optString("pattern"), fi + 1))
                if (f.exists()) {
                    val bmp = loadImage(f, Math.max(canvasW, canvasH))
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, l.texId)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    bmp.recycle()
                }
                l.curFrame = fi
            }
        } else if (l.type == "text" && c.has("counter")) {
            val s = counterText(c, u, l.dur)
            if (s != null && s != l.lastText) {
                l.lastText = s
                val c2 = JSONObject(c.toString()); c2.put("text", s); c2.remove("counter")
                val bmp = renderText(c2)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, l.texId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                l.srcW = bmp.width; l.srcH = bmp.height
                bmp.recycle()
            }
        }
    }

    private fun maskType(n: String): Float = when (n) { "circle" -> 1f; "ellipse" -> 2f; "rounded", "rect" -> 3f; "diamond" -> 4f; "feather-x" -> 5f; "feather-y" -> 6f; "vignette" -> 7f; else -> 0f }

    private fun drawLayer(l: GlLayer, t: Double, u: Double) {
        updateDynamic(l, u)
        val c = l.clip
        val W = canvasW.toDouble()
        val H = canvasH.toDouble()
        var sc = num(c, "scale", 1.0)
        var tx = 0.0
        var ty = 0.0
        var op = 1.0
        val a = c.optString("anim", "none")
        val fdIn = Math.max(0.0, num(c, "tin", 0.4)); val fdOut = Math.max(0.0, num(c, "tout", 0.4))
        val fadeIn = if (fdIn <= 0.0) 1.0 else clamp(u / fdIn, 0.0, 1.0)
        val fadeOut = if (fdOut <= 0.0) 1.0 else clamp((l.dur - u) / fdOut, 0.0, 1.0)
        var maskT = 0f; var maskP = 1f
        var animRot = 0.0
        var trBlur = 0.0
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
            "paper-slide", "paper-slide-right" -> { val p = outCubic(clamp(u / 0.5, 0.0, 1.0)); val sg = if (a == "paper-slide") -1.0 else 1.0; tx = sg * (1 - p) * W * 0.6 + wig(c, u, 3.0, 0); animRot = sg * (1 - p) * 4 + wig(c, u, 0.5, 1); ty = wig(c, u, 2.0, 2); op = fadeOut }
            "paper-drop" -> { val p = outBack(clamp(u / 0.55, 0.0, 1.0)); ty = -(1 - p) * H * 0.5 + wig(c, u, 2.0, 2); animRot = (1 - clamp(u / 0.55, 0.0, 1.0)) * -3 + wig(c, u, 0.5, 1); op = Math.min(1.0, u / 0.15) * fadeOut }
            "stamp" -> { val p = clamp(u / 0.28, 0.0, 1.0); sc *= 1 + (1 - outCubic(p)) * 0.7; animRot = (1 - p) * 6; op = Math.min(1.0, u / 0.1) * fadeOut }
            "paper-reveal" -> { maskT = 1f; maskP = outCubic(clamp(u / 0.6, 0.0, 1.0)).toFloat(); tx = wig(c, u, 2.0, 0); animRot = wig(c, u, 0.4, 1); op = fadeOut }
            "wiggle" -> { tx = wig(c, u, 3.0, 0); ty = wig(c, u, 2.0, 2); animRot = wig(c, u, 0.5, 1); sc *= 1 + 0.004 * Math.sin(u * 1.3 + wph(c)); op = Math.min(fadeIn, fadeOut) }
        }
        // transition into the clip
        val tr = c.optString("trans", "none")
        if (tr != "none") {
            val td = Math.max(0.1, num(c, "transDur", 0.5))
            val p = if (c.has("transEase")) ease(c.optString("transEase"), clamp(u / td, 0.0, 1.0)) else outCubic(clamp(u / td, 0.0, 1.0))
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
                "spin" -> { animRot += (1 - p) * -240; sc *= 0.3 + 0.7 * p; op *= p }
                "flip-x" -> { sc *= Math.max(0.02, Math.abs(Math.cos((1 - p) * Math.PI / 2))); op *= p }
                "bounce-in" -> { sc *= outBack(clamp(u / td, 0.0, 1.0)).coerceAtLeast(0.01); op *= Math.min(1.0, p * 3) }
                "drop" -> { ty -= (1 - outBack(clamp(u / td, 0.0, 1.0))) * H * 0.6; op *= Math.min(1.0, p * 3) }
                "blur-in" -> { trBlur = (1 - p) * 0.12; op *= p }
                "glitch" -> { tx += Math.sin(u * 90) * W * 0.04 * (1 - p); op *= if (((u * 30).toInt() % 3) == 0) 0.4 else p }
                "swipe-fade" -> { tx += (1 - p) * W * 0.3; op *= p }
                else -> {
                    val sp = try { Registry.transition(tr) } catch (_: Throwable) { null }
                    if (sp != null) {
                        val x = clamp(u / Math.max(0.1, if (c.has("transDur")) td else sp.optDouble("dur", td)), 0.0, 1.0)
                        val q = when (sp.optString("ease", "out")) { "linear" -> x; "inout" -> if (x < 0.5) 2 * x * x else 1 - Math.pow(-2 * x + 2, 2.0) / 2; "back" -> outBack(x); else -> outCubic(x) }
                        tx += (1 - q) * sp.optDouble("tx", 0.0) * W; ty += (1 - q) * sp.optDouble("ty", 0.0) * H
                        sc *= 1 + (sp.optDouble("scale", 1.0) - 1) * (1 - q); animRot += (1 - q) * sp.optDouble("rot", 0.0)
                        op *= 1 + (sp.optDouble("opacity", 1.0) - 1) * (1 - q); trBlur = (1 - q) * sp.optDouble("blur", 0.0)
                        val mk = sp.optInt("mask", 0); if (mk in 1..5) { maskT = mk.toFloat(); maskP = q.toFloat() }
                    }
                }
            }
        }
        // outgoing transition (transOut): the clip leaves with the same family, so cuts overlap like a real dissolve/push
        val trO = c.optString("transOut", "none")
        if (trO != "none") {
            val tdo = Math.max(0.1, num(c, "transOutDur", 0.4))
            val uo = l.dur - u
            if (uo < tdo) {
                val po = ease(c.optString("transEase", "inout"), clamp(uo / tdo, 0.0, 1.0))
                when (trO) {
                    "fade" -> op *= po
                    "slide-left" -> tx -= (1 - po) * W
                    "slide-right" -> tx += (1 - po) * W
                    "slide-up" -> ty -= (1 - po) * H
                    "slide-down" -> ty += (1 - po) * H
                    "zoom-in" -> { sc *= 1 + 0.4 * (1 - po); op *= po }
                    "zoom-out" -> { sc *= 0.6 + 0.4 * po; op *= po }
                    "blur-out" -> { trBlur = Math.max(trBlur, (1 - po) * 0.12); op *= po }
                }
            }
        }
        // ken burns presets (kb): named camera moves with easing, applied at render level
        var kbz0p = num(c, "kbz0", 1.0); var kbz1p = num(c, "kbz1", kbz0p)
        var kbx0p = num(c, "kbx0", 0.0); var kbx1p = num(c, "kbx1", kbx0p); var kby0p = num(c, "kby0", 0.0); var kby1p = num(c, "kby1", kby0p)
        var kbPre = c.optString("kb", "")
        val isImg = c.optString("kind") == "image" || c.optString("track") == "image"
        if (kbPre.isEmpty() && isImg && !c.has("kf") && c.optString("anim", "none") == "none" && kbz0p == 1.0 && kbz1p == 1.0 && kbx0p == 0.0 && kbx1p == 0.0 && kby0p == 0.0 && kby1p == 0.0 && num(c, "w", 1.0) >= 0.9 && l.dur > 1.2) {
            val names = arrayOf("push-in", "pan-right", "pull-out", "drift-up", "pan-left", "push-diag")
            kbPre = names[Math.abs(c.optString("id", c.optString("src")).hashCode()) % names.size]
        }
        if (kbPre.isNotEmpty() && kbPre != "none" && kbz0p == 1.0 && kbz1p == 1.0 && kbx0p == 0.0 && kbx1p == 0.0 && kby0p == 0.0 && kby1p == 0.0) {
            when (kbPre) {
                "push-in" -> { kbz0p = 1.0; kbz1p = 1.12 }
                "pull-out" -> { kbz0p = 1.14; kbz1p = 1.0 }
                "pan-left" -> { kbz0p = 1.1; kbz1p = 1.1; kbx0p = 0.03; kbx1p = -0.03 }
                "pan-right" -> { kbz0p = 1.1; kbz1p = 1.1; kbx0p = -0.03; kbx1p = 0.03 }
                "drift-up" -> { kbz0p = 1.08; kbz1p = 1.12; kby0p = 0.02; kby1p = -0.02 }
                "drift-down" -> { kbz0p = 1.08; kbz1p = 1.12; kby0p = -0.02; kby1p = 0.02 }
                "push-diag" -> { kbz0p = 1.0; kbz1p = 1.14; kbx0p = 0.0; kbx1p = -0.02; kby0p = 0.0; kby1p = -0.015 }
            }
        }
        // ken burns (images mostly): zoom and pan from start to end over the clip, eased
        val kp0 = if (l.dur > 0) u / l.dur else 0.0
        val kp = if (kbPre.isNotEmpty() || c.has("kbe")) ease(c.optString("kbe", "inout"), clamp(kp0, 0.0, 1.0)) else kp0
        if (kbz0p != 1.0 || kbz1p != 1.0) sc *= kbz0p + (kbz1p - kbz0p) * kp
        tx += (kbx0p + (kbx1p - kbx0p) * kp) * W
        ty += (kby0p + (kby1p - kby0p) * kp) * H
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
            val srcT = if (c.optJSONObject("kf")?.has("speed") == true) rampTime(c, u) + num(c, "in", 0.0) else u * num(c, "speed", 1.0) + num(c, "in", 0.0)
            vsrc.frameAt((srcT * 1_000_000).toLong())
            texM = vsrc.texMatrix
        }
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTex"), 1, false, texM, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uUvS"), us, vs)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uUvO"), uo, vo)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uA"), clamp(op, 0.0, 1.0).toFloat())
        var br = kfValue(c, "bright", u) ?: num(c, "bright", 0.0); var ct = kfValue(c, "contrast", u) ?: num(c, "contrast", 1.0); var sa2 = kfValue(c, "sat", u) ?: num(c, "sat", 1.0)
        val blurV = (kfValue(c, "blur", u) ?: num(c, "blur", 0.0)) + trBlur
        val kc = c.optString("keyColor")
        val kcol = if (kc.isNotEmpty()) parseColor(kc, Color.GREEN) else 0
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uKey"), Color.red(kcol) / 255f, Color.green(kcol) / 255f, Color.blue(kcol) / 255f, if (kc.isNotEmpty()) num(c, "keySim", 0.18).toFloat() else 0f)
        val mt = maskType(c.optString("mask")) + (if (c.optBoolean("maskInv", false)) 10f else 0f)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uMask2"), if (c.optString("mask").isEmpty()) 0f else mt, num(c, "maskSoft", 0.02).toFloat(), num(c, "maskR", 0.15).toFloat(), (dw / Math.max(1.0, dh)).toFloat())
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uCrop"), (kfValue(c, "cropL", u) ?: num(c, "cropL", 0.0)).toFloat(), (kfValue(c, "cropT", u) ?: num(c, "cropT", 0.0)).toFloat(), (kfValue(c, "cropR", u) ?: num(c, "cropR", 0.0)).toFloat(), (kfValue(c, "cropB", u) ?: num(c, "cropB", 0.0)).toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uBlur"), (blurV * 0.04).toFloat().coerceIn(0f, 0.08f))
        var tr3 = floatArrayOf(1f, 1f, 1f)
        when (c.optString("filter", "none")) {
            "bw" -> sa2 *= 0.0
            "warm" -> { tr3 = floatArrayOf(1.08f, 1.0f, 0.9f); sa2 *= 1.1 }
            "cool" -> tr3 = floatArrayOf(0.92f, 1.0f, 1.1f)
            "vivid" -> { ct *= 1.15; sa2 *= 1.4 }
            "fade" -> { br += 0.05; ct *= 0.85; sa2 *= 0.8 }
            "cinema" -> { ct *= 1.2; sa2 *= 0.85; tr3 = floatArrayOf(0.95f, 1.02f, 1.08f) }
            "sepia" -> { sa2 *= 0.4; tr3 = floatArrayOf(1.15f, 1.0f, 0.8f) }
            // looks inspired by ClearCut's filter list (MIT), implemented here as plain colour maths
            "noir" -> { sa2 *= 0.0; ct *= 1.35; br -= 0.04 }
            "cyberpunk" -> { sa2 *= 1.5; ct *= 1.15; tr3 = floatArrayOf(1.08f, 0.88f, 1.18f) }
            "vintage" -> { sa2 *= 0.65; ct *= 0.9; br += 0.03; tr3 = floatArrayOf(1.1f, 1.02f, 0.85f) }
            "vhs" -> { sa2 *= 1.25; ct *= 0.9; br += 0.04; tr3 = floatArrayOf(1.04f, 0.97f, 1.08f) }
            "dark-psych" -> { sa2 *= 0.45; ct *= 1.3; br -= 0.07; tr3 = floatArrayOf(0.9f, 0.98f, 1.08f) }
            "dream" -> { sa2 *= 0.9; ct *= 0.85; br += 0.07; tr3 = floatArrayOf(1.06f, 1.0f, 1.05f) }
            "golden" -> { sa2 *= 1.15; ct *= 1.08; tr3 = floatArrayOf(1.12f, 1.04f, 0.82f) }
            "doc-grit" -> { sa2 *= 0.55; ct *= 1.25; br -= 0.03; tr3 = floatArrayOf(1.03f, 1.0f, 0.94f) }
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
        val blend = c.optString("blend", "normal")
        if (blend != "normal") when (blend) {
            "add", "lighten" -> GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
            "screen" -> GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR)
            "multiply", "darken" -> GLES20.glBlendFunc(GLES20.GL_DST_COLOR, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (blend != "normal") GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
    }
}
