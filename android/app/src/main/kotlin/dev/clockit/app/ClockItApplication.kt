package dev.clockit.app

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import kotlinx.coroutines.launch

class ClockItApplication : Application(), Configuration.Provider {
    val graph: Graph by lazy { Graph(this) }

    /** WorkManager starts when it's first asked for: at the start of the process, its storage may still be locked. */
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        graph.scope.launch { attempt("Setting the alarms at the start") { graph.scheduler.startOver() } }
    }

    companion object {
        fun graph(context: Context): Graph = (context.applicationContext as ClockItApplication).graph
    }
}
