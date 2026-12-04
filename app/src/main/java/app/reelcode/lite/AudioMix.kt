package app.reelcode.lite

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real audio mixing for export: every audio clip and every video clip with sound is decoded
 * (any format the phone can decode: mp3, wav, ogg, aac, m4a, flac, video soundtracks), resampled to 44.1 kHz stereo,
 * given volume, fade in/out and ducking (music lowers under speech), summed and encoded to AAC.
 * Temporary PCM goes to disk, so memory stays small.
 */
object AudioMix {
    const val SR = 44100

    class Src(val file: File, val startS: Double, val durS: Double, val inS: Double, val speed: Double, val vol: Double,
              val fadeIn: Double, val fadeOut: Double, val voice: Boolean, val duck: Double) {
        var raw: File? = null
        var clip: org.json.JSONObject? = null
        var frames = 0
    }

    fun collect(root: JSONObject, projectDir: File): List<Src> {
        val out = ArrayList<Src>()
        val tracks = root.optJSONArray("tracks") ?: return out
        for (i in 0 until tracks.length()) {
            val tr = tracks.getJSONObject(i)
            val type = tr.optString("type")
            if (tr.optBoolean("muted", false) || trackOff(root, tr) || (type != "audio" && type != "video")) continue
            val cs = tr.optJSONArray("clips") ?: continue
            for (j in 0 until cs.length()) {
                val c = cs.getJSONObject(j)
                val kind = clipKind(tr, c)
                if (kind == "image" || kind == "text" || c.optBoolean("hidden", false)) continue
                if (type == "video" && !c.optBoolean("hasAudio", false)) continue
                val vol = (c.optDouble("volume", 1.0) * tr.optDouble("volume", 1.0).coerceIn(0.0, 2.0)).coerceIn(0.0, 2.0)
                if (vol <= 0.0) continue
                val f = File(projectDir, c.optString("src"))
                if (!f.exists()) continue
                val role = c.optString("role", if (type == "video") "voice" else "music")
                out.add(Src(f, c.optDouble("start", 0.0), c.optDouble("dur", 0.0), c.optDouble("in", 0.0),
                    c.optDouble("speed", 1.0).coerceIn(0.25, 4.0), vol,
                    c.optDouble("fadeIn", 0.0).coerceAtLeast(0.0), c.optDouble("fadeOut", 0.0).coerceAtLeast(0.0),
                    role == "voice", if (role == "music") c.optDouble("duck", 0.0).coerceIn(0.0, 1.0) else 0.0).also { it.clip = c })
            }
        }
        return out
    }

