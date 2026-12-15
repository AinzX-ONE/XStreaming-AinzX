package com.xstreaming.stream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.requestFocusSafely
import com.xstreaming.core.ui.sliderKeys
import com.xstreaming.core.ui.tvFocusRing
import com.xstreaming.stream.StreamSettingId
import com.xstreaming.stream.StreamSettingRow

internal data class RailState(
    val connected: Boolean,
    val isGfn: Boolean,
    val inputMode: StreamInputMode,
    val keyboardOpen: Boolean = false,
    val mouseSensitivity: Float,
    val vibration: Boolean,
    val showMic: Boolean,
    val micOn: Boolean,
    val volume: Float,
    val showPerf: Boolean,
    val coverAvailable: Boolean = false,
    val coverOn: Boolean = false,
    val screenPosition: ScreenPosition,
    val fsr: Boolean,
    val tab: RailTab = RailTab.INPUT,
    val streamSettings: List<StreamSettingRow> = emptyList(),
    val streamSettingsCustom: Boolean = false,
)

internal enum class RailTab { INPUT, AUDIO, DISPLAY }

internal enum class RailItem {
    INPUT_MODE, EDIT_PAD, MOUSE_SENSITIVITY, VIBRATION, KEYBOARD,
    MIC, VOLUME,
    SCREEN_POSITION, FSR, PERF_STATS, COVER_CONTROLS, STREAM_SETTINGS,
}

internal fun railItems(state: RailState, tab: RailTab): List<RailItem> = when (tab) {
    RailTab.INPUT -> buildList {
        add(RailItem.INPUT_MODE)
        if (state.inputMode == StreamInputMode.GAMEPAD) add(RailItem.EDIT_PAD)
        if (state.isGfn && state.inputMode == StreamInputMode.MOUSE) add(RailItem.MOUSE_SENSITIVITY)
        add(RailItem.VIBRATION)
        if (state.isGfn && state.inputMode == StreamInputMode.TOUCH) add(RailItem.KEYBOARD)
    }
    RailTab.AUDIO -> buildList {
        if (state.showMic) add(RailItem.MIC)
        add(RailItem.VOLUME)
    }
    RailTab.DISPLAY -> buildList {
        add(RailItem.SCREEN_POSITION)
        add(RailItem.FSR)
        add(RailItem.PERF_STATS)
        if (state.coverAvailable) add(RailItem.COVER_CONTROLS)
        if (state.streamSettings.isNotEmpty()) add(RailItem.STREAM_SETTINGS)
    }
}

internal fun visibleRailTabs(state: RailState): List<RailTab> =
    if (!state.connected) emptyList() else RailTab.values().filter { railItems(state, it).isNotEmpty() }

internal interface RailActions {
    fun close()
    fun setInputMode(mode: StreamInputMode)
    fun editVirtualGamepad()
    fun resetVirtualGamepad() = Unit
    fun setMouseSensitivity(value: Float)
    fun setKeyboard(open: Boolean) = Unit
    fun setVibration(enabled: Boolean)
    fun setMic(enabled: Boolean)
    fun setVolume(value: Float)
    fun setShowPerf(enabled: Boolean)
    fun setCoverControls(enabled: Boolean)
    fun setScreenPosition(position: ScreenPosition)
    fun setFsr(enabled: Boolean)
    fun cycleStreamSetting(id: StreamSettingId) = Unit
    fun resetStreamSettings() = Unit
    fun selectTab(tab: RailTab) = Unit
    fun pressNexus()
    fun disconnect()
}

private val ButtonShape = RoundedCornerShape(9.dp)
private val SegmentShape = RoundedCornerShape(7.dp)
private val CloseShape = RoundedCornerShape(8.dp)
private val TabShape = RoundedCornerShape(6.dp)

