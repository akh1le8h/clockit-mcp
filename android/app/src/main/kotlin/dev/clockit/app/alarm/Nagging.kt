package dev.clockit.app.alarm

import dev.clockit.app.data.Nag

/** Whether a repeating notification comes back. Pure, so it can be tested without a phone. */
object Nagging {
    const val MOST = 24

    enum class Step { SHOW, PASS, END }

    /** [locked]: at some time since the notification was last shown, even if the phone is unlocked again by now. */
    fun step(nag: Nag, locked: Boolean, muted: Boolean): Step = when {
        nag.count >= MOST -> Step.END
        nag.until == PHONE_LOCKED && locked -> Step.END
        muted -> Step.PASS
        else -> Step.SHOW
    }

    /** When it comes back after it was shown (or passed over) at [now]. Null after the last time. */
    fun after(nag: Nag, now: Long): Nag {
        val count = nag.count + 1
        return nag.copy(count = count, nextAt = if (count >= MOST) null else now + nag.everyMin * 60_000L)
    }

    const val PHONE_LOCKED = "phone_locked"
    const val DISMISSED = "dismissed"
}
