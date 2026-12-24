package dev.clockit.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

@Composable
internal fun Sym(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = colors.text2,
    description: String? = null,
) = Icon(painterResource(icon), description, modifier.size(size), tint)

/** The rounded tile behind an icon. */
@Composable
internal fun IconTile(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    fill: Color = colors.surface2,
    tint: Color = colors.text2,
    iconSize: Dp = 24.dp,
) = Box(modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(fill), contentAlignment = Alignment.Center) {
    Sym(icon, size = iconSize, tint = tint)
}

internal val CardShape = RoundedCornerShape(20.dp)

/** A white card. With a [line], the border counts as part of the padding, as in the design. */
@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    line: Color? = null,
    lineWidth: Dp = 1.dp,
    shape: Shape = CardShape,
    padding: Dp = 16.dp,
    gap: Dp = 0.dp,
    clickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    modifier
        .fillMaxWidth()
        .clip(shape)
        .background(colors.surface)
        .then(if (line != null) Modifier.border(lineWidth, line, shape).padding(lineWidth) else Modifier)
        .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick) else Modifier)
        .padding(padding),
    verticalArrangement = Arrangement.spacedBy(gap),
    content = content,
)

/** A card of rows with lines between them. */
@Composable
internal fun <T> RowsPanel(items: List<T>, modifier: Modifier = Modifier, line: Color? = null, row: @Composable (T) -> Unit) = Column(
    modifier
        .fillMaxWidth()
        .clip(CardShape)
        .background(colors.surface)
        .then(if (line != null) Modifier.border(1.dp, line, CardShape).padding(1.dp) else Modifier)
        .padding(vertical = 4.dp),
) {
    items.forEachIndexed { i, item ->
        if (i > 0) Line()
        row(item)
    }
}

@Composable
internal fun Line(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(colors.border))

@Composable
internal fun ListRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    tileFill: Color = colors.surface2,
    tileTint: Color = colors.text2,
    titleColor: Color = colors.text,
    titleLines: Int = Int.MAX_VALUE,
    /** Stands on the right, or below the text when that is too large to leave room. */
    badge: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) = Row(
    modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconTile(icon, fill = tileFill, tint = tileTint)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Txt(title, 16, Bold, titleColor, maxLines = titleLines)
        if (subtitle != null) Txt(subtitle, 13, Medium, colors.text2)
        if (badge != null && largeText()) Box(Modifier.padding(top = 6.dp)) { badge() }
    }
    if (badge != null && !largeText()) badge()
    trailing()
}

/** Whether things that stand side by side in the design should go below each other. */
@Composable
internal fun largeText() = LocalDensity.current.fontScale > 1.3f

@Composable
internal fun Chevron(size: Dp = 24.dp, tint: Color = colors.text2) = Sym(R.drawable.ic_chevron, size = size, tint = tint)

/** Only the look of a switch, for rows that are one big switch themselves. */
@Composable
internal fun SwitchLook(on: Boolean, modifier: Modifier = Modifier) {
    val at by animateDpAsState(if (on) 19.dp else 3.dp, label = "knob")
    val track by animateColorAsState(if (on) colors.accent else colors.border, label = "track")
    val knob by animateColorAsState(if (on) colors.onAccent else colors.text2, label = "knob colour")
    Box(modifier.size(40.dp, 24.dp).clip(CircleShape).background(track)) {
        Box(Modifier.offset { IntOffset(at.roundToPx(), 3.dp.roundToPx()) }.size(18.dp).clip(CircleShape).background(knob))
    }
}

/** A switch of its own. The touch area grows to 48 dp by itself. */
@Composable
internal fun Switch(on: Boolean, label: String, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val state = onOff(on)
    SwitchLook(
        on,
        modifier
            .clip(CircleShape)
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label; stateDescription = state },
    )
}

@Composable
internal fun onOff(on: Boolean) = stringResource(if (on) R.string.on else R.string.off)

/** A whole row that works as a switch. */
@Composable
internal fun Modifier.switchRow(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): Modifier {
    val state = onOff(on)
    return toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).semantics { stateDescription = state }
}

internal enum class ButtonKind { PRIMARY, SECONDARY, DANGER }

@Composable
internal fun Button(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.PRIMARY,
    enabled: Boolean = true,
    height: Dp = 52.dp,
) {
    val fill = when {
        !enabled || kind == ButtonKind.SECONDARY -> colors.surface2
        kind == ButtonKind.DANGER -> colors.danger
        else -> colors.accent
    }
    val ink = when {
        !enabled -> colors.muted
        kind == ButtonKind.SECONDARY -> colors.text
        kind == ButtonKind.DANGER -> colors.onDanger
        else -> colors.onAccent
    }
    Box(
        modifier
            .heightIn(min = height)
            .clip(RoundedCornerShape(16.dp))
            .background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Txt(text, 16, Bold, ink, align = TextAlign.Center)
    }
}