    /** Decodes [s] into a raw 44.1k stereo s16le temp file. Returns frames written. */
    fun decodeToRaw(s: Src, dst: File, cancelled: () -> Boolean): Int {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var frames = 0
        val maxFrames = (s.durS * SR).toInt()
        try {
            ex.setDataSource(s.file.absolutePath)
            var idx = -1
            for (i in 0 until ex.trackCount) if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { idx = i; break }
            if (idx < 0) return 0
            ex.selectTrack(idx)
            val fmt = ex.getTrackFormat(idx)
            val inUs = (s.inS * 1_000_000).toLong()
            if (inUs > 0) ex.seekTo(inUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            var rate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else SR
            var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            val endUs = inUs + (s.durS * s.speed * 1_000_000).toLong() + 100_000
            var step = rate * s.speed / SR
            var srcIndex = -1L
            var nextPos = 0.0
            var pl = 0f
            var pr = 0f
            val ob = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
            val os = java.io.BufferedOutputStream(dst.outputStream(), 1 shl 16)
            fun emit(l: Float, r: Float) {
                if (ob.remaining() < 4) { os.write(ob.array(), 0, ob.position()); ob.clear() }
                ob.putShort(l.toInt().coerceIn(-32768, 32767).toShort())
                ob.putShort(r.toInt().coerceIn(-32768, 32767).toShort())
                frames++
            }
            try {
                var guard = 0
                while (!outDone && frames < maxFrames) {
                    if (cancelled()) throw RuntimeException("cancelled")
                    if (!inDone) {
                        val ii = codec.dequeueInputBuffer(5000)
                        if (ii >= 0) {
                            val b = codec.getInputBuffer(ii)!!
                            b.clear()
                            val n = ex.readSampleData(b, 0)
                            if (n < 0 || ex.sampleTime > endUs) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 5000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val nf = codec.outputFormat
                        if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        step = rate * s.speed / SR
                        continue
                    }
                    if (oi < 0) { if (inDone && ++guard > 400) break; continue }
                    guard = 0
                    val buf = codec.getOutputBuffer(oi)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val sb = buf.slice().order(ByteOrder.nativeOrder()).asShortBuffer()
                        val nFrames = sb.remaining() / Math.max(1, ch)
                        var first = 0
                        if (info.presentationTimeUs < inUs) first = Math.min(nFrames, (((inUs - info.presentationTimeUs) * rate) / 1_000_000L).toInt())
                        for (k in first until nFrames) {
                            val l = sb.get(k * ch).toFloat()
                            val r = if (ch > 1) sb.get(k * ch + 1).toFloat() else l
                            srcIndex++
                            if (srcIndex == 0L) { pl = l; pr = r; nextPos = 0.0; emit(l, r); nextPos += step; continue }
                            while (nextPos <= srcIndex && frames < maxFrames) {
                                val t = (nextPos - (srcIndex - 1)).toFloat()
                                emit(pl + (l - pl) * t, pr + (r - pr) * t)
                                nextPos += step
                            }
                            pl = l; pr = r
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            } finally {
                if (ob.position() > 0) os.write(ob.array(), 0, ob.position())
                os.close()
            }
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            ex.release()
        }
        return frames
    }

    /** Builds the final mix as an .m4a file, or returns null when nothing has sound. Throws on failure. */
    fun build(root: JSONObject, projectDir: File, tmpDir: File, totalSec: Double, progress: (String) -> Unit, cancelled: () -> Boolean): File? {
        val srcs = collect(root, projectDir)
        if (srcs.isEmpty()) return null
        tmpDir.mkdirs()
        tmpDir.listFiles()?.forEach { try { it.delete() } catch (_: Throwable) {} }
        val usable = ArrayList<Src>()
        val bad = ArrayList<String>()
        for ((n, s) in srcs.withIndex()) {
            progress("audio ${n + 1}/${srcs.size}")
            val raw = File(tmpDir, "a$n.raw")
            try {
                s.frames = decodeToRaw(s, raw, cancelled)
                s.raw = raw
                if (s.frames > 0) usable.add(s) else bad.add(s.file.name)
            } catch (e: Throwable) {
                if (cancelled()) throw e
                bad.add(s.file.name + ": " + (e.message ?: e.javaClass.simpleName))
            }
        }
        if (usable.isEmpty()) throw RuntimeException("no audio could be decoded (" + bad.joinToString("; ") + ")")
        val out = File(tmpDir, "mix.m4a")
        if (out.exists()) out.delete()
        val total = (totalSec * SR).toLong()
        val enc = MediaCodec.createEncoderByType("audio/mp4a-latm")
        val f = MediaFormat.createAudioFormat("audio/mp4a-latm", SR, 2)
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        f.setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var started = false
        val info = MediaCodec.BufferInfo()
        val files = usable.map { RandomAccessFile(it.raw!!, "r") }
        try {
            fun drain(wait: Long): Boolean {
                while (true) {
                    val oi = enc.dequeueOutputBuffer(info, wait)
                    if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = mux.addTrack(enc.outputFormat); mux.start(); started = true; continue }
                    if (oi < 0) continue
                    val b = enc.getOutputBuffer(oi)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && b != null && started) { b.position(info.offset); b.limit(info.offset + info.size); mux.writeSampleData(track, b, info) }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    enc.releaseOutputBuffer(oi, false)
                    if (end) return true
                }
            }
            val block = 4096
            val pcm = ByteArray(block * 4)
            val vL = IntArray(block); val vR = IntArray(block)
            val mL = IntArray(block); val mR = IntArray(block)
            val oL = IntArray(block); val oR = IntArray(block)
            val rb = ByteArray(block * 4)
            var env = 0.0
            var prevMg = 1.0
            var pos = 0L
            var lastPct = -1
            while (pos < total) {
                if (cancelled()) throw RuntimeException("cancelled")
                val n = Math.min(block.toLong(), total - pos).toInt()
                java.util.Arrays.fill(vL, 0); java.util.Arrays.fill(vR, 0)
                java.util.Arrays.fill(mL, 0); java.util.Arrays.fill(mR, 0)
                java.util.Arrays.fill(oL, 0); java.util.Arrays.fill(oR, 0)
                var duckLevel = 1.0
                var anyDuck = false
                for ((si, s) in usable.withIndex()) {
                    val sf = Math.round(s.startS * SR)
                    val rel = pos - sf
                    if (rel + n <= 0 || rel >= s.frames) continue
                    val from = Math.max(0L, -rel).toInt()
                    val to = Math.min(n.toLong(), s.frames - rel).toInt()
                    val raf = files[si]
                    raf.seek((rel + from) * 4)
                    val got = raf.read(rb, 0, (to - from) * 4)
                    val frames = Math.max(0, got) / 4
                    val bb = ByteBuffer.wrap(rb).order(ByteOrder.LITTLE_ENDIAN)
                    val durFrames = s.durS * SR
                    val kvc = s.clip?.optJSONObject("kf")?.has("volume") == true
                    var kvG = s.vol
                    for (k in 0 until frames) {
                        val fi = rel + from + k
                        if (kvc && (k == 0 || fi % 441L == 0L)) kvG = (kfValue(s.clip!!, "volume", fi.toDouble() / SR) ?: s.vol).coerceIn(0.0, 2.0)
                        var g = if (kvc) kvG else s.vol
                        if (s.fadeIn > 0) { val x = Math.min(1.0, fi / (s.fadeIn * SR)); g *= x * x * (3 - 2 * x) }
                        if (s.fadeOut > 0) { val x = Math.min(1.0, (durFrames - fi) / (s.fadeOut * SR)).coerceAtLeast(0.0); g *= x * x * (3 - 2 * x) }
                        val l = (bb.getShort(k * 4) * g).toInt()
                        val r = (bb.getShort(k * 4 + 2) * g).toInt()
                        val d = from + k
                        if (s.voice) { vL[d] += l; vR[d] += r }
                        else if (s.duck > 0) { mL[d] += l; mR[d] += r; anyDuck = true; duckLevel = Math.min(duckLevel, s.duck) }
                        else { oL[d] += l; oR[d] += r }
                    }
                }
                var e2 = 0.0
                for (k in 0 until n) { val a = (vL[k] + vR[k]) * 0.5; e2 += a * a }
                val rms = Math.sqrt(e2 / n)
                env += if (rms > 700.0) (1.0 - env) * 0.6 else (0.0 - env) * 0.08
                val mg = if (anyDuck) 1.0 - env * (1.0 - duckLevel) else 1.0
                val mgPrev = prevMg; prevMg = mg
                for (k in 0 until n) {
                    val mgk = mgPrev + (mg - mgPrev) * (k + 1) / n
                    val l = (vL[k] + oL[k] + mL[k] * mgk).toInt().coerceIn(-32768, 32767)
                    val r = (vR[k] + oR[k] + mR[k] * mgk).toInt().coerceIn(-32768, 32767)
                    pcm[k * 4] = l.toByte(); pcm[k * 4 + 1] = (l shr 8).toByte(); pcm[k * 4 + 2] = r.toByte(); pcm[k * 4 + 3] = (r shr 8).toByte()
                }
                var off = 0
                val bytes = n * 4
                while (off < bytes) {
                    val ii = enc.dequeueInputBuffer(10000)
                    if (ii < 0) { drain(0); continue }
                    val ib = enc.getInputBuffer(ii)!!
                    ib.clear()
                    val take = Math.min(ib.capacity(), bytes - off)
                    ib.put(pcm, off, take)
                    val pts = (pos + off / 4) * 1_000_000L / SR
                    enc.queueInputBuffer(ii, 0, take, pts, 0)
                    off += take
                    drain(0)
                }
                pos += n
                val pct = (pos * 100 / total).toInt()
                if (pct != lastPct && pct % 10 == 0) { lastPct = pct; progress("mixing audio $pct%") }
            }
            var ii = enc.dequeueInputBuffer(10000)
            var g = 0
            while (ii < 0 && g++ < 100) { drain(0); ii = enc.dequeueInputBuffer(10000) }
            if (ii >= 0) enc.queueInputBuffer(ii, 0, 0, total * 1_000_000L / SR, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            var guard = 0
            while (!drain(10000)) { if (guard++ > 300) throw RuntimeException("audio encoder did not finish") }
        } finally {
            files.forEach { try { it.close() } catch (_: Throwable) {} }
            try { enc.stop() } catch (_: Throwable) {}
            try { enc.release() } catch (_: Throwable) {}
            try { if (started) mux.stop() } catch (_: Throwable) {}
            try { mux.release() } catch (_: Throwable) {}
            usable.forEach { try { it.raw?.delete() } catch (_: Throwable) {} }
        }
        if (!out.exists() || out.length() < 100) throw RuntimeException("audio mix produced no data")
        return out
    }

    /** Peaks 0..1 (about [bars] values) for the waveform view. Decodes the whole file once; call off the UI thread. */
    fun peaks(file: File, bars: Int): FloatArray? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.absolutePath)
            var idx = -1
            for (i in 0 until ex.trackCount) if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { idx = i; break }
            if (idx < 0) return null
            ex.selectTrack(idx)
            val fmt = ex.getTrackFormat(idx)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durUs <= 0) return null
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            val pk = FloatArray(bars)
            var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var guard = 0
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val b = codec.getInputBuffer(ii)!!
                        b.clear()
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 5000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    continue
                }
                if (oi < 0) { if (inDone && ++guard > 400) break; continue }
                guard = 0
                val buf = codec.getOutputBuffer(oi)
                if (buf != null && info.size > 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    val sb = buf.slice().order(ByteOrder.nativeOrder()).asShortBuffer()
                    val bi = (info.presentationTimeUs * bars / durUs).toInt().coerceIn(0, bars - 1)
                    var m = 0
                    var k = 0
                    while (k < sb.remaining()) { val v = Math.abs(sb.get(k).toInt()); if (v > m) m = v; k += Math.max(1, ch) * 4 }
                    val fv = m / 32768f
                    if (fv > pk[bi]) pk[bi] = fv
                }
                codec.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
            }
            var mx = 0f
            for (v in pk) if (v > mx) mx = v
            if (mx > 0f) for (i in pk.indices) pk[i] = Math.sqrt((pk[i] / mx).toDouble()).toFloat()
            return pk
        } catch (_: Throwable) { return null } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            ex.release()
        }
    }
}
