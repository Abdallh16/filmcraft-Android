package app.reelcode.lite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import android.webkit.WebView
import java.io.File
import java.nio.ByteBuffer

/**
 * Frame-by-frame renderer. Runs entirely on the main thread (Handler state machine).
 * The WebView must already be laid out at exactly w x h pixels.
 */
class Renderer(private val webView: WebView, private val handler: Handler) {
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var surface: Surface? = null
    private var bitmap: Bitmap? = null
    private var bitmapCanvas: Canvas? = null
    private var audioFile: File? = null
    private var videoTrack = -1
    private var audioFormat: MediaFormat? = null
    private var audioTrack = -1
    private var muxerStarted = false
    private var outCount = 0
    private var frame = 0
    private var total = 0
    private var fps = 30
    private var w = 0
    private var h = 0
    private var gen = 0
    private var startMs = 0L
    private var finishing = false
    private var cancelled = false
    private var lastLogFrame = 0
    private lateinit var out: File
    private lateinit var onProgress: (Int, Int) -> Unit
    private lateinit var onDone: (String) -> Unit
    var running = false
        private set

    fun cancel() { cancelled = true }

    fun start(outFile: File, w: Int, h: Int, fps: Int, durationSec: Double, audio: File?,
              progress: (Int, Int) -> Unit, done: (String) -> Unit) {
        this.out = outFile; this.w = w; this.h = h; this.fps = fps
        this.onProgress = progress; this.onDone = done
        this.audioFile = audio
        total = Math.max(1, Math.round(durationSec * fps).toInt())
        frame = 0; outCount = 0; gen = 0; finishing = false; cancelled = false
        muxerStarted = false; videoTrack = -1; audioTrack = -1
        running = true
        try {
            if (webView.width != w || webView.height != h) throw RuntimeException("render view is ${webView.width}x${webView.height}, expected ${w}x$h")
            if (audio != null) prepareAudio(audio)
            out.parentFile?.mkdirs()
            if (out.exists()) out.delete()
            val fmt = MediaFormat.createVideoFormat("video/avc", w, h)
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(1_500_000, (w.toLong() * h * 4).coerceAtMost(8_000_000L).toInt()))
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            val enc = MediaCodec.createEncoderByType("video/avc")
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = enc.createInputSurface()
            enc.start()
            encoder = enc
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmapCanvas = Canvas(bitmap!!)
            startMs = SystemClock.elapsedRealtime()
            requestFrame()
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun prepareAudio(f: File) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.absolutePath)
            for (i in 0 until ex.trackCount) {
                val fm = ex.getTrackFormat(i)
                if ((fm.getString(MediaFormat.KEY_MIME) ?: "") == "audio/mp4a-latm") { audioFormat = fm; return }
            }
            throw RuntimeException("audio file has no AAC track (use .m4a/.aac)")
        } finally { ex.release() }
    }

    private fun requestFrame() {
        if (cancelled) { fail(RuntimeException("cancelled")); return }
        val myGen = ++gen
        val t = frame.toDouble() / fps
        val js = "(function(){try{window.seek($t)}catch(e){console.error('seek: '+e)};" +
            "requestAnimationFrame(function(){requestAnimationFrame(function(){RC.frameReady($myGen)})})})()"
        webView.evaluateJavascript(js, null)
        handler.postDelayed({ if (running && gen == myGen && !finishing) onFrameReady(myGen) }, 4000)
    }

    /** Called from the JS bridge (via handler.post) and from the watchdog. */
    fun onFrameReady(g: Int) {
        if (!running || g != gen || finishing) return
        gen++ // consume
        try {
            drawFrame()
            drain(false)
            frame++
            if (frame % 10 == 0 || frame == total) onProgress(frame, total)
            if (frame >= total) {
                finishing = true
                encoder!!.signalEndOfInputStream()
                drainUntilEos()
            } else {
                handler.post { requestFrame() }
            }
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun drawFrame() {
        val bmp = bitmap!!
        bmp.eraseColor(0xFF000000.toInt())
        webView.draw(bitmapCanvas!!)
        val c = surface!!.lockCanvas(null)
        try { c.drawBitmap(bmp, 0f, 0f, null) } finally { surface!!.unlockCanvasAndPost(c) }
    }

    private fun drain(eos: Boolean): Boolean {
        val enc = encoder!!
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = enc.dequeueOutputBuffer(info, if (eos) 10000L else 0L)
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    val m = muxer!!
                    videoTrack = m.addTrack(enc.outputFormat)
                    val af = audioFormat
                    if (af != null) audioTrack = m.addTrack(af)
                    m.start()
                    muxerStarted = true
                }
                continue
            }
            if (idx < 0) continue
            val buf: ByteBuffer? = enc.getOutputBuffer(idx)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && buf != null && muxerStarted) {
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                info.presentationTimeUs = outCount.toLong() * 1_000_000L / fps
                outCount++
                muxer!!.writeSampleData(videoTrack, buf, info)
            }
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            enc.releaseOutputBuffer(idx, false)
            if (end) return true
        }
    }

    private fun drainUntilEos() {
        if (!running) return
        try {
            if (drain(true)) finish() else handler.postDelayed({ drainUntilEos() }, 20)
        } catch (e: Throwable) { fail(e) }
    }

    private fun copyAudio() {
        val f = audioFile ?: return
        if (audioTrack < 0) return
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.absolutePath)
            var idx = -1
            for (i in 0 until ex.trackCount) {
                if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "") == "audio/mp4a-latm") { idx = i; break }
            }
            if (idx < 0) return
            ex.selectTrack(idx)
            val limitUs = total.toLong() * 1_000_000L / fps
            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val ts = ex.sampleTime
                if (ts > limitUs) break
                info.set(0, n, ts, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer!!.writeSampleData(audioTrack, buf, info)
                ex.advance()
            }
        } finally { ex.release() }
    }

    private fun finish() {
        try {
            if (!muxerStarted) throw RuntimeException("encoder produced no output")
            copyAudio()
            val secs = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            cleanup()
            val fpsAch = if (secs > 0) total / secs else 0.0
            onDone("ok: ${out.absolutePath} (${out.length() / 1024} KB, $total frames, ${w}x$h@$fps, took ${"%.1f".format(secs)}s = ${"%.1f".format(fpsAch)} frames/s)")
        } catch (e: Throwable) { fail(e) }
    }

    private fun fail(e: Throwable) {
        cleanup()
        try { out.delete() } catch (_: Throwable) {}
        onDone("error: ${e.javaClass.simpleName}: ${e.message}")
    }

    private fun cleanup() {
        running = false
        gen++
        try { encoder?.stop() } catch (_: Throwable) {}
        try { encoder?.release() } catch (_: Throwable) {}
        try { surface?.release() } catch (_: Throwable) {}
        try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
        try { muxer?.release() } catch (_: Throwable) {}
        try { bitmap?.recycle() } catch (_: Throwable) {}
        encoder = null; muxer = null; surface = null; bitmap = null; bitmapCanvas = null
        muxerStarted = false
    }
}