@Composable
internal fun StreamControlRail(state: RailState, actions: RailActions, autoFocus: Boolean) {
    val accent = if (state.isGfn) Palette.Provider.gfn else Palette.Provider.xbox
    var selected by remember { mutableStateOf(state.tab) }
    val tabs = visibleRailTabs(state)
    val tab = if (selected in tabs) selected else tabs.firstOrNull()
    val firstFocus = remember { FocusRequester() }
    val tabFocus = remember { RailTab.values().associateWith { FocusRequester() } }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(Palette.scrim.copy(alpha = 0.45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.close() },
        )
        Row(
            Modifier.align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(RAIL_WIDTH_DP.dp)
                .background(Palette.scrim.copy(alpha = 0.92f)),
        ) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(Palette.text.copy(alpha = 0.14f)))
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 14.dp)) {
                if (tab != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        tabs.forEach { t ->
                            RailTabButton(
                                tab = t,
                                selected = t == tab,
                                accent = accent,
                                focusRequester = tabFocus.getValue(t),
                                down = firstFocus,
                                onSelect = {
                                    if (selected != t) {
                                        selected = t
                                        actions.selectTab(t)
                                    }
                                },
                            )
                        }
                        CloseButton(actions::close, down = firstFocus)
                    }
                    Spacer(Modifier.height(10.dp))
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TabItems(state, actions, accent, tab, firstFocus, up = tabFocus.getValue(tab))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FooterButton(RailIcons.Nexus, stringResource(R.string.stream_press_nexus), accent, danger = false) { actions.pressNexus() }
                        FooterButton(RailIcons.Power, stringResource(R.string.stream_disconnect), accent, danger = true) { actions.disconnect() }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { CloseButton(actions::close, down = null) }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                        RailGroup(null) {
                            RailButton(
                                RailIcons.Power,
                                stringResource(R.string.stream_disconnect),
                                accent = accent,
                                danger = true,
                                modifier = Modifier.focusRequester(firstFocus),
                            ) { actions.disconnect() }
                        }
                    }
                }
            }
        }
        LaunchedEffect(state.connected, autoFocus) {
            if (autoFocus) firstFocus.requestFocusSafely("rail-first")
        }
    }
}

private fun Modifier.railFirst(first: FocusRequester, up: FocusRequester): Modifier =
    focusRequester(first).focusProperties { this.up = up }

