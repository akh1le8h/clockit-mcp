package dev.clockit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.clockit.core.Words
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val DEPLOY_URL =
    "https://deploy.workers.cloudflare.com/?url=https://github.com/akh1le8h/clockit-mcp/tree/main/server"

/** Pages of the connect flow, without tabs. */
@Composable
private fun ConnectPage(caption: String? = null, button: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Screen(bottom = 24.dp) {
        content()
        Box(Modifier.weight(1f))
        button()
        if (caption != null) Txt(caption, 13, Medium, colors.muted, Modifier.fillMaxWidth(), align = TextAlign.Center)
    }

/** What to do next, and below it the way past it. */
@Composable
private fun TwoButtons(@StringRes first: Int, onFirst: () -> Unit, @StringRes second: Int, onSecond: () -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(stringResource(first), onFirst, Modifier.fillMaxWidth())
        Button(stringResource(second), onSecond, Modifier.fillMaxWidth(), ButtonKind.SECONDARY)
    }

@Composable
internal fun WelcomeScreen(onNext: () -> Unit, onLook: () -> Unit) = ConnectPage(
    caption = stringResource(R.string.takes_5_minutes),
    button = { TwoButtons(R.string.get_started, onNext, R.string.look_around, onLook) },
) {
    Gap(24.dp)
    Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(colors.accent), contentAlignment = Alignment.Center) {
        Sym(R.drawable.ic_alarm, size = 38.dp, tint = colors.onAccent)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title(stringResource(R.string.app_name), 34)
        Txt(stringResource(R.string.welcome_text), 16, Normal, colors.text2, leading = 1.45f)
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Point(R.drawable.ic_server, stringResource(R.string.point_server), stringResource(R.string.point_server_text))
        Point(R.drawable.ic_phone, stringResource(R.string.point_phone), stringResource(R.string.point_phone_text))
        Point(R.drawable.ic_agent, stringResource(R.string.point_agent), stringResource(R.string.point_agent_text))
    }
}

/** An icon with two lines, and maybe a badge. */
@Composable
private fun Point(@DrawableRes icon: Int, title: String, text: String, trailing: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(vertical = 14.dp).semantics(mergeDescendants = true) { },
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconTile(icon, fill = colors.accentSoft, tint = colors.accent, iconSize = 22.dp)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Txt(title, 15, Bold)
        Txt(text, 13, Normal, colors.text2, leading = 1.4f)
        if (largeText()) trailing()
    }
    if (!largeText()) trailing()
}

@Composable
private fun StepBar(step: Int, onBack: () -> Unit) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    RingButton(R.drawable.ic_back, stringResource(R.string.back), iconSize = 22.dp, tint = colors.text, onClick = onBack)
    Txt(stringResource(R.string.step_of_3, step), 14, SemiBold, colors.text2, Modifier.weight(1f))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (1..3).forEach {
            Box(Modifier.size(22.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(if (it <= step) colors.accent else colors.border))
        }
    }
}

@Composable
private fun Intro(title: String, text: String, step: Int, onBack: () -> Unit, between: @Composable () -> Unit = {}) {
    StepBar(step, onBack)
    between()
    Title(title, 26)
    Txt(text, 15, Normal, colors.text2, leading = 1.45f)
}

@Composable
internal fun ServerScreen(onBack: () -> Unit, onDeploy: () -> Unit, onNext: () -> Unit) {
    var own by rememberSaveable { mutableStateOf(false) }
    ConnectPage(
        caption = if (own) null else stringResource(R.string.opens_browser),
        button = {
            if (own) Button(stringResource(R.string.continue_label), onNext, Modifier.fillMaxWidth())
            else Button(stringResource(R.string.deploy_to_cloudflare), { onDeploy(); onNext() }, Modifier.fillMaxWidth())
        },
    ) {
        Intro(stringResource(R.string.set_up_server), stringResource(R.string.set_up_server_text), 1, onBack)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Option(R.drawable.ic_cloud, stringResource(R.string.deploy_to_cloudflare), stringResource(R.string.free_plan), !own, { own = false }) {
                Badge(stringResource(R.string.recommended), colors.accent, Modifier.padding(top = 10.dp))
            }
            Option(R.drawable.ic_server, stringResource(R.string.have_server), stringResource(R.string.have_server_text), own, { own = true })
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surface2).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Sym(R.drawable.ic_qr, size = 20.dp)
            Txt(stringResource(R.string.setup_page_text), 13, Medium, colors.text2, Modifier.weight(1f), leading = 1.45f)
        }
    }
}

