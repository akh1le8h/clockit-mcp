package dev.clockit.app.notice

import android.content.Context
import dev.clockit.app.Device
import dev.clockit.app.MainActivity
import dev.clockit.app.R
import dev.clockit.app.data.AppChoices
import dev.clockit.app.data.HistoryDb
import dev.clockit.app.data.Prefs
import dev.clockit.app.data.Store
import dev.clockit.app.net.Sync
import dev.clockit.app.phone.DayKeeper
import dev.clockit.core.Period
import dev.clockit.core.Range
import dev.clockit.core.Split
import dev.clockit.core.Stats
import dev.clockit.core.Totals
import dev.clockit.core.Usage
import dev.clockit.core.Words
import java.time.LocalDate
import kotlin.math.abs

/** The notifications the owner can switch on and off in Settings. */
class Summaries(
    private val context: Context,
    private val history: HistoryDb,
    private val store: Store,
    private val choices: AppChoices,
    private val prefs: Prefs,
    private val device: Device,
    private val notifications: Notifications,
) {
    suspend fun daily() {
        if (!store.settings().dailySummary) return
        val today = device.today()
        // Without usage access and without an agent there is nothing to say.
        val text = dailyText(today) ?: return
        notifications.summary(context.getString(R.string.summary_title, Words.date(today)), text, MainActivity.OPEN_ROUTINE)
    }

    /** What the day counted as, by the owner's choices and what the agent sorted, and what the phone measured. Null when that is nothing. */
    internal suspend fun dailyText(date: LocalDate): String? {
        val routine = history.dao().routine(date.toString())?.let(Sync::routine)
        val facts = history.dao().day(date.toString())?.let(DayKeeper::read)
        val apps = choices.all()
        val sum = Totals.day(facts, routine, apps)
        val phone = facts?.takeIf { it.screenMs > 0 || it.unlocks > 0 }?.let {
            context.resources.getQuantityString(R.plurals.summary_phone, it.unlocks, it.unlocks, Words.short(it.screenMs))
        }
        val totals = when {
            sum.productive + sum.personal + sum.wasted > 0 -> totals(R.string.summary_totals, sum.productive, sum.personal, sum.wasted) +
                if (sum.depends > 0) context.getString(R.string.summary_depends, minutes(sum.depends)) else ""
            phone != null && apps.isEmpty() -> context.getString(R.string.summary_choose)
            else -> null
        }
        return listOfNotNull(totals, phone).joinToString("\n").ifEmpty { null }
    }

    private fun totals(text: Int, productive: Int, personal: Int, wasted: Int) =
        context.getString(text, minutes(productive), minutes(personal), minutes(wasted))

    private fun minutes(minutes: Int) = Words.short(minutes * 60_000L)

    suspend fun weekly() {
        if (!store.settings().weeklyReport) return
        val today = device.today()
        val from = today.minusDays(30).toString()
        val days = history.dao().days(from, today.toString())
            .mapNotNull { record -> DayKeeper.read(record)?.let { LocalDate.parse(record.date) to it } }.toMap()
        if (days.isEmpty()) return
        val routines = history.dao().routines(from, today.toString())
            .mapNotNull { record -> Sync.routine(record)?.let { LocalDate.parse(record.date) to it } }.toMap()
        val split = Stats.routine(Range.WEEK, today, today, routines, days, choices.all()).split
        notifications.summary(
            context.getString(R.string.weekly_title), weeklyText(Stats.usage(Period.WEEK, today, days), split), MainActivity.OPEN_SCREEN_TIME,
        )
    }

    /** [split] is the average of a day. */
    internal fun weeklyText(usage: Usage, split: Split): String {
        val average = Words.short(usage.headlineMs)
        val change = usage.changePercent
        val first = when {
            change == null -> context.getString(R.string.weekly_average, average)
            change == 0 -> context.getString(R.string.weekly_same, average)
            change > 0 -> context.getString(R.string.weekly_more, average, change)
            else -> context.getString(R.string.weekly_less, average, abs(change))
        }
        val apps = usage.apps.filter { it.pkg != "other" }.take(3).joinToString(", ") { it.name }
        return listOfNotNull(
            first,
            totals(R.string.weekly_totals, split.productive, split.personal, split.wasted).takeIf { split.productive + split.personal + split.wasted > 0 },
            context.getString(R.string.weekly_apps, apps).takeIf { apps.isNotEmpty() },
        ).joinToString(" ")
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
