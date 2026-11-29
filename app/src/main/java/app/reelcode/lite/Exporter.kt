package app.reelcode.lite

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Handler
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

class AudioSpec(val file: File, val inUs: Long, val startUs: Long, val durUs: Long)

/**
 * Hardware export: GL compositor draws each frame straight into the H.264 encoder's input surface.
 * Runs on its own thread. No bitmaps, no WebView.
 */
class Exporter(private val projectDir: File, private val ui: Handler) {
    @Volatile private var cancelled = false
    @Volatile var running = false
        private set

    fun cancel() { cancelled = true }

    fun start(root: JSONObject, out: File, audio: AudioSpec?, progress: (Int, Int) -> Unit, done: (String) -> Unit) {
        running = true
        cancelled = false
        Thread {
            val res = try { run(root, out, audio, progress) } catch (e: Throwable) {
                try { out.delete() } catch (_: Throwable) {}
                "error: ${e.javaClass.simpleName}: ${e.message}"
            }
            running = false
            ui.post { done(res) }
        }.start()
    }

    private fun run(root: JSONObject, out: File, audioIn: AudioSpec?, progress: (Int, Int) -> Unit): String {
        val w = root.optInt("width", 720)
        val h = root.optInt("height", 1280)
        val fps = root.optInt("fps", 30).coerceIn(5, 30)
        var durSec = 0.0
        val tr = root.getJSONArray("tracks")
        for (i in 0 until tr.length()) {
            val cs = tr.getJSONObject(i).getJSONArray("clips")
            for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); durSec = Math.max(durSec, c.optDouble("start", 0.0) + c.optDouble("dur", 0.0)) }
        }
        if (durSec <= 0.0) return "error: timeline is empty"
        if (durSec > 600) return "error: timeline longer than 10 minutes"
        if (w % 2 != 0 || h % 2 != 0) return "error: canvas size must be even"
        val total = Math.max(1, Math.round(durSec * fps).toInt())
        out.parentFile?.mkdirs()
        if (out.exists()) out.delete()

        var warning = ""
        var audioFormat: MediaFormat? = null
        var audio: AudioSpec? = null
        try {
            val mixed = AudioMix.build(root, projectDir, File(projectDir.parentFile, "mixtmp"), total.toDouble() / fps, { m -> ui.post { progress(0, 1) }; DebugLog.log(m) }, { cancelled })
            if (mixed != null) audio = AudioSpec(mixed, 0L, 0L, total.toLong() * 1_000_000L / fps)
        } catch (e: Throwable) {
            if (cancelled) throw RuntimeException("cancelled")
            warning = " (warning: audio mix failed, exported without sound: ${e.message})"
            DebugLog.log("audio mix failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        if (audio != null) {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(audio.file.absolutePath)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    if ((f.getString(MediaFormat.KEY_MIME) ?: "") == "audio/mp4a-latm") { audioFormat = f; break }
                }
                if (audioFormat == null) warning = " (warning: mixed audio is not AAC, exported without sound)"
            } catch (e: Throwable) { warning = " (warning: audio unreadable)" } finally { ex.release() }
        }

        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var inSurface: android.view.Surface? = null
        var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        var surf: EGLSurface = EGL14.EGL_NO_SURFACE
        var comp: Compositor? = null
        var muxStarted = false
        var vTrack = -1
        var aTrack = -1
        val info = MediaCodec.BufferInfo()
        val startMs = SystemClock.elapsedRealtime()

        fun drain(eos: Boolean): Boolean {
            val enc = encoder!!
            while (true) {
                val idx = enc.dequeueOutputBuffer(info, if (eos) 10000L else 0L)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxStarted) {
                        vTrack = muxer!!.addTrack(enc.outputFormat)
                        if (audioFormat != null) aTrack = muxer!!.addTrack(audioFormat!!)
                        muxer!!.start(); muxStarted = true
                    }
                    continue
                }
                if (idx < 0) continue
                val buf: ByteBuffer? = enc.getOutputBuffer(idx)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && buf != null && muxStarted) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    muxer!!.writeSampleData(vTrack, buf, info)
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                enc.releaseOutputBuffer(idx, false)
                if (end) return true
            }
        }

        try {
            val fmt = MediaFormat.createVideoFormat("video/avc", w, h)
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            val br = (w.toLong() * h * fps * 0.11).toLong().coerceIn(2_000_000L, 8_000_000L).toInt()
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, br)
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            encoder = MediaCodec.createEncoderByType("video/avc")
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inSurface = encoder.createInputSurface()
            encoder.start()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw RuntimeException("EGL init failed")
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142, 1, EGL14.EGL_NONE)
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) throw RuntimeException("no EGL config")
            ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (ctx == EGL14.EGL_NO_CONTEXT) throw RuntimeException("EGL context failed")
            surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], inSurface, intArrayOf(EGL14.EGL_NONE), 0)
            if (surf == EGL14.EGL_NO_SURFACE) throw RuntimeException("EGL surface failed")
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw RuntimeException("EGL makeCurrent failed")

            comp = Compositor(projectDir)
            comp.init()
            comp.rebuild(root)
            comp.error?.let { throw RuntimeException(it) }

            for (i in 0 until total) {
                if (cancelled) throw RuntimeException("cancelled")
                comp.draw(i.toDouble() / fps, w, h)
                comp.error?.let { throw RuntimeException(it) }
                EGLExt.eglPresentationTimeANDROID(dpy, surf, i.toLong() * 1_000_000_000L / fps)
                EGL14.eglSwapBuffers(dpy, surf)
                drain(false)
                if (i % 5 == 0 || i == total - 1) { val a = i + 1; ui.post { progress(a, total) } }
            }
            encoder.signalEndOfInputStream()
            var guard = 0
            while (!drain(true)) { if (cancelled || guard++ > 600) throw RuntimeException("encoder did not finish") }
            if (!muxStarted) throw RuntimeException("encoder produced no output")
            if (audio != null && audioFormat != null && aTrack >= 0) copyAudio(audio, muxer, aTrack, (total.toLong() * 1_000_000L / fps))
            val secs = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            return "ok: ${out.absolutePath}|$total frames ${w}x$h@$fps, ${out.length() / 1024} KB, took ${"%.1f".format(secs)}s (${"%.1f".format(total / Math.max(0.01, secs))} frames/s, video is ${"%.1f".format(durSec)}s)$warning"
        } finally {
            try { comp?.release() } catch (_: Throwable) {}
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            try { if (muxStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try {
                if (dpy != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                    if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                    EGL14.eglTerminate(dpy)
                }
            } catch (_: Throwable) {}
            try { inSurface?.release() } catch (_: Throwable) {}
        }
    }

    private fun copyAudio(a: AudioSpec, muxer: MediaMuxer?, track: Int, videoUs: Long) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(a.file.absolutePath)
            var idx = -1
            for (i in 0 until ex.trackCount) if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "") == "audio/mp4a-latm") { idx = i; break }
            if (idx < 0) return
            ex.selectTrack(idx)
            if (a.inUs > 0) ex.seekTo(a.inUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastOut = -1L
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val ts = ex.sampleTime
                if (ts > a.inUs + a.durUs) break
                val outTs = ts - a.inUs + a.startUs
                if (outTs > videoUs) break
                if (outTs >= 0 && outTs > lastOut) {
                    info.set(0, n, outTs, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer!!.writeSampleData(track, buf, info)
                    lastOut = outTs
                }
                ex.advance()
            }
        } finally { ex.release() }
    }
}
