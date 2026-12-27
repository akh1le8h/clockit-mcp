package dev.clockit.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Status bar, navigation bar, cut-outs and keyboard. Null means those of the window; tests set their own. */
internal val LocalInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
private fun insets() = LocalInsets.current ?: WindowInsets.safeDrawing

internal enum class Tab(@param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    HOME(R.string.home, R.drawable.ic_home),
    SCREEN_TIME(R.string.screen_time, R.drawable.ic_chart),
    ROUTINE(R.string.routine, R.drawable.ic_routine),
}

/** Opens one of the three tabs. */
internal val LocalOpenTab = staticCompositionLocalOf<(Tab) -> Unit> { {} }

private val MaxWidth = 560.dp

/**
 * One screen: a scrolling column on the background, the tab bar below it when [tab] is given, and [over] on top of
 * everything for sheets and menus. Content shorter than the screen can push things down with a weight.
 */
@Composable
internal fun Screen(
    tab: Tab? = null,
    top: Dp = 16.dp,
    bottom: Dp = 16.dp,
    gap: Dp = 16.dp,
    scroll: ScrollState = rememberScrollState(),
    /** Hides the screen from screen readers while a sheet covers it. */
    covered: Boolean = false,
    align: Alignment.Horizontal = Alignment.Start,
    over: @Composable BoxScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().background(colors.bg)) {
        Column(Modifier.fillMaxSize().then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)) {
            // The status bar stays outside the scrolling, so that nothing slides under it
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(insets().only(WindowInsetsSides.Top))) {
                val sides = WindowInsetsSides.Horizontal
                val side = maxOf(16.dp, (maxWidth - MaxWidth) / 2)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .heightIn(min = maxHeight)
                        .windowInsetsPadding(insets().only(if (tab == null) sides + WindowInsetsSides.Bottom else sides))
                        .padding(start = side, end = side, top = top, bottom = bottom),
                    verticalArrangement = Arrangement.spacedBy(gap),
                    horizontalAlignment = align,
                    content = content,
                )
            }
            if (tab != null) TabBar(tab)
        }
        over()
    }
}

@Composable
private fun TabBar(current: Tab) {
    val open = LocalOpenTab.current
    val line = colors.border
    Box(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .drawBehind { drawRect(line, size = Size(size.width, 1.dp.toPx())) }
            .windowInsetsPadding((LocalInsets.current ?: WindowInsets.systemBars).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        contentAlignment = Alignment.Center,
    ) {
        LimitFontScale(1.5f) {
            Row(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(min = 72.dp).padding(start = 44.dp, end = 44.dp, top = 1.dp).selectableGroup(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tab.entries.forEach { tab ->
                    val selected = tab == current
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(16.dp, 16.dp, 2.dp, 2.dp))
                            .selectable(selected, role = Role.Tab) { open(tab) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier.clip(CircleShape).background(if (selected) colors.accentSoft else colors.surface)
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Sym(tab.icon, tint = if (selected) colors.accent else colors.muted)
                        }
                        Txt(
                            stringResource(tab.label), 12, if (selected) Bold else Medium,
                            if (selected) colors.text else colors.muted, maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Holds on to the last sheet while it slides out. */
private class Last<T : Any>(var value: T?)

/** Dragging a sheet down once its content is at the top. */
private class Pull(private val far: Float, private val onDismiss: () -> Unit) : NestedScrollConnection {
    var by by mutableFloatStateOf(0f)
        private set

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0 || by <= 0) return Offset.Zero
        val used = maxOf(available.y, -by)
        by += used
        return Offset(0f, used)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
        by += available.y
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (by <= 0) return Velocity.Zero
        if (by > far || available.y > 2000f) onDismiss() else animate(by, 0f) { v, _ -> by = v }
        return available
    }
}

/**
 * A bottom sheet inside the screen, drawn as in the design. Shown while [value] isn't null. Tapping beside it, dragging it
 * down and the back gesture call [onDismiss].
 */
@Composable
internal fun <T : Any> BoxScope.SheetHost(
    value: T?,
    title: (T) -> String?,
    onDismiss: () -> Unit,
    gap: Dp = 16.dp,
    onBack: () -> Unit = onDismiss,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    val last = remember { Last(value) }
    if (value != null) last.value = value
    BackHandler(enabled = value != null, onBack = onBack)
    AnimatedVisibility(value != null, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.fillMaxSize().background(colors.scrim)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
                .clearAndSetSemantics { },
        )
    }
    AnimatedVisibility(
        value != null,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        val shown = last.value ?: return@AnimatedVisibility
        val far = with(LocalDensity.current) { 80.dp.toPx() }
        val dismissNow by rememberUpdatedState(onDismiss)
        val pull = remember { Pull(far) { dismissNow() } }
        val name = title(shown)
        Column(
            Modifier
                .windowInsetsPadding(insets().only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = 16.dp)
                .offset { IntOffset(0, pull.by.roundToInt()) }
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(colors.surface)
                .nestedScroll(pull)
                .semantics {
                    isTraversalGroup = true
                    paneTitle = name.orEmpty()
                    dismiss { onDismiss(); true }
                }
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(insets().only(WindowInsetsSides.Bottom))
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(colors.border))
            if (name != null) Title(name, 18, weight = Bold)
            content(shown)
        }
    }
}

/** A gap of a fixed height, for the few places where a column's spacing isn't enough. */
@Composable
internal fun Gap(height: Dp) = Box(Modifier.height(height))
