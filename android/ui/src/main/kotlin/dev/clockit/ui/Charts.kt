package dev.clockit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** One bar with its label. Bars are drawn against the highest [value]. */
internal data class Bar(val label: String?, val value: Long, val current: Boolean = false)

/** How wide the bars are and where they stand, as in the design. */
private fun barWidth(count: Int, step: Float): Dp =
    minOf(28.dp, (step * if (count == 7) 0.67f else 0.62f).roundToInt().coerceAtLeast(2).dp)

/** Centre of bar [i] of [count] over [width]. A week and a day run from edge to edge, the rest is spread evenly. */
private fun centre(i: Int, count: Int, width: Float, bar: Float): Float =
    if (count == 7 || count == 24) bar / 2 + i * (width - bar) / (count - 1) else (i + 0.5f) * width / count

private const val TALL = 120
private const val TALLEST_BAR = 113

/** The bar chart of Screen time, with labels below the bars. [summary] is what a screen reader says. */
@Composable
internal fun BarChart(bars: List<Bar>, summary: String, modifier: Modifier = Modifier) = Column(
    modifier.clearAndSetSemantics { contentDescription = summary },
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    val fill = colors.accent
    val none = colors.border
    val highest = bars.maxOfOrNull { it.value }?.coerceAtLeast(1) ?: 1
    Canvas(Modifier.fillMaxWidth().height(TALL.dp)) {
        val width = barWidth(bars.size, size.width / density / bars.size).toPx()
        val round = minOf(8.dp.toPx(), width / 3)
        bars.forEachIndexed { i, bar ->
            drawBar(centre(i, bars.size, size.width, width), width, bar.value.toFloat() / highest * TALLEST_BAR.dp.toPx(), round, fill, none)
        }
    }
    LimitFontScale(1.3f) {
        Labels(bars.map { it.label }, { i, width, bar -> centre(i, bars.size, width, bar) }, { step -> barWidth(bars.size, step) }) { i ->
            val on = bars[i].current
            Txt(bars[i].label.orEmpty(), 11, if (on) Bold else Medium, if (on) colors.text else colors.muted, maxLines = 1, softWrap = false)
        }
    }
}

/** The day in 24 thin bars, with an hour below every quarter. */
@Composable
internal fun HourChart(hours: List<Long>, summary: String) = Column(
    Modifier.clearAndSetSemantics { contentDescription = summary },
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    val fill = colors.accent
    val none = colors.border
    val highest = hours.maxOrNull()?.coerceAtLeast(1) ?: 1
    Canvas(Modifier.fillMaxWidth().height(72.dp)) {
        val width = 8.dp.toPx()
        hours.forEachIndexed { i, ms ->
            drawBar(centre(i, hours.size, size.width, width), width, ms.toFloat() / highest * size.height, 2.dp.toPx(), fill, none)
        }
    }
    LimitFontScale(1.3f) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00", "06", "12", "18", "23").forEach { Txt(it, 11, Medium, colors.muted, maxLines = 1) }
        }
    }
}

/** A bar from the bottom up, or a short dash when there is nothing to show. */
private fun DrawScope.drawBar(centre: Float, width: Float, height: Float, round: Float, fill: Color, none: Color) {
    val least = 2.dp.toPx()
    val h = if (height <= 0f) least else maxOf(height, least)
    val r = minOf(round, h / 2)
    drawRoundRect(if (height <= 0f) none else fill, Offset(centre - width / 2, size.height - h), Size(width, h), CornerRadius(if (height <= 0f) 0f else r))
}

/** Puts labels under the middle of their bars, and keeps them inside the chart. */
@Composable
private fun Labels(labels: List<String?>, centre: (Int, Float, Float) -> Float, bar: (Float) -> Dp, label: @Composable (Int) -> Unit) {
    val shown = labels.indices.filter { labels[it] != null }
    Layout({ shown.forEach { label(it) } }, Modifier.fillMaxWidth()) { texts, constraints ->
        val placed = texts.map { it.measure(Constraints()) }
        val width = constraints.maxWidth
        val bars = bar(width / density / labels.size).toPx()
        layout(width, placed.maxOfOrNull { it.height } ?: 0) {
            placed.forEachIndexed { n, text ->
                val x = centre(shown[n], width.toFloat(), bars) - text.width / 2f
                text.place(x.roundToInt().coerceIn(0, maxOf(0, width - text.width)), 0)
            }
        }
    }
}

/** A stack of parts, listed from the top. */
internal data class Stack(val label: String, val parts: List<Long>, val current: Boolean)

/** The stacked bars of Statistics. */
@Composable
internal fun StackChart(stacks: List<Stack>, fills: List<Color>, summary: String) = Column(
    Modifier.clearAndSetSemantics { contentDescription = summary },
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    val none = colors.border
    val highest = stacks.maxOfOrNull { it.parts.sum() }?.coerceAtLeast(1) ?: 1
    val edge = { i: Int, width: Float, bar: Float -> bar / 2 + if (stacks.size < 2) 0f else i * (width - bar) / (stacks.size - 1) }
    val wide = { step: Float -> barWidth(stacks.size, step) }
    Canvas(Modifier.fillMaxWidth().height(136.dp)) {
        val width = wide(size.width / density / stacks.size.coerceAtLeast(1)).toPx()
        val gap = 2.dp.toPx()
        stacks.forEachIndexed { i, stack ->
            val left = edge(i, size.width, width) - width / 2
            val parts = stack.parts.withIndex().filter { it.value > 0 }
            if (parts.isEmpty()) {
                drawRect(none, Offset(left, size.height - gap), Size(width, gap))
                return@forEachIndexed
            }
            val height = (stack.parts.sum().toFloat() / highest * size.height).coerceAtLeast(gap * parts.size * 2)
            val room = height - gap * (parts.size - 1)
            var y = size.height - height
            val shape = Path().apply {
                addRoundRect(RoundRect(Rect(left, y, left + width, size.height), CornerRadius(5.dp.toPx())))
            }
            clipPath(shape) {
                parts.forEach { (n, value) ->
                    val h = value.toFloat() / stack.parts.sum() * room
                    drawRect(fills[n], Offset(left, y), Size(width, h), alpha = if (stack.current) 1f else 0.45f)
                    y += h + gap
                }
            }
        }
    }
    LimitFontScale(1.3f) {
        Labels(stacks.map { it.label }, edge, wide) { i ->
            val on = stacks[i].current
            Txt(stacks[i].label, 11, if (on) Bold else Medium, if (on) colors.text else colors.muted, maxLines = 1, softWrap = false)
        }
    }
}

/** Parts of a whole next to each other, with small gaps. */
@Composable
internal fun SplitBar(parts: List<Pair<Long, Color>>, modifier: Modifier = Modifier, empty: Color = colors.surface2) = Canvas(modifier.fillMaxWidth().height(8.dp)) {
    val shown = parts.filter { it.first > 0 }
    if (shown.isEmpty()) {
        drawRoundRect(empty, cornerRadius = CornerRadius(4.dp.toPx()))
        return@Canvas
    }
    val gap = 2.dp.toPx()
    val room = size.width - gap * (shown.size - 1)
    val total = shown.sumOf { it.first }.toFloat()
    val shape = Path().apply { addRoundRect(RoundRect(Rect(0f, 0f, size.width, size.height), CornerRadius(4.dp.toPx()))) }
    clipPath(shape) {
        var x = 0f
        shown.forEach { (value, color) ->
            val w = value / total * room
            drawRect(color, Offset(x, 0f), Size(w, size.height))
            x += w + gap
        }
    }
}
