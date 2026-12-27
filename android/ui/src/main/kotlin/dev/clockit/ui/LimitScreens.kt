package dev.clockit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clockit.core.Limiting

/** The daily limits to choose from, in minutes. Null is none. */
internal val APP_LIMITS: List<Int?> = listOf(null, 15, 30, 45, 60, 90, 120, 180)
internal val DAY_LIMITS: List<Int?> = listOf(null, 30, 60, 90, 120, 180, 240, 300, 360, 480)

@Composable
private fun limitLabel(minutes: Int?) = minutes?.let { brief(it) } ?: stringResource(R.string.off)

/** A limit, and the way to change it. */
@Composable
internal fun LimitRow(minutes: Int?, onClick: () -> Unit) = Panel(onClick = onClick) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(stringResource(R.string.daily_limit), 15, Bold, modifier = Modifier.weight(1f))
        Txt(limitLabel(minutes), 14, Bold, colors.text2)
        Chevron(20.dp, colors.muted)
    }
}

/** Offers the permission without which nothing can be covered. */
@Composable
internal fun OverlayRow(clockIt: ClockIt) =
    RowsPanel(listOf(Ask.OVERLAY)) { AskRow(it, granted = false) { clockIt.ask(Permission.OVERLAY) } }

@Composable
internal fun BoxScope.LimitSheet(open: Boolean, title: String, choices: List<Int?>, now: Int?, onDismiss: () -> Unit, onDone: (Int?) -> Unit) =
    SheetHost(title.takeIf { open }, title = { it }, onDismiss = onDismiss) {
        var choice by rememberSaveable(now) { mutableStateOf(now) }
        Column(Modifier.selectableGroup()) {
            choices.forEachIndexed { i, option ->
                if (i > 0) Line()
                RadioRow(limitLabel(option), choice == option) { choice = option }
            }
        }
        Button(stringResource(R.string.done), { onDone(choice) }, Modifier.fillMaxWidth())
    }

/** Over an app whose time is up, or over the whole phone when [app] is null. Wrap nothing around it, it brings its theme. */
@Composable
fun LimitScreen(app: String?, minutes: Int, look: Look = Look(), onClose: () -> Unit, onPhone: () -> Unit, onBackIn: () -> Unit) = ClockItTheme(look) {
    Column(
        Modifier.fillMaxSize().background(colors.bg).windowInsetsPadding(LocalInsets.current ?: WindowInsets.safeDrawing)
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(132.dp).clip(CircleShape).background(colors.accent), contentAlignment = Alignment.Center) {
                    Sym(R.drawable.ic_lock, size = 40.dp, tint = colors.onAccent)
                }
                Gap(16.dp)
                Title(stringResource(R.string.times_up), 26, align = TextAlign.Center)
                Txt(
                    if (app == null) stringResource(R.string.times_up_day, brief(minutes)) else stringResource(R.string.times_up_app, app, brief(minutes)),
                    15, Medium, colors.text2, align = TextAlign.Center,
                )
            }
        }
        Gap(16.dp)
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (app == null) {
                Button(stringResource(R.string.phone), onPhone, Modifier.fillMaxWidth(), height = 64.dp)
                Button(stringResource(R.string.get_back_in), onBackIn, Modifier.fillMaxWidth(), ButtonKind.SECONDARY)
            } else {
                Button(stringResource(R.string.close), onClose, Modifier.fillMaxWidth(), height = 64.dp)
            }
        }
    }
}

/** The wait, and then the sentence that frees the phone for a while. Wrap nothing around it, it brings its theme. */
@Composable
fun BackInScreen(now: Long, readyAt: Long, look: Look = Look(), onBack: () -> Unit, onUnlock: () -> Unit) = ClockItTheme(look) {
    var typed by rememberSaveable { mutableStateOf("") }
    Screen(bottom = 24.dp) {
        BackBar(stringResource(R.string.get_back_in), onBack)
        val left = (readyAt - now + 999).coerceAtLeast(0) / 1000
        if (left > 0) {
            Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LimitFontScale(1.25f) { Txt("%d:%02d".format(left / 60, left % 60), 84, ExtraBold, tracking = (-2).sp, maxLines = 1, softWrap = false) }
            }
        } else {
            val sentence = stringResource(R.string.back_in_sentence)
            val label = stringResource(R.string.type_the_sentence)
            Txt(sentence, 20, Bold, leading = 1.35f)
            BasicTextField(
                typed,
                { typed = it.replace('\n', ' ').take(sentence.length + 20) },
                Modifier.fillMaxWidth().semantics { contentDescription = label },
                textStyle = manropeStyle(16, Medium, colors.text),
                cursorBrush = SolidColor(colors.accent),
                // Typed out, not suggested
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false),
                decorationBox = { field ->
                    val shape = RoundedCornerShape(14.dp)
                    Box(Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(shape).background(colors.surface).border(1.dp, colors.border, shape).padding(17.dp)) {
                        field()
                    }
                },
            )
            Button(stringResource(R.string.unlock), onUnlock, Modifier.fillMaxWidth(), enabled = Limiting.matches(typed, sentence))
        }
    }
}
