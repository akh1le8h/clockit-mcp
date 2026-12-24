package dev.clockit.app

import android.content.Context
import android.os.PowerManager

object WakeLocks {
    /** Always with a time limit, so a bug can't drain the battery. */
    fun hold(context: Context, name: String, millis: Long): PowerManager.WakeLock =
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clockit:$name")
            .apply { setReferenceCounted(false); acquire(millis) }
}
