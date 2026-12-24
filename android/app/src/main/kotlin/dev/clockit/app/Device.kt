package dev.clockit.app

import android.app.KeyguardManager
import android.content.Context
import android.os.UserManager
import java.time.LocalDate
import java.time.ZoneId

/** What the phone itself knows right now. Tests put in their own. */
interface Device {
    fun now(): Long
    fun zone(): ZoneId
    fun locked(): Boolean
    /** Unlocked at least once since the reboot, so all storage can be read. */
    fun storageOpen(): Boolean
    fun today(): LocalDate = java.time.Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate()
}

class RealDevice(private val context: Context) : Device {
    override fun now() = System.currentTimeMillis()
    override fun zone(): ZoneId = ZoneId.systemDefault()
    override fun locked() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    override fun storageOpen() = context.getSystemService(UserManager::class.java).isUserUnlocked
}
