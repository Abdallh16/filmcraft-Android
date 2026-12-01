package app.reelcode.lite

import android.content.Context

object Credits {
    fun text(c: Context): String = try { c.assets.open("credits_oss.txt").bufferedReader().readText() } catch (_: Throwable) { "credits file missing" }
}
