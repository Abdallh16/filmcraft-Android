package app.reelcode.lite

import org.json.JSONObject
import java.io.File

/** Storage hygiene: fetched files nothing uses are deleted after every export, and the shared media library has a size cap. */
object Cleanup {
    private const val LIB_CAP = 250L * 1024 * 1024

    fun afterExport(project: Project, root: JSONObject) {
        val used = root.toString()
        val cf = File(project.dir, "assets/credits.txt")
        var freed = 0L; var n = 0
        if (cf.exists()) {
            val keep = ArrayList<String>()
            for (l in cf.readLines()) {
                if (l.isBlank()) continue
                val path = l.substringBefore(" | ").trim()
                val f = project.resolve(path)
                if (f != null && f.exists() && !used.contains(path)) { freed += f.length(); n++; f.delete() } else keep.add(l)
            }
            cf.writeText(keep.joinToString("\n") + (if (keep.isEmpty()) "" else "\n"))
        }
        try { File(project.dir, "assets/paths.txt").delete() } catch (_: Throwable) {}
        try { File(project.dir.parentFile, "media_pending.json").delete(); File(project.dir.parentFile, "media_decided.txt").delete() } catch (_: Throwable) {}
        val ev = MediaLib.trim(LIB_CAP)
        DebugLog.log("cleanup: removed $n unused fetched files (${freed / 1024} KB), library evicted $ev")
    }
}