/** Two buttons side by side, or below each other when the text is large. */
@Composable
internal fun ButtonPair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (largeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            second(Modifier.fillMaxWidth())
            first(Modifier.fillMaxWidth())
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun Badge(text: String, ink: Color, modifier: Modifier = Modifier) = Txt(
    text, 12, Bold, ink,
    modifier.clip(CircleShape).background(ink.soft()).padding(horizontal = 10.dp, vertical = 4.dp),
    maxLines = 2,
)

/** The round button with a thin ring from the headers. */
@Composable
internal fun RingButton(@DrawableRes icon: Int, label: String, iconSize: Dp = 24.dp, tint: Color = colors.text2, onClick: () -> Unit) = Box(
    Modifier.size(42.dp).clip(CircleShape).border(1.dp, colors.border, CircleShape).clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Sym(icon, size = iconSize, tint = tint, description = label)
}

/** An icon alone, such as back and close. */
@Composable
internal fun IconButton(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, tint: Color = colors.text, onClick: () -> Unit) = Box(
    modifier.size(24.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Sym(icon, tint = tint, description = label)
}

/** The small white square button of Routine and Statistics. */
@Composable
internal fun SquareButton(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(colors.surface).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    Sym(icon, size = 20.dp, tint = if (enabled) colors.text else colors.muted, description = label)
}

/** Back arrow and title, for pages below a tab. */
@Composable
internal fun BackBar(title: String, onBack: () -> Unit) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(R.drawable.ic_back, stringResource(R.string.back), onClick = onBack)
    Title(title, 22, Modifier.weight(1f))
}

@Composable
internal fun <T> Segments(options: List<T>, selected: T, label: @Composable (T) -> String, padding: Dp, onSelect: (T) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surface2).padding(4.dp).selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
) {
    options.forEach { option ->
        val on = option == selected
        val shape = RoundedCornerShape(10.dp)
        Box(
            Modifier
                .weight(1f)
                .then(if (on) Modifier.dropShadow(shape, Shadow(radius = 3.dp, color = Color.Black.copy(alpha = 0.08f), offset = DpOffset(0.dp, 1.dp))).clip(shape).background(if (colors.dark) colors.border else colors.surface) else Modifier.clip(shape))
                .selectable(on, role = Role.RadioButton) { onSelect(option) }
                .padding(vertical = padding),
            contentAlignment = Alignment.Center,
        ) {
            LimitFontScale(1.5f) { Txt(label(option), 14, if (on) Bold else SemiBold, if (on) colors.text else colors.text2, maxLines = 1) }
        }
    }
}

/** A choice in a sheet. [detail] and a chevron show that it opens a page of its own. */
@Composable
internal fun RadioRow(text: String, selected: Boolean, detail: String? = null, dot: Color? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 15.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(22.dp).border(2.dp, if (selected) colors.accent else colors.muted, CircleShape), contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(colors.accent))
    }
    Txt(text, 16, Bold, modifier = Modifier.weight(1f))
    if (dot != null) Dot(dot, 10.dp)
    if (detail != null) {
        Txt(detail, 14, Medium, colors.text2, Modifier.widthIn(max = 160.dp), align = TextAlign.End)
        Chevron(18.dp)
    }
}

@Composable
internal fun Dot(color: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(color))

/** What a screen says when there is nothing to show. */
@Composable
internal fun Notice(@DrawableRes icon: Int, title: String, text: String? = null, line: Color? = null, action: String? = null, onAction: () -> Unit = {}) = Panel(line = line) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = if (text == null) Alignment.CenterVertically else Alignment.Top) {
        IconTile(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, 16, Bold)
            if (text != null) Txt(text, 13, Medium, colors.text2, leading = 1.45f)
            if (action != null) {
                Txt(
                    action, 14, Bold, colors.accent,
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onAction).padding(top = 10.dp, bottom = 4.dp),
                )
            }
        }
    }
}

/** The heading of a card, with a small note on the right. */
@Composable
internal fun CardHead(title: String, note: String? = null) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Title(title, 15, Modifier.weight(1f), Bold)
    if (note != null) Txt(note, 13, SemiBold, colors.text2)
}

/** A horizontal bar. [part] is how much of it is filled. */
@Composable
internal fun Meter(part: Float, height: Dp, modifier: Modifier = Modifier, color: Color = colors.accent) =
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height / 2)).background(colors.surface2)) {
        Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(height).clip(RoundedCornerShape(height / 2)).background(color))
    }
