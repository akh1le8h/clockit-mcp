package dev.clockit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clockit.core.Words
import java.time.Instant

/** The full-screen alarm, for the alarm activity. [now] is the time to show. Wrap nothing around it, it brings its theme. */
@Composable
fun RingingScreen(ringing: Ringing, now: Long, look: Look = Look(), onDismiss: () -> Unit, onSnooze: () -> Unit) = ClockItTheme(look) {
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.bg).windowInsetsPadding(LocalInsets.current ?: WindowInsets.safeDrawing)) {
        val low = maxHeight < 480.dp
        if (low) {
            // A phone on its side: the time on the left, the buttons on the right
            Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { Face(ringing, now) }
                Box(Modifier.weight(1f)) { Actions(ringing, onDismiss, onSnooze) }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    // The bell makes way for the title on small phones and with large text
                    val bell = maxHeight > 340.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                    ) {
                        if (bell) {
                            Box(Modifier.size(132.dp).clip(CircleShape).background(colors.accent), contentAlignment = Alignment.Center) {
                                Sym(R.drawable.ic_alarm, size = 40.dp, tint = colors.onAccent)
                            }
                            Gap(16.dp)
                        }
                        Face(ringing, now)
                    }
                }
                Gap(16.dp)
                Box(Modifier.widthIn(max = 480.dp)) { Actions(ringing, onDismiss, onSnooze) }
            }
        }
    }
}

@Composable
private fun Face(ringing: Ringing, now: Long) {
    LimitFontScale(1.25f) { Txt(Words.time(now, zone()), 84, ExtraBold, tracking = (-2).sp, maxLines = 1, softWrap = false) }
    ringing.titles.forEach { Title(it, 20, weight = Bold, align = TextAlign.Center) }
    val hour = Instant.ofEpochMilli(now).atZone(zone()).hour
    val greeting = if (hour in 4..11) stringResource(R.string.good_morning) else null
    val since = ringing.asleepSince?.let { stringResource(R.string.asleep_since, Words.time(it, zone())) }
    val text = listOfNotNull(since, greeting).joinToString(" · ").replaceFirstChar(Char::uppercase)
    if (text.isNotEmpty()) Txt(text, 14, Medium, colors.text2, align = TextAlign.Center)
}

@Composable
private fun Actions(ringing: Ringing, onDismiss: () -> Unit, onSnooze: () -> Unit) =
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(stringResource(R.string.dismiss), onDismiss, Modifier.fillMaxWidth(), height = 64.dp)
        Button(stringResource(R.string.snooze, ringing.snoozeMin), onSnooze, Modifier.fillMaxWidth(), ButtonKind.SECONDARY)
        Txt(pluralStringResource(R.plurals.stops_after, ringing.stopAfterMin, ringing.stopAfterMin), 12, Medium, colors.muted, align = TextAlign.Center)
    }
