package dev.clockit.app

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

open class ClockItApplication : Application(), Configuration.Provider {
    val graph: Graph by lazy { Graph(this, device()) }

    /** Tests put in a clock of their own. */
    protected open fun device(): Device = RealDevice(this)

    /** WorkManager starts when it's first asked for: at the start of the process, its storage may still be locked. */
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    /** Setting the alarms when the process starts. */
    internal lateinit var starting: Job
        private set

    override fun onCreate() {
        super.onCreate()
        starting = graph.scope.launch { attempt("Setting the alarms at the start") { graph.scheduler.startOver() } }
    }

    companion object {
        fun graph(context: Context): Graph = (context.applicationContext as ClockItApplication).graph
    }
}