@Composable
private fun ColumnScope.TabItems(
    state: RailState,
    actions: RailActions,
    accent: Color,
    tab: RailTab,
    first: FocusRequester,
    up: FocusRequester,
) {
    railItems(state, tab).forEachIndexed { index, item ->
        val lead = if (index == 0) Modifier.railFirst(first, up) else Modifier
        when (item) {
            RailItem.INPUT_MODE -> {
                val modes = buildList {
                    add(Segment(RailIcons.InputOff, stringResource(R.string.stream_input_off), state.inputMode == StreamInputMode.OFF) {
                        actions.setInputMode(StreamInputMode.OFF)
                    })
                    add(Segment(RailIcons.Gamepad, stringResource(R.string.stream_input_gamepad), state.inputMode == StreamInputMode.GAMEPAD) {
                        actions.setInputMode(StreamInputMode.GAMEPAD)
                    })
                    if (state.isGfn) {
                        add(Segment(RailIcons.Mouse, stringResource(R.string.stream_input_mouse), state.inputMode == StreamInputMode.MOUSE) {
                            actions.setInputMode(StreamInputMode.MOUSE)
                        })
                    }
                    add(Segment(RailIcons.Touch, stringResource(R.string.stream_input_touch), state.inputMode == StreamInputMode.TOUCH) {
                        actions.setInputMode(StreamInputMode.TOUCH)
                    })
                }
                SegmentRow(modes, accent, lead)
            }
            RailItem.EDIT_PAD -> RailGroup(null) {
                RailButton(RailIcons.Edit, stringResource(R.string.stream_edit_gamepad), accent = accent, modifier = lead) {
                    actions.editVirtualGamepad()
                }
                RailButton(RailIcons.Gamepad, "Reset Layout (GFN)", accent = accent) {
                    actions.resetVirtualGamepad()
                }
            }
            RailItem.MOUSE_SENSITIVITY -> RailSlider(
                label = stringResource(R.string.stream_mouse_sensitivity),
                value = state.mouseSensitivity,
                range = 0.5f..3f,
                steps = 24,
                display = String.format(java.util.Locale.ROOT, "%.1fx", state.mouseSensitivity),
                accent = accent,
                modifier = lead,
                onChange = actions::setMouseSensitivity,
            )
            RailItem.VIBRATION -> RailButton(
                if (state.vibration) RailIcons.Vibration else RailIcons.VibrationOff,
                stringResource(R.string.stream_vibration),
                active = state.vibration,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setVibration(!state.vibration) }
            RailItem.KEYBOARD -> RailButton(
                RailIcons.Keyboard,
                stringResource(R.string.stream_keyboard),
                active = state.keyboardOpen,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setKeyboard(!state.keyboardOpen) }
            RailItem.MIC -> RailButton(
                if (state.micOn) RailIcons.Mic else RailIcons.MicOff,
                stringResource(R.string.stream_microphone),
                active = state.micOn,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setMic(!state.micOn) }
            RailItem.VOLUME -> RailSlider(
                label = stringResource(R.string.stream_volume),
                value = state.volume,
                range = 0f..1f,
                steps = 9,
                display = "${(state.volume * 100).toInt()}%",
                accent = accent,
                icon = RailIcons.Volume,
                modifier = lead,
                onChange = actions::setVolume,
            )
            RailItem.SCREEN_POSITION -> RailGroup(stringResource(R.string.stream_screen_position)) {
                val positions = ScreenPosition.values().map { position ->
                    val label = when (position) {
                        ScreenPosition.TOP -> stringResource(R.string.stream_position_top)
                        ScreenPosition.CENTER -> stringResource(R.string.stream_position_center)
                        ScreenPosition.BOTTOM -> stringResource(R.string.stream_position_bottom)
                        ScreenPosition.RATIO_21_9 -> "21:9"
                    }
                    Segment(
                        railPositionIcon(position),
                        label,
                        state.screenPosition == position,
                    ) { actions.setScreenPosition(position) }
                }
                SegmentRow(positions, accent, lead)
            }
            RailItem.FSR -> RailButton(
                RailIcons.AutoFix,
                stringResource(R.string.stream_fsr),
                active = state.fsr,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setFsr(!state.fsr) }
            RailItem.PERF_STATS -> RailButton(
                RailIcons.Chart,
                stringResource(R.string.stream_perf_stats),
                active = state.showPerf,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setShowPerf(!state.showPerf) }
            RailItem.COVER_CONTROLS -> RailButton(
                RailIcons.Image,
                stringResource(R.string.stream_cover_controls),
                active = state.coverOn,
                toggle = true,
                accent = accent,
                modifier = lead,
            ) { actions.setCoverControls(!state.coverOn) }
            RailItem.STREAM_SETTINGS -> RailGroup(stringResource(R.string.stream_settings_group)) {
                state.streamSettings.forEachIndexed { i, row ->
                    RailButton(
                        RailIcons.Chart,
                        "${stringResource(streamSettingName(row.id))}: ${row.valueLabel}",
                        accent = accent,
                        modifier = if (i == 0) lead else Modifier,
                    ) { actions.cycleStreamSetting(row.id) }
                }
                Text(
                    stringResource(R.string.stream_settings_next_launch),
                    color = Palette.textDim,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                if (state.streamSettingsCustom) {
                    RailButton(RailIcons.Edit, stringResource(R.string.stream_settings_reset), accent = accent) {
                        actions.resetStreamSettings()
                    }
                }
            }
        }
    }
}

private fun streamSettingName(id: StreamSettingId): Int = when (id) {
    StreamSettingId.GFN_RESOLUTION, StreamSettingId.XCLOUD_RESOLUTION -> R.string.stream_setting_resolution
    StreamSettingId.GFN_FPS -> R.string.stream_setting_fps
    StreamSettingId.GFN_BITRATE -> R.string.stream_setting_bitrate
    StreamSettingId.GFN_CODEC, StreamSettingId.XCLOUD_CODEC -> R.string.stream_setting_codec
}

private fun railTabIcon(tab: RailTab): ImageVector = when (tab) {
    RailTab.INPUT -> RailIcons.Gamepad
    RailTab.AUDIO -> RailIcons.Volume
    RailTab.DISPLAY -> RailIcons.Chart
}

@Composable
private fun railTabLabel(tab: RailTab): String = stringResource(
    when (tab) {
        RailTab.INPUT -> R.string.stream_group_input
        RailTab.AUDIO -> R.string.stream_group_audio
        RailTab.DISPLAY -> R.string.stream_group_display
    },
)

@Composable
private fun RowScope.RailTabButton(
    tab: RailTab,
    selected: Boolean,
    accent: Color,
    focusRequester: FocusRequester,
    down: FocusRequester,
    onSelect: () -> Unit,
) {
    val tint = if (selected) accent else Palette.textSoft
    Column(
        Modifier.weight(1f)
            .focusRequester(focusRequester)
            .focusProperties { this.down = down }
            .onFocusChanged { if (it.isFocused) onSelect() }
            .tvFocusRing(TabShape)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab, onClick = onSelect)
            .padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(railTabIcon(tab), null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            railTabLabel(tab),
            color = tint,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier.padding(top = 3.dp)
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) accent else Color.Transparent),
        )
    }
}