@Composable
private fun Option(@DrawableRes icon: Int, title: String, text: String, selected: Boolean, onClick: () -> Unit, extra: @Composable () -> Unit = {}) {
    val shape = RoundedCornerShape(18.dp)
    val line = if (selected) 1.5.dp else 1.dp
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(line, if (selected) colors.accent else colors.border, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(16.dp + line),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon, fill = if (selected) colors.accentSoft else colors.neutralSoft,
                tint = if (selected) colors.accent else colors.text2, iconSize = 22.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(title, 15, Bold)
                Txt(text, 13, Normal, colors.text2)
            }
        }
        extra()
    }
}

private const val CODE_LENGTH = 6

@Composable
internal fun PairScreen(
    clockIt: ClockIt,
    scanner: @Composable (onCode: (String) -> Unit, modifier: Modifier) -> Unit,
    onBack: () -> Unit,
    onPaired: () -> Unit,
) {
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var address by rememberSaveable { mutableStateOf(clockIt.connection.value.server ?: "https://") }
    var code by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<PairResult?>(null) }
    var foreign by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // The camera sees the same code many times a second
    var tried by remember { mutableStateOf("") }
    val ready = address.removePrefix("https://").isNotBlank() && code.length == CODE_LENGTH

    fun pair(address: String, code: String) {
        if (busy) return
        busy = true
        problem = null
        foreign = false
        focus.clearFocus()
        scope.launch {
            val result = clockIt.pair(address, code)
            busy = false
            if (result == PairResult.OK) onPaired() else problem = result
            if (result == PairResult.UNREACHABLE) {
                delay(5_000)
                tried = ""
            }
        }
    }

    ConnectPage(
        button = {
            Button(
                stringResource(if (busy) R.string.pairing else R.string.pair_phone),
                { pair(address.trim(), code) }, Modifier.fillMaxWidth(), enabled = ready && !busy,
            )
        },
    ) {
        Intro(stringResource(R.string.pair_this_phone), stringResource(R.string.pair_this_phone_text), 2, onBack)
        Scanner(
            allowed = permissions[Permission.CAMERA] == true,
            text = stringResource(
                when {
                    busy -> R.string.pairing
                    foreign -> R.string.not_a_clockit_code
                    else -> R.string.looking_for_code
                },
            ),
            onAllow = { clockIt.ask(Permission.CAMERA) },
        ) { modifier ->
            scanner({ text ->
                if (!text.startsWith("clockit://")) {
                    foreign = true
                } else if (!busy && text != tried) {
                    tried = text
                    pair(text, "")
                }
            }, modifier)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Line(Modifier.weight(1f))
            Txt(stringResource(R.string.or_enter_yourself), 13, Medium, colors.muted)
            Line(Modifier.weight(1f))
        }
        Field(stringResource(R.string.server_address)) {
            val label = stringResource(R.string.server_address)
            InputBox {
                BasicTextField(
                    address, { address = it.trimStart(); problem = null },
                    Modifier.weight(1f).semantics { contentDescription = label },
                    textStyle = manropeStyle(15, Medium, colors.text),
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
            }
        }
        Field(stringResource(R.string.pairing_code)) {
            CodeInput(code, { code = it; problem = null }) { if (ready) pair(address.trim(), code) }
        }
        problem?.let {
            Txt(it.text(), 14, SemiBold, colors.danger, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

@Composable
private fun PairResult.text(): String = stringResource(
    when (this) {
        PairResult.OK -> R.string.badge_paired
        PairResult.BAD_ADDRESS -> R.string.pair_bad_address
        PairResult.NOT_HTTPS -> R.string.pair_not_https
        PairResult.UNREACHABLE -> R.string.pair_unreachable
        PairResult.NOT_CLOCKIT -> R.string.pair_not_clockit
        PairResult.BAD_CODE -> R.string.pair_bad_code
        PairResult.LOCKED -> R.string.pair_locked
        PairResult.SERVER_TOO_NEW -> R.string.pair_too_new
    },
)

@Composable
private fun Field(label: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Txt(label, 13, SemiBold, colors.text2)
    content()
}

@Composable
private fun InputBox(end: Int = 16, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(colors.surface).border(1.dp, colors.border, shape)
            .padding(start = 17.dp, end = (end + 1).dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The dark box around the camera picture, with the corners to aim with. */
@Composable
private fun Scanner(allowed: Boolean, text: String, onAllow: () -> Unit, camera: @Composable (Modifier) -> Unit) = Box(
    Modifier.fillMaxWidth().height(190.dp).clip(CardShape).background(Color(0xFF16181B))
        .then(if (allowed) Modifier else Modifier.clickable(role = Role.Button, onClick = onAllow)),
    contentAlignment = Alignment.Center,
) {
    if (allowed) camera(Modifier.fillMaxSize())
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val corner = colors.accent
        Box(
            Modifier.size(136.dp).drawWithContent {
                drawContent()
                val long = 28.dp.toPx()
                val thick = 4.dp.toPx()
                val round = CornerRadius(2.dp.toPx())
                for (right in listOf(false, true)) for (low in listOf(false, true)) {
                    drawRoundRect(corner, Offset(if (right) size.width - long else 0f, if (low) size.height - thick else 0f), Size(long, thick), round)
                    drawRoundRect(corner, Offset(if (right) size.width - thick else 0f, if (low) size.height - long else 0f), Size(thick, long), round)
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (!allowed) Sym(R.drawable.ic_qr, size = 84.dp, tint = Color.White)
        }
        LimitFontScale(1.4f) {
            if (allowed) {
                Txt(text, 13, Medium, Color.White.copy(alpha = 0.8f), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1)
            } else {
                Txt(stringResource(R.string.allow_camera), 13, Bold, Color.White, maxLines = 1)
            }
        }
    }
}

/** Six boxes that are one text field. */
@Composable
private fun CodeInput(code: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val label = stringResource(R.string.pairing_code)
    BasicTextField(
        code,
        { text -> onChange(text.filter { it in '0'..'9' }.take(CODE_LENGTH)) },
        Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions { onDone() },
        decorationBox = {
            LimitFontScale(1.6f) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(CODE_LENGTH) { i ->
                        val shape = RoundedCornerShape(12.dp)
                        val next = focused && i == code.length
                        Box(
                            Modifier.weight(1f).height(54.dp).clip(shape).background(colors.surface)
                                .border(if (next) 2.dp else 1.dp, if (next) colors.accent else colors.border, shape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Txt(code.getOrNull(i)?.toString().orEmpty(), 20, Bold, maxLines = 1)
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun AgentScreen(clockIt: ClockIt, onBack: () -> Unit, onNext: () -> Unit) {
    val connection by clockIt.connection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val url = connection.server?.let { it.trimEnd('/') + "/mcp" }.orEmpty()
    var copied by rememberSaveable { mutableStateOf(false) }
    ConnectPage(
        button = {
            if (connection.agentConnected) Button(stringResource(R.string.added_it), onNext, Modifier.fillMaxWidth())
            else TwoButtons(R.string.added_it, onNext, R.string.do_later, onNext)
        },
    ) {
        Intro(
            stringResource(R.string.connect_agent), stringResource(R.string.connect_agent_text), 3, onBack,
            between = {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.successSoft).padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Sym(R.drawable.ic_check, size = 20.dp, tint = colors.success)
                    Txt(stringResource(R.string.paired_with, connection.server.orEmpty().host()), 13, SemiBold, modifier = Modifier.weight(1f))
                }
            },
        )
        Field(stringResource(R.string.connector_url)) {
            InputBox(end = 8) {
                Txt(url, 15, Medium, modifier = Modifier.weight(1f), maxLines = 1)
                val state = if (copied) stringResource(R.string.copied) else ""
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.accentSoft)
                        .clickable(role = Role.Button) {
                            context.copy(url)
                            copied = true
                        }
                        .semantics { stateDescription = state },
                    contentAlignment = Alignment.Center,
                ) {
                    Sym(
                        if (copied) R.drawable.ic_check else R.drawable.ic_copy, size = 18.dp, tint = colors.accent,
                        description = stringResource(R.string.copy_url),
                    )
                }
            }
        }
        Panel(line = colors.border, shape = RoundedCornerShape(18.dp), gap = 14.dp) {
            listOf(R.string.agent_step_1, R.string.agent_step_2, R.string.agent_step_3).forEachIndexed { i, step ->
                Row(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(26.dp).clip(CircleShape).background(colors.accentSoft), contentAlignment = Alignment.Center) {
                        LimitFontScale(1.3f) { Txt("${i + 1}", 13, ExtraBold, colors.accent) }
                    }
                    Txt(stringResource(step), 14, Medium, modifier = Modifier.weight(1f), leading = 1.4f)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(if (connection.agentConnected) colors.success else colors.warning)
            Txt(stringResource(if (connection.agentConnected) R.string.agent_connected else R.string.waiting_for_agent_to_connect), 13, Medium, colors.text2)
        }
    }
}

private fun Context.copy(text: String) =
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ClockIt", text))

/** What each permission is for, in the order of the last step. Not [allowance]: something else that is only named when it's in the way. */
internal enum class Ask(val permission: Permission, val title: Int, val text: Int, val allowance: Boolean = true) {
    ALARM_VOLUME(Permission.ALARM_VOLUME, R.string.alarm_volume_off, R.string.alarm_volume_off_text, allowance = false),
    DO_NOT_DISTURB(Permission.DO_NOT_DISTURB, R.string.do_not_disturb, R.string.do_not_disturb_text, allowance = false),
    NOTIFICATIONS(Permission.NOTIFICATIONS, R.string.allow_notifications, R.string.allow_notifications_text),
    FULL_SCREEN(Permission.FULL_SCREEN, R.string.allow_full_screen, R.string.allow_full_screen_text),
    EXACT_ALARMS(Permission.EXACT_ALARMS, R.string.allow_exact_alarms, R.string.allow_exact_alarms_text),
    USAGE(Permission.USAGE, R.string.allow_usage, R.string.allow_usage_text),
    CALENDAR(Permission.CALENDAR, R.string.allow_calendar, R.string.allow_calendar_text),
    OVERLAY(Permission.OVERLAY, R.string.need_overlay, R.string.need_overlay_text, allowance = false),
}

@Composable
internal fun AskRow(ask: Ask, granted: Boolean, onAsk: () -> Unit) {
    val state = stringResource(if (granted) R.string.allowed else R.string.not_allowed)
    ListRow(
        if (granted) R.drawable.ic_check else R.drawable.ic_warning,
        stringResource(ask.title), stringResource(ask.text),
        Modifier.clickable(enabled = !granted, role = Role.Button, onClick = onAsk).semantics { if (ask.allowance) stateDescription = state },
        tileFill = if (granted) colors.successSoft else colors.warningSoft,
        tileTint = if (granted) colors.success else colors.warning,
    ) {
        if (!granted) Chevron()
    }
}

@Composable
internal fun DoneScreen(clockIt: ClockIt, onHome: () -> Unit) {
    val connection by clockIt.connection.collectAsStateWithLifecycle()
    val permissions by clockIt.permissions.collectAsStateWithLifecycle()
    val now by clockIt.now.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { clockIt.refresh() }
    Screen(bottom = 24.dp) {
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(76.dp).clip(CircleShape).background(colors.successSoft), contentAlignment = Alignment.Center) {
                Sym(R.drawable.ic_check, size = 38.dp, tint = colors.success)
            }
            Title(stringResource(R.string.all_set), 26, align = TextAlign.Center)
            Txt(stringResource(R.string.all_set_text), 15, Normal, colors.text2, Modifier.fillMaxWidth(), leading = 1.45f, align = TextAlign.Center)
        }
        Panel(line = colors.border, padding = 0.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                val online = connection.state == Connection.State.CONNECTED
                Point(R.drawable.ic_server, stringResource(R.string.server), connection.server.orEmpty().host()) {
                    if (online) Badge(stringResource(R.string.badge_online), colors.success) else Badge(stringResource(R.string.badge_offline), colors.warning)
                }
                Line()
                Point(R.drawable.ic_phone, stringResource(R.string.this_phone), stringResource(R.string.paired_just_now)) {
                    Badge(stringResource(R.string.badge_paired), colors.success)
                }
                Line()
                val seen = connection.agentLastSeen
                Point(
                    R.drawable.ic_agent, stringResource(R.string.agent),
                    if (seen != null) stringResource(R.string.last_seen, Words.ago(seen, now, zone())) else stringResource(R.string.agent_not_seen),
                ) {
                    if (connection.agentConnected) Badge(stringResource(R.string.badge_connected), colors.success)
                    else Badge(stringResource(R.string.badge_waiting), colors.text2)
                }
            }
        }
        Title(stringResource(R.string.phone_permissions), 15, weight = Bold)
        RowsPanel(Ask.entries.filter { it.allowance }) { ask -> AskRow(ask, permissions[ask.permission] == true) { clockIt.ask(ask.permission) } }
        Button(stringResource(R.string.go_to_home), onHome, Modifier.fillMaxWidth())
    }
}
