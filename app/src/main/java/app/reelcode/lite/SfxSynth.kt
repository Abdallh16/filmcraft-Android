package app.reelcode.lite

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.*

/** Small synthesised sound effects (no licensed audio): written as 16-bit mono WAV files. */
object SfxSynth {
    val NAMES = listOf("whoosh" to "sfx", "swoosh-up" to "sfx", "pop" to "sfx", "click" to "sfx", "ding" to "sfx", "chime" to "sfx", "impact" to "sfx", "riser" to "sfx", "sparkle" to "sfx", "page-flip" to "sfx", "drone-soft" to "music")
    const val SR = 22050

    private fun noise(n: Int, seed: Long): DoubleArray { val r = java.util.Random(seed); return DoubleArray(n) { r.nextDouble() * 2 - 1 } }
    private fun lp(x: DoubleArray, a: Double): DoubleArray { val o = DoubleArray(x.size); var y = 0.0; for (i in x.indices) { y += a * (x[i] - y); o[i] = y }; return o }

    fun make(name: String): DoubleArray {
        fun n(sec: Double) = (sec * SR).toInt()
        return when (name) {
            "whoosh" -> { val len = n(0.7); val nz = noise(len, 1); var y = 0.0; DoubleArray(len) { i -> val t = i.toDouble() / len; y += (0.04 + 0.5 * t * t) * (nz[i] - y); y * sin(PI * t).pow(1.6) * 2.2 } }
            "swoosh-up" -> { val len = n(0.5); val nz = noise(len, 2); val f = lp(nz, 0.2); DoubleArray(len) { i -> val t = i.toDouble() / len; (f[i] * 2.5 + sin(2 * PI * (300 + 1500 * t * t) * i / SR) * 0.15) * sin(PI * t) } }
            "pop" -> { val len = n(0.18); DoubleArray(len) { i -> val t = i.toDouble() / SR; sin(2 * PI * (700 - 2500 * t) * t) * exp(-t * 28) } }
            "click" -> { val len = n(0.05); val nz = noise(len, 3); DoubleArray(len) { i -> nz[i] * exp(-i.toDouble() / SR * 120) } }
            "ding" -> { val len = n(1.1); DoubleArray(len) { i -> val t = i.toDouble() / SR; (sin(2 * PI * 1318 * t) + 0.4 * sin(2 * PI * 2636 * t) + 0.2 * sin(2 * PI * 3950 * t)) * exp(-t * 4.5) * 0.5 } }
            "chime" -> { val len = n(1.6); val fs = doubleArrayOf(784.0, 988.0, 1175.0, 1568.0); DoubleArray(len) { i -> val t = i.toDouble() / SR; var v = 0.0; for (k in fs.indices) { val tt = t - k * 0.14; if (tt > 0) v += sin(2 * PI * fs[k] * tt) * exp(-tt * 3.5) }; v * 0.35 } }
            "impact" -> { val len = n(1.0); val nz = lp(noise(len, 4), 0.3); DoubleArray(len) { i -> val t = i.toDouble() / SR; (sin(2 * PI * (70 - 30 * t) * t) * exp(-t * 5) * 1.2 + nz[i] * exp(-t * 18) * 0.8) } }
            "riser" -> { val len = n(2.0); val nz = noise(len, 5); val f = lp(nz, 0.12); DoubleArray(len) { i -> val t = i.toDouble() / len; (f[i] * 1.6 + sin(2 * PI * (200 + 1800 * t * t) * i / SR) * 0.25) * t.pow(1.5) } }
            "sparkle" -> { val len = n(0.9); val r = java.util.Random(6); val o = DoubleArray(len); for (k in 0 until 14) { val st = r.nextInt(len - n(0.2)); val f = 2200 + r.nextInt(3200); for (i in 0 until n(0.18)) { val t = i.toDouble() / SR; o[st + i] += sin(2 * PI * f * t) * exp(-t * 26) * 0.35 } }; o }
            "page-flip" -> { val len = n(0.35); val nz = noise(len, 7); val f = lp(nz, 0.5); DoubleArray(len) { i -> val t = i.toDouble() / len; f[i] * (if (t < 0.5) sin(PI * t * 2).pow(2.0) else 0.5 * exp(-(t - 0.5) * 10)) * 1.6 } }
            else -> { val len = n(8.0); DoubleArray(len) { i -> val t = i.toDouble() / SR; (sin(2 * PI * 110 * t) * 0.3 + sin(2 * PI * 164.8 * t + sin(t * 0.7)) * 0.2 + sin(2 * PI * 220 * t) * 0.12) * min(1.0, t) * min(1.0, (8 - t)) * 0.7 } }
        }
    }

    fun write(name: String, f: File) = writeSamples(make(name), f)

    fun writeSamples(x: DoubleArray, f: File) {
        var peak = 0.0001; for (v in x) peak = max(peak, abs(v))
        val g = 0.9 / peak
        val data = java.nio.ByteBuffer.allocate(x.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (v in x) data.putShort((v * g * 32767).toInt().coerceIn(-32768, 32767).toShort())
        f.parentFile?.mkdirs()
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            val hdr = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray()).putInt(36 + x.size * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(SR).putInt(SR * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(x.size * 2)
            r.write(hdr.array()); r.write(data.array())
        }
    }
}
