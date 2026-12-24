package dev.clockit.app.net

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.clockit.app.ClockItApplication
import dev.clockit.app.Log
import dev.clockit.app.attempt
import dev.clockit.app.notice.Notifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Keeps the process alive for the socket while the phone is paired. The socket itself is the [Connector]'s. */
class ConnectionService : Service() {
    private var watching: Job? = null
    private var leaving: Job? = null
    private var latest = 0
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { ClockItApplication.graph(this@ConnectionService).connector.poke() }
    }

    /** Notes the last use of the phone before it goes off, because after the reboot it can't be read until the first unlock. */
    private val shutdown = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val graph = ClockItApplication.graph(context)
            graph.scope.launch { attempt("Noting the last use") { graph.store.putPhoneUse(graph.usage.activity(System.currentTimeMillis())) } }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        ContextCompat.registerReceiver(this, shutdown, IntentFilter(Intent.ACTION_SHUTDOWN), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = ClockItApplication.graph(this)
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, Notifications.CONNECTION, graph.notifications.connection(graph.connector.connected.value), type)
        } catch (e: Exception) {
            Log.w("Android doesn't allow the connection service now", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (watching == null) watching = graph.scope.launch {
            graph.connector.connected.drop(1).collect { graph.notifications.updateConnection(it) }
        }
        latest = startId
        graph.connector.start()
        // Unpaired, or no longer known to the server: there is nothing to keep open.
        if (leaving == null) leaving = graph.scope.launch(Dispatchers.Main) {
            graph.prefs.link.collect { if (it.server == null || it.rejected) stopSelf(latest) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watching?.cancel()
        leaving?.cancel()
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        unregisterReceiver(shutdown)
        super.onDestroy()
    }

    companion object {
        /** False when Android refuses, which it may do while the app is in the background. Then syncing every 15 minutes has to do. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java))
            true
        } catch (e: Exception) {
            Log.i("The connection service can't start now: ${e.javaClass.simpleName}")
            false
        }

        fun stop(context: Context) { context.stopService(Intent(context, ConnectionService::class.java)) }
    }
}
