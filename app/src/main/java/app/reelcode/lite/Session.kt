package app.reelcode.lite

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Process-wide state, so the agent turn and exports survive the Activity being closed or recreated. */
object Session {
    lateinit var app: Context
    lateinit var prefs: Prefs
    lateinit var project: Project
    lateinit var tl: Timeline
    lateinit var agent: Agent
    lateinit var exporter: Exporter
    val main = Handler(Looper.getMainLooper())
    private var ready = false
    @Volatile var ui: MainActivity? = null
    @Volatile var foreground = false
    @Volatile var busy = false
    @Volatile var exporting = false
    @Volatile var gen = 0
    @Volatile var status = ""
    @Volatile var startedAt = 0L

    fun init(ctx: Context, host: Host) {
        if (!ready) {
            app = ctx.applicationContext
            DebugLog.init(app)
            prefs = Prefs(app)
            project = Project(app)
            tl = Timeline(project)
            agent = Agent(prefs, project, host)
            exporter = Exporter(project.dir, main)
            ready = true
        }
        agent.host = host
    }
}
