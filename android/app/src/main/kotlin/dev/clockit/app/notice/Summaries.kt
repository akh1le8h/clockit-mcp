package dev.clockit.app.notice

import android.content.Context
import dev.clockit.app.Device
import dev.clockit.app.MainActivity
import dev.clockit.app.R
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.Prefs
import dev.clockit.app.data.Store
import dev.clockit.app.net.Sync
import dev.clockit.app.phone.DayKeeper
import dev.clockit.core.Period
import dev.clockit.core.Stats
import dev.clockit.core.Usage
import dev.clockit.core.Words
import java.time.LocalDate
import kotlin.math.abs

/** The notifications the owner can switch on and off in Settings. */
class Summaries(
    private val context: Context,
    private val history: HistoryDb,
    private val store: Store,
    private val prefs: Prefs,
    private val device: Device,
    private val notifications: Notifications,
) {
    suspend fun daily() {
        if (!store.settings().dailySummary) return
        val today = device.today()
        val title = context.getString(R.string.summary_title, Words.date(today))
        notifications.summary(title, dailyText(today), MainActivity.OPEN_ROUTINE)
    }

    /** Totals only when the agent has sorted the day. Otherwise what the phone measured. */
    internal suspend fun dailyText(date: LocalDate): String {
        val routine = history.dao().routine(date.toString())?.let(Sync::routine)
        if (routine != null) {
            val totals = routine.totals
            fun minutes(m: Int) = Words.short(m * 60_000L)
            return context.getString(R.string.summary_sorted, minutes(totals.productive), minutes(totals.personal), minutes(totals.wasted))
        }
        val facts = history.dao().day(date.toString())?.let(DayKeeper::read) ?: return context.getString(R.string.summary_no_facts)
        return context.resources.getQuantityString(R.plurals.summary_unsorted, facts.unlocks, facts.unlocks, Words.short(facts.screenMs))
    }

    suspend fun weekly() {
        if (!store.settings().weeklyReport) return
        val today = device.today()
        val days = history.dao().days(today.minusDays(30).toString(), today.toString())
            .mapNotNull { record -> DayKeeper.read(record)?.let { LocalDate.parse(record.date) to it } }.toMap()
        if (days.isEmpty()) return
        notifications.summary(context.getString(R.string.weekly_title), weeklyText(Stats.usage(Period.WEEK, today, days)), MainActivity.OPEN_SCREEN_TIME)
    }

    internal fun weeklyText(usage: Usage): String {
        val average = Words.short(usage.headlineMs)
        val change = usage.changePercent
        val first = when {
            change == null -> context.getString(R.string.weekly_average, average)
            change == 0 -> context.getString(R.string.weekly_same, average)
            change > 0 -> context.getString(R.string.weekly_more, average, change)
            else -> context.getString(R.string.weekly_less, average, abs(change))
        }
        val apps = usage.apps.filter { it.pkg != "other" }.take(3).joinToString(", ") { it.name }
        return if (apps.isEmpty()) first else first + " " + context.getString(R.string.weekly_apps, apps)
    }

    /** Tells the owner once when nothing has been heard from the server for a day. */
    suspend fun checkContact(link: Prefs.Link) {
        val last = link.lastSync ?: return
        if (link.server == null || link.rejected) return
        if (device.now() - last < DAY) return notifications.reachable()
        if (prefs.warned() || !store.settings().syncProblems) return
        prefs.setWarned()
        notifications.unreachable()
    }

    private companion object { const val DAY = 24 * 3_600_000L }
}
