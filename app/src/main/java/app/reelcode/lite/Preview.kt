package app.reelcode.lite

import android.content.Context
import android.media.MediaPlayer
import android.opengl.GLSurfaceView
import android.os.Handler
import org.json.JSONObject
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Live preview: the same GL compositor the exporter uses, so preview = export. */
class PreviewView(ctx: Context, private val projectDir: File, private val onError: (String) -> Unit) : GLSurfaceView(ctx) {
    @Volatile private var t = 0.0
    @Volatile private var snapshot: String? = null
    @Volatile private var dirty = false
    private var comp: Compositor? = null
    private var vw = 1
    private var vh = 1
    private var lastErr: String? = null

    init {
        setEGLContextClientVersion(2)
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                try {
                    val c = Compositor(projectDir)
                    c.init()
                    comp = c
                    dirty = true
                } catch (e: Throwable) { post { onError("GL init: ${e.message}") } }
            }
            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { vw = width; vh = height }
            override fun onDrawFrame(gl: GL10?) {
                val c = comp ?: return
                try {
                    if (dirty) {
                        dirty = false
                        val s = snapshot
                        if (s != null) c.rebuild(JSONObject(s))
                    }
                    c.draw(t, vw, vh)
                    val e = c.error ?: c.warn
                    if (e != null && e != lastErr) { lastErr = e; post { onError(e) } }
                    if (e == null) lastErr = null
                } catch (e: Throwable) {
                    post { onError("preview: ${e.javaClass.simpleName}: ${e.message}") }
                }
            }
        })
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** Renders the composition at [time] with the same compositor and returns a downscaled bitmap (or null). Never throws. */
    fun capture(time: Double, maxW: Int, cb: (android.graphics.Bitmap?) -> Unit) {
        queueEvent {
            var out: android.graphics.Bitmap? = null
            try {
                val c = comp
                if (c != null && vw > 1 && vh > 1) {
                    val s = snapshot
                    if (dirty && s != null) { dirty = false; c.rebuild(JSONObject(s)) }
                    c.draw(time, vw, vh); android.opengl.GLES20.glFinish()
                    try { Thread.sleep(60) } catch (_: Throwable) {}
                    c.draw(time, vw, vh); android.opengl.GLES20.glFinish()
                    val buf = java.nio.ByteBuffer.allocateDirect(vw * vh * 4)
                    android.opengl.GLES20.glReadPixels(0, 0, vw, vh, android.opengl.GLES20.GL_RGBA, android.opengl.GLES20.GL_UNSIGNED_BYTE, buf)
                    val bmp = android.graphics.Bitmap.createBitmap(vw, vh, android.graphics.Bitmap.Config.ARGB_8888)
                    buf.rewind(); bmp.copyPixelsFromBuffer(buf)
                    val m = android.graphics.Matrix(); m.postScale(1f, -1f)
                    val sc = Math.min(1f, maxW.toFloat() / vw)
                    m.postScale(sc, sc)
                    out = android.graphics.Bitmap.createBitmap(bmp, 0, 0, vw, vh, m, true)
                    bmp.recycle()
                }
            } catch (_: Throwable) { out = null }
            cb(out)
            requestRender()
        }
    }

    fun setProject(json: String) { snapshot = json; dirty = true; requestRender() }
    fun showTime(time: Double) { t = time; requestRender() }
}

class AudioPreview(private val projectDir: File, private val handler: Handler) {
    private val players = ArrayList<MediaPlayer>()
    private val tasks = ArrayList<Runnable>()

    fun play(root: JSONObject, t0: Double) {
        stop()
        val tracks = root.getJSONArray("tracks")
        for (i in 0 until tracks.length()) {
            val tr = tracks.getJSONObject(i)
            val type = tr.optString("type")
            if (tr.optBoolean("muted", false) || trackOff(root, tr) || (type != "audio" && type != "video")) continue
            val cs = tr.getJSONArray("clips")
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                val start = c.optDouble("start", 0.0)
                val end = start + c.optDouble("dur", 0.0)
                if (end <= t0 || c.optBoolean("hidden", false)) continue
                if (clipKind(tr, c) == "image" || c.optDouble("speed", 1.0) != 1.0) continue
                val f = File(projectDir, c.optString("src"))
                if (!f.exists()) continue
                val delay = Math.max(0.0, start - t0)
                val offMs = ((Math.max(0.0, t0 - start) + c.optDouble("in", 0.0)) * 1000).toInt()
                val vol = (c.optDouble("volume", 1.0) * tr.optDouble("volume", 1.0)).toFloat().coerceIn(0f, 1f)
                val mp = MediaPlayer()
                try {
                    mp.setDataSource(f.absolutePath)
                    mp.prepare()
                    mp.setVolume(vol, vol)
                } catch (_: Throwable) { try { mp.release() } catch (_: Throwable) {}; continue }
                players.add(mp)
                val st = Runnable { try { mp.seekTo(offMs); mp.start() } catch (_: Throwable) {} }
                val sp = Runnable { try { if (mp.isPlaying) mp.pause() } catch (_: Throwable) {} }
                tasks.add(st); tasks.add(sp)
                handler.postDelayed(st, (delay * 1000).toLong())
                handler.postDelayed(sp, ((end - t0) * 1000).toLong())
            }
        }
    }

    fun stop() {
        for (r in tasks) handler.removeCallbacks(r)
        tasks.clear()
        for (p in players) { try { p.release() } catch (_: Throwable) {} }
        players.clear()
    }
}
