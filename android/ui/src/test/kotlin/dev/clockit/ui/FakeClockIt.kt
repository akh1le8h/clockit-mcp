package dev.clockit.ui

import dev.clockit.core.CalendarEvent
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Limits
import dev.clockit.core.Repeat
import dev.clockit.core.Routine
import dev.clockit.core.Rule
import dev.clockit.core.RuleStatus
import dev.clockit.core.Settings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.time.LocalDate

/** Everything in memory. Starts out with the data in the design, and [calls] records what the screens asked for. */
class FakeClockIt(at: String = "2026-12-13T23:18") : ClockIt {
    val calls = mutableListOf<String>()

    override val now = MutableStateFlow(Design.at(at))
    override val look = MutableStateFlow(Look())
    override val connection = MutableStateFlow(
        Connection(
            Connection.State.CONNECTED, "https://clockit.alex.workers.dev", lastSync = now.value - 2 * MIN, agentConnected = true,
            agentLastSeen = now.value - MIN, laptops = listOf(Connection.Laptop("My laptop", now.value - 2 * MIN)),
        ),
    )
    override val appCategories = MutableStateFlow<Map<String, Category>>(emptyMap())
    override val welcomed = MutableStateFlow(false)
    override val limits = MutableStateFlow(Limits())
    override val rules = MutableStateFlow(Design.rules)
    override val asleepSince = MutableStateFlow<Long?>(Design.at("2026-12-13T23:12"))
    override val calendar = MutableStateFlow<List<CalendarEvent>?>(
        listOf(CalendarEvent("e1", "Design review", Design.at("2026-12-14T10:00"), Design.at("2026-12-14T11:00"), calendar = "Work")),
    )
    override val settings = MutableStateFlow(Settings())
    override val permissions = MutableStateFlow(Permission.entries.associateWith { it != Permission.BATTERY })

    val stored = MutableStateFlow<Map<LocalDate, DayFacts>>(emptyMap())
    val sorted = MutableStateFlow<Map<LocalDate, Routine>>(emptyMap())
    /** For days without a routine. */
    var raw: (LocalDate) -> RoutineDay = { RoutineDay(it, null, stored.value[it]) }
    var pairResult = PairResult.OK

    override fun rule(id: String): Flow<RuleRow?> = rules.map { list -> list.find { it.rule.id == id } }
    override fun days(from: LocalDate, to: LocalDate) = stored.map { days -> days.filterKeys { it in from..to } }
    override fun routine(date: LocalDate) = sorted.map { days -> raw(date).copy(routine = days[date]) }
    override fun routines(from: LocalDate, to: LocalDate) = sorted.map { days -> days.filterKeys { it in from..to } }

    private fun change(id: String, how: (RuleRow) -> RuleRow) {
        rules.value = rules.value.map { if (it.rule.id == id) how(it) else it }
    }

    override suspend fun createRule(prompt: String, repeat: Repeat): String {
        calls += "create $prompt | $repeat"
        rules.value = listOf(RuleRow(Rule("r_new", status = RuleStatus.WAITING, title = prompt, prompt = prompt, repeat = repeat))) + rules.value
        return "r_new"
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        calls += "enabled $id $enabled"
        change(id) { it.copy(rule = it.rule.copy(enabled = enabled)) }
    }

    override suspend fun setRepeat(id: String, repeat: Repeat) {
        calls += "repeat $id $repeat"
        change(id) { it.copy(rule = it.rule.copy(repeat = repeat)) }
    }

    override suspend fun setSkipNext(id: String, skip: Boolean) {
        calls += "skip $id $skip"
        change(id) { it.copy(rule = it.rule.copy(skipDate = if (skip) it.nextDate?.toString() else null)) }
    }

    override suspend fun deleteRule(id: String) {
        calls += "delete $id"
        rules.value = rules.value.filter { it.rule.id != id }
    }

    override suspend fun setSettings(settings: Settings) {
        this.settings.value = settings
    }

    override suspend fun setWelcomed() {
        welcomed.value = true
    }

    override suspend fun setAppCategory(pkg: String, name: String, category: Category?) {
        calls += "category $pkg $category"
        appCategories.value = if (category == null) appCategories.value - pkg else appCategories.value + (pkg to category)
    }

    override suspend fun setAppLimit(pkg: String, minutes: Int?) {
        calls += "limit $pkg $minutes"
        limits.value = limits.value.let { it.copy(apps = if (minutes == null) it.apps - pkg else it.apps + (pkg to minutes)) }
    }

    override suspend fun setDayLimit(minutes: Int?) {
        calls += "limit day $minutes"
        limits.value = limits.value.copy(day = minutes)
    }

    override suspend fun setLook(look: Look) {
        this.look.value = look
    }

    override suspend fun correctRoutine(date: LocalDate, from: Long, to: Long, title: String, category: Category) {
        calls += "correct $date $title $category"
    }

    override suspend fun refresh() {
        calls += "refresh"
    }

    override suspend fun pair(address: String, secretOrCode: String): PairResult {
        calls += "pair $address $secretOrCode"
        if (pairResult == PairResult.OK) connection.value = connection.value.copy(state = Connection.State.CONNECTED)
        return pairResult
    }

    override suspend fun unpair() {
        calls += "unpair"
        connection.value = Connection()
    }

    override fun ask(permission: Permission) {
        calls += "ask $permission"
    }

    override fun openCalendarEvent(event: CalendarEvent) {
        calls += "event ${event.id}"
    }

    override fun openUrl(url: String) {
        calls += "open $url"
    }
}

internal const val MIN = 60_000L
