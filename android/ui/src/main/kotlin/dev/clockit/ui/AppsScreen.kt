package dev.clockit.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.Category
import dev.clockit.core.DayFacts
import dev.clockit.core.Words
import java.time.LocalDate

/** Many small apps added up. They have no page and no choice of their own. */
internal const val OTHER_APPS = "other"

private const val DAYS_LISTED = 28L

/** Null is Depends. */
internal val CHOICES: List<Category?> = Category.entries + null

@Composable
internal fun choiceLabel(category: Category?) = category?.label() ?: stringResource(R.string.depends)

@Composable
internal fun choiceColor(category: Category?) = category?.color() ?: colors.muted

@Composable
internal fun ChoiceBadge(category: Category?) = Badge(choiceLabel(category), category?.color() ?: colors.text2)

/** An app and its average over the days something was measured on. */
internal data class UsedApp(val pkg: String, val name: String, val msPerDay: Long)

/** The apps of the last four weeks, most used first. */
internal fun usedApps(days: Map<LocalDate, DayFacts>, today: LocalDate): List<UsedApp> {
    val listed = days.filterKeys { it > today.minusDays(DAYS_LISTED) && it <= today }.toSortedMap().values
    return listed.flatMap { it.apps }.filter { it.pkg != OTHER_APPS && it.ms > 0 }.groupBy { it.pkg }
        .map { (pkg, uses) -> UsedApp(pkg, uses.last().name, uses.sumOf { it.ms } / listed.size) }
        .sortedWith(compareByDescending<UsedApp> { it.msPerDay }.thenBy { it.name })
}

/** What the owner says each app is. */
@Composable
internal fun AppsScreen(clockIt: ClockIt, tab: Tab?, act: (suspend ClockIt.() -> Unit) -> Unit, onBack: () -> Unit) {
    val now by clockIt.now.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val categories by clockIt.appCategories.collectAsStateWithLifecycle()
    val today = now.date()
    val days by remember(clockIt, today) { clockIt.days(today.minusDays(DAYS_LISTED - 1), today) }.collectAsStateWithLifecycle(null)
    val apps = days?.let { remember(it, today) { usedApps(it, today) } }
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = apps?.find { it.pkg == choosing }

    Screen(
        tab, top = 20.dp, gap = 20.dp,
        covered = chosen != null,
        over = { ChoiceSheet(chosen?.pkg, chosen?.name.orEmpty(), categories, act) { choosing = null } },
    ) {
        BackBar(stringResource(R.string.apps), onBack)
        if (permissions[Permission.USAGE] == false) UsageRow(clockIt)
        if (apps == null) return@Screen
        if (apps.isEmpty()) {
            if (permissions[Permission.USAGE] != false) Notice(R.drawable.ic_apps, stringResource(R.string.no_apps))
            return@Screen
        }
        RowsPanel(apps) { app ->
            val large = largeText()
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { choosing = app.pkg }.padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppTile(app.name, 40.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(app.name, 16, Bold, maxLines = 2)
                    Txt(stringResource(R.string.a_day, Words.short(app.msPerDay.coerceAtLeast(60_000))), 13, Medium, colors.text2)
                    if (large) Box(Modifier.padding(top = 6.dp)) { ChoiceBadge(categories[app.pkg]) }
                }
                if (!large) ChoiceBadge(categories[app.pkg])
            }
        }
    }
}

/** Offers the permission without which nothing can be measured. */
@Composable
internal fun UsageRow(clockIt: ClockIt) =
    RowsPanel(listOf(Ask.USAGE)) { AskRow(it, granted = false) { clockIt.ask(Permission.USAGE) } }

/** Productive, Personal, Wasted or Depends for one app. Open while [pkg] isn't null. */
@Composable
internal fun BoxScope.ChoiceSheet(
    pkg: String?,
    name: String,
    categories: Map<String, Category>,
    act: (suspend ClockIt.() -> Unit) -> Unit,
    onClose: () -> Unit,
) = SheetHost(pkg?.let { it to name }, title = { it.second }, onDismiss = onClose) { (shown, title) ->
    var choice by rememberSaveable(shown) { mutableStateOf(categories[shown]) }
    Column(Modifier.selectableGroup()) {
        CHOICES.forEachIndexed { i, option ->
            if (i > 0) Line()
            RadioRow(choiceLabel(option), choice == option, dot = choiceColor(option)) { choice = option }
        }
    }
    Button(
        stringResource(R.string.done),
        {
            val picked = choice
            if (picked != categories[shown]) act { setAppCategory(shown, title, picked) }
            onClose()
        },
        Modifier.fillMaxWidth(),
    )
}