@Composable
private fun RowScope.FooterButton(icon: ImageVector, label: String, accent: Color, danger: Boolean, onClick: () -> Unit) {
    val tint = if (danger) Palette.danger else accent
    Column(
        Modifier.weight(1f)
            .tvFocusRing(ButtonShape)
            .background(Palette.white.copy(alpha = 0.04f), ButtonShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            label,
            color = if (danger) Palette.danger else Palette.text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val Widescreen21x9Icon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Widescreen21x9",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(2f, 7f)
            horizontalLineTo(22f)
            verticalLineTo(17f)
            horizontalLineTo(2f)
            close()
            moveTo(4f, 9f)
            verticalLineTo(15f)
            horizontalLineTo(20f)
            verticalLineTo(9f)
            close()
        }
    }.build()
}

internal fun railPositionIcon(position: ScreenPosition): ImageVector = when (position) {
    ScreenPosition.TOP -> RailIcons.AlignTop
    ScreenPosition.CENTER -> RailIcons.AlignCenter
    ScreenPosition.BOTTOM -> RailIcons.AlignBottom
    ScreenPosition.RATIO_21_9 -> Widescreen21x9Icon
}

private class Segment(val icon: ImageVector, val label: String, val active: Boolean, val onClick: () -> Unit)

@Composable
private fun RailGroup(title: String?, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title != null) {
            Text(
                title.uppercase(),
                color = Palette.textDim,
                fontSize = 9.sp,
                letterSpacing = 0.6.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        content()
    }
}

@Composable
private fun CloseButton(onClose: () -> Unit, down: FocusRequester?) {
    Box(
        Modifier.size(26.dp)
            .then(if (down != null) Modifier.focusProperties { this.down = down } else Modifier)
            .tvFocusRing(CloseShape)
            .background(Palette.white.copy(alpha = 0.06f), CloseShape)
            .clickable(role = Role.Button, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Icon(RailIcons.Close, stringResource(R.string.library_close), tint = Palette.textSoft, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun SegmentRow(options: List<Segment>, accent: Color, firstModifier: Modifier) {
    Row(
        Modifier.fillMaxWidth()
            .background(Palette.black.copy(alpha = 0.3f), RoundedCornerShape(9.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, option ->
            val focusModifier = if (index == 0) firstModifier else Modifier
            Box(
                Modifier.weight(1f)
                    .height(34.dp)
                    .then(focusModifier)
                    .tvFocusRing(SegmentShape)
                    .background(if (option.active) accent else Color.Transparent, SegmentShape)
                    .semantics { selected = option.active }
                    .clickable(role = Role.RadioButton, onClick = option.onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    option.icon,
                    option.label,
                    tint = if (option.active) Palette.onAccent else Palette.textSoft,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun RailButton(
    icon: ImageVector,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    danger: Boolean = false,
    toggle: Boolean = false,
    onClick: () -> Unit,
) {
    val iconColor = when {
        danger -> Palette.danger
        active -> accent
        else -> Palette.textSoft
    }
    Row(
        modifier.fillMaxWidth()
            .tvFocusRing(ButtonShape)
            .background(Palette.white.copy(alpha = if (active && !danger) 0.07f else 0.03f), ButtonShape)
            .then(
                if (toggle) {
                    Modifier.toggleable(value = active, role = Role.Switch, onValueChange = { onClick() })
                } else {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                },
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, tint = iconColor, modifier = Modifier.size(18.dp))
        Text(
            label,
            color = if (danger) Palette.danger else Palette.text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RailSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    display: String,
    accent: Color,
    onChange: (Float) -> Unit,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    var local by remember { mutableStateOf(value) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value) { if (!dragging) local = value }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Icon(icon, null, tint = Palette.textSoft, modifier = Modifier.size(14.dp))
            Text(label, color = Palette.textSoft, fontSize = 9.5.sp, modifier = Modifier.weight(1f))
            Text(display, color = Palette.textSoft, fontSize = 9.5.sp)
        }
        Slider(
            value = local,
            onValueChange = {
                dragging = true
                local = it
            },
            onValueChangeFinished = {
                dragging = false
                onChange(local)
            },
            valueRange = range,
            steps = steps,
            modifier = modifier.height(28.dp).fillMaxWidth()
                .sliderKeys { direction ->
                    val stepSize = (range.endInclusive - range.start) / (steps + 1)
                    local = (local + direction * stepSize).coerceIn(range.start, range.endInclusive)
                    onChange(local)
                }
                .tvFocusRing(SegmentShape),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Palette.white.copy(alpha = 0.14f),
            ),
        )
    }
}

private const val RAIL_WIDTH_DP = 200
