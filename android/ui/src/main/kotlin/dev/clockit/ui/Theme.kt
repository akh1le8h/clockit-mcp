package dev.clockit.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** The design's colour tokens. */
@Immutable
internal data class Palette(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val border: Color,
    val text: Color,
    val text2: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val onDanger: Color,
    val productive: Color,
    val personal: Color,
    val blue: Color,
    val purple: Color,
    /** Phone use on the timeline. Doesn't follow the accent, so that it never looks like another kind. */
    val orange: Color,
    val scrim: Color,
) {
    val accentSoft get() = accent.soft()
    val accentLine get() = accent.copy(alpha = 0.35f)
    val successSoft get() = success.soft()
    val warningSoft get() = warning.soft()
    val neutralSoft get() = text2.soft()
}

internal fun Color.soft() = copy(alpha = 0.14f)

private val Ink = Color(0xFF16181B)

internal fun Accent.color(dark: Boolean): Color = when (this) {
    Accent.EMBER -> if (dark) Color(0xFFFF7D3B) else Color(0xFFE8590C)
    Accent.OCEAN -> if (dark) Color(0xFF7BA4F5) else Color(0xFF3A6ED8)
    Accent.IRIS -> if (dark) Color(0xFFAB93F2) else Color(0xFF7A58D6)
    Accent.TEAL -> if (dark) Color(0xFF38BDAD) else Color(0xFF0E9384)
    Accent.ROSE -> if (dark) Color(0xFFF2749C) else Color(0xFFD6336C)
    Accent.GRAPHITE -> if (dark) Color(0xFFC3CAD4) else Color(0xFF3B4048)
}

internal fun palette(accent: Accent, dark: Boolean) = if (dark) {
    Palette(
        dark = true,
        bg = Color(0xFF0F1114), surface = Color(0xFF1A1D21), surface2 = Color(0xFF282C32), border = Color(0xFF32373E),
        text = Color(0xFFF2F4F6), text2 = Color(0xFFB0B7C0), muted = Color(0xFF8A919B),
        accent = accent.color(true), onAccent = Ink,
        success = Color(0xFF45C287), warning = Color(0xFFE6AC36), danger = Color(0xFFF4727A), onDanger = Ink,
        productive = Color(0xFF38B4B9), personal = Color(0xFFE279B8), blue = Color(0xFF7BA4F5), purple = Color(0xFFAB93F2),
        orange = Color(0xFFFF7D3B), scrim = Color.Black.copy(alpha = 0.6f),
    )
} else {
    Palette(
        dark = false,
        bg = Color(0xFFF5F6F8), surface = Color.White, surface2 = Color(0xFFEEF0F3), border = Color(0xFFE2E5EA),
        text = Ink, text2 = Color(0xFF545A63), muted = Color(0xFF868C95),
        accent = accent.color(false), onAccent = Color.White,
        success = Color(0xFF1E9E63), warning = Color(0xFFCF8A00), danger = Color(0xFFC71F29), onDanger = Color.White,
        productive = Color(0xFF087D82), personal = Color(0xFFBF3387), blue = Color(0xFF3A6ED8), purple = Color(0xFF7A58D6),
        orange = Color(0xFFE8590C), scrim = Ink.copy(alpha = 0.46f),
    )
}

private val LocalPalette = staticCompositionLocalOf { palette(Accent.EMBER, dark = false) }

internal val colors: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

@OptIn(ExperimentalTextApi::class)
private fun manrope(weight: FontWeight) =
    Font(R.font.manrope, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

internal val Manrope = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map(::manrope),
)

@Composable
internal fun ClockItTheme(look: Look, content: @Composable () -> Unit) {
    val dark = when (look.theme) {
        Theme.LIGHT -> false
        Theme.DARK -> true
        Theme.SYSTEM -> isSystemInDarkTheme()
    }
    val p = remember(look.accent, dark) { palette(look.accent, dark) }
    val scheme = remember(p) {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        base.copy(
            primary = p.accent, onPrimary = p.onAccent, secondary = p.accent, onSecondary = p.onAccent,
            background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text,
            surfaceVariant = p.surface2, onSurfaceVariant = p.text2, outline = p.muted, outlineVariant = p.border,
            error = p.danger, onError = p.onDanger,
        )
    }
    BarIcons(dark)
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalPalette provides p, content = content)
    }
}

/** The app's theme can differ from the phone's, so the icons in the status and navigation bar have to follow it. */
@Composable
private fun BarIcons(dark: Boolean) {
    val view = LocalView.current
    SideEffect {
        val window = view.context.activity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

internal val Normal = FontWeight.Normal
internal val Medium = FontWeight.Medium
internal val SemiBold = FontWeight.SemiBold
internal val Bold = FontWeight.Bold
internal val ExtraBold = FontWeight.ExtraBold

private val Leading = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

/** The line height the font asks for, as a multiple of its size. */
private const val OWN_LEADING = 1.366f

private fun lineHeight(size: Int, leading: Float?) = (size * (leading ?: OWN_LEADING)).roundToInt().sp

/**
 * Makes text exactly as tall as its lines. Compose keeps the first and last line as tall as the font asks for, which is up
 * to a unit more than in the design and adds up over a long page.
 */
private fun Modifier.wholeLines(lineHeight: TextUnit) = layout { measurable, constraints ->
    val text = measurable.measure(constraints)
    val line = lineHeight.toPx()
    val lines = (text.height / line).roundToInt()
    val height = (lines * line).roundToInt()
    if (lines == 0 || abs(text.height - height) > line / 4) layout(text.width, text.height) { text.place(0, 0) }
    else layout(text.width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) { text.place(0, (height - text.height) / 2) }
}

/** [leading] is the line height as a multiple of [size], rounded to whole units as the design does. Without it, the font's own is used. */
internal fun manropeStyle(
    size: Int,
    weight: FontWeight,
    color: Color,
    leading: Float? = null,
    align: TextAlign = TextAlign.Unspecified,
    tracking: TextUnit = TextUnit.Unspecified,
) = TextStyle(
    color = color, fontSize = size.sp, fontWeight = weight, fontFamily = Manrope, textAlign = align, letterSpacing = tracking,
    lineHeight = lineHeight(size, leading),
    lineHeightStyle = Leading,
)

@Composable
internal fun Txt(
    text: String,
    size: Int,
    weight: FontWeight = Medium,
    color: Color = colors.text,
    modifier: Modifier = Modifier,
    leading: Float? = null,
    align: TextAlign = TextAlign.Unspecified,
    tracking: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
) = BasicText(
    text, modifier.wholeLines(lineHeight(size, leading)), manropeStyle(size, weight, color, leading, align, tracking),
    overflow = TextOverflow.Ellipsis, softWrap = softWrap, maxLines = maxLines,
)

/** A title that screen readers can jump to. */
@Composable
internal fun Title(text: String, size: Int, modifier: Modifier = Modifier, weight: FontWeight = ExtraBold, align: TextAlign = TextAlign.Unspecified) =
    Txt(text, size, weight, modifier = modifier.semantics { heading() }, align = align)

/** Keeps text that has to fit a fixed shape, such as a day in a calendar, from growing out of it. */
@Composable
internal fun LimitFontScale(max: Float, content: @Composable () -> Unit) {
    val now = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(now.density, minOf(now.fontScale, max)), content = content)
}
