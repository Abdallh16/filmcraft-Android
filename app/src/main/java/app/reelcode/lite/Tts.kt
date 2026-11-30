package app.reelcode.lite

import android.media.MediaMetadataRetriever
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fallback voice-over with the phone's own text-to-speech engine (offline, robotic). Call from a background thread. */
object Tts {
    fun synth(lines: List<String>, outs: List<File>): String {
        val ctx = Session.app
        val ready = CountDownLatch(1); var ok = false
        var tts: TextToSpeech? = null
        tts = TextToSpeech(ctx) { st -> ok = st == TextToSpeech.SUCCESS; ready.countDown() }
        try {
            if (!ready.await(15, TimeUnit.SECONDS) || !ok) return "error: the phone's text-to-speech engine did not start. Install Google Speech Services or give the voice-over as an audio file."
            val t = tts!!
            for ((i, line) in lines.withIndex()) {
                val ar = line.any { it in '\u0600'..'\u06FF' }
                val r = t.setLanguage(if (ar) Locale("ar") else Locale.getDefault())
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) return "error: no ${if (ar) "Arabic" else "default"} voice on this phone (Settings > Text-to-speech, install the voice data). Or provide the voice as an audio file."
                val done = CountDownLatch(1); var fail = false
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { done.countDown() }
                    @Deprecated("x") override fun onError(id: String?) { fail = true; done.countDown() }
                })
                outs[i].parentFile?.mkdirs(); outs[i].delete()
                val q = t.synthesizeToFile(line, null, outs[i], "u$i")
                if (q != TextToSpeech.SUCCESS || !done.await(60, TimeUnit.SECONDS) || fail || !outs[i].exists() || outs[i].length() < 200) return "error: voice synthesis failed for line ${i + 1}"
            }
            return "ok"
        } finally { try { tts?.shutdown() } catch (_: Throwable) {} }
    }

    fun durationSec(f: File): Double = try {
        val m = MediaMetadataRetriever(); m.setDataSource(f.path)
        val d = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: "0").toDouble() / 1000.0; m.release(); d
    } catch (_: Throwable) { 0.0 }
}
