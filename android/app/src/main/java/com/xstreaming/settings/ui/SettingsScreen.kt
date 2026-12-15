package com.xstreaming.settings.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tencent.mmkv.MMKV
import com.xstreaming.R
import com.xstreaming.core.ui.PadSkin
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.SessionTimePosition
import com.xstreaming.core.ui.UiMode
import com.xstreaming.settings.GfnPlaytimeState
import com.xstreaming.settings.GfnServerInfo
import com.xstreaming.settings.Settings
import com.xstreaming.settings.XboxPlaytimeState
import com.xstreaming.settings.ensureMmkvInitialized
import com.xstreaming.settings.getGfnAccountStatus
import com.xstreaming.settings.getSettings
import com.xstreaming.settings.getSystemLocale
import com.xstreaming.settings.getXboxAccountStatus
import com.xstreaming.settings.loadGfnPlaytime
import com.xstreaming.settings.loadGfnServers
import com.xstreaming.settings.loadXboxPlaytime
import com.xstreaming.settings.resetSettings
import com.xstreaming.settings.saveSettings
import com.xstreaming.stream.ui.video.StreamVideoView
import kotlinx.coroutines.launch

enum class SettingsLane { COMMON, XBOX, GFN }

private const val GFN_BITRATE_MAX = 150

private val LaneAccent = Palette.accent
internal val XboxAccent = Palette.Provider.xbox
private val GfnAccent = Palette.Provider.gfn

@Composable
fun SettingsScreen(
    initialLane: SettingsLane = SettingsLane.COMMON,
    onBack: () -> Unit,
    onDebugLogs: () -> Unit,
    onResyncGfnLibrary: () -> Unit,
    onLocaleChanged: ((String) -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    headerExtra: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var settings by remember { mutableStateOf(getSettings(context)) }
    var lane by remember { mutableStateOf(initialLane) }

    fun update(transform: (Settings) -> Settings) {
        val next = transform(settings)
        settings = next
        saveSettings(context, next)
    }

    val lanes = listOf(
        SettingsLane.COMMON to stringResource(R.string.SettingsLaneCommon),
        SettingsLane.XBOX to stringResource(R.string.SettingsLaneXbox),
        SettingsLane.GFN to stringResource(R.string.SettingsLaneGfn),
    )

    Scaffold(
        topBar = {
            SettingsHeader(
                title = stringResource(R.string.Settings),
                onBack = onBack,
                lanes = lanes,
                selectedLane = lane,
                onSelectLane = { next ->
                    lane = next
                    scope.launch { listState.scrollToItem(0) }
                },
                accent = LaneAccent,
                extra = headerExtra,
            )
        },
        bottomBar = { bottomBar?.invoke() },
        containerColor = Palette.background,
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (lane) {
                SettingsLane.COMMON -> commonLane(
                    settings = settings,
                    update = ::update,
                    onReset = {
                        resetSettings(context)
                        settings = getSettings(context)
                        onLocaleChanged?.invoke(settings.locale)
                    },
                    onDebugLogs = onDebugLogs,
                    onLocaleChanged = onLocaleChanged,
                )
                SettingsLane.XBOX -> xboxLane(settings = settings, update = ::update)
                SettingsLane.GFN -> gfnLane(
                    settings = settings,
                    update = ::update,
                    onResyncGfnLibrary = onResyncGfnLibrary,
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private fun LazyListScope.laneCard(
    accent: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    item {
        SettingsCard(accent = accent, content = content)
    }
}

private fun LazyListScope.commonLane(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    onReset: () -> Unit,
    onDebugLogs: () -> Unit,
    onLocaleChanged: ((String) -> Unit)?,
) {
    item { SectionLabel(stringResource(R.string.SectionApp)) }
    laneCard(LaneAccent) {
        val context = LocalContext.current
        val languages = listOf(
            SettingOption("system", stringResource(R.string.LanguageFollowSystem)),
            SettingOption("en", "English"),
            SettingOption("zh", "简体中文"),
            SettingOption("zht", "繁體中文"),
            SettingOption("de", "Deutsch"),
            SettingOption("es", "Español"),
            SettingOption("pt", "Português"),
            SettingOption("ko", "한국어"),
            SettingOption("ja", "日本語"),
            SettingOption("hi", "हिन्दी"),
        )
        ChoiceRow(
            title = stringResource(R.string.Language),
            options = languages,
            value = if (settings.localeFollowSystem) "system" else settings.locale,
            onChange = { chosen ->
                val follow = chosen == "system"
                val nextLocale = if (follow) getSystemLocale() else chosen
                update { it.copy(localeFollowSystem = follow, locale = nextLocale) }
                onLocaleChanged?.invoke(nextLocale)
            },
            accent = LaneAccent,
        )
        val uiModes = listOf(
            SettingOption(UiMode.AUTO, stringResource(R.string.UiModeAuto)),
            SettingOption(UiMode.PHONE, stringResource(R.string.UiModePhone)),
            SettingOption(UiMode.TV, stringResource(R.string.UiModeTv)),
        )
        ChoiceRow(
            title = stringResource(R.string.UiModeTitle),
            description = stringResource(R.string.UiModeDesc),
            options = uiModes,
            value = UiMode.normalize(settings.uiMode),
            onChange = { chosen ->
                update { it.copy(uiMode = chosen) }
                restartAppDelayed(context)
            },
            accent = LaneAccent,
        )
        val trailerPolicies = listOf(
            SettingOption("off", stringResource(R.string.TrailerAutoplayOff)),
            SettingOption("wifi", stringResource(R.string.TrailerAutoplayWifi)),
            SettingOption("always", stringResource(R.string.TrailerAutoplayAlways)),
        )
        ChoiceRow(
            title = stringResource(R.string.TrailerAutoplayTitle),
            description = stringResource(R.string.TrailerAutoplayDesc),
            options = trailerPolicies,
            value = settings.trailerAutoplay,
            onChange = { chosen -> update { it.copy(trailerAutoplay = chosen) } },
            accent = LaneAccent,
        )
        val sessionTimePositions = listOf(
            SettingOption(SessionTimePosition.OFF, stringResource(R.string.SessionTimeOff)),
            SettingOption(SessionTimePosition.TOP_END, stringResource(R.string.SessionTimeTopEnd)),
            SettingOption(SessionTimePosition.BOTTOM_END, stringResource(R.string.SessionTimeBottomEnd)),
            SettingOption(SessionTimePosition.TOP_START, stringResource(R.string.SessionTimeTopStart)),
            SettingOption(SessionTimePosition.BOTTOM_START, stringResource(R.string.SessionTimeBottomStart)),
        )
        ChoiceRow(
            title = stringResource(R.string.ShowSessionTimeTitle),
            description = stringResource(R.string.ShowSessionTimeDesc),
            options = sessionTimePositions,
            value = SessionTimePosition.resolve(settings.sessionTimePosition),
            onChange = { chosen -> update { it.copy(sessionTimePosition = chosen) } },
            accent = LaneAccent,
        )
        val padSkins = listOf(
            SettingOption(PadSkin.STANDARD.key, stringResource(R.string.PadSkinStandard)),
            SettingOption(PadSkin.DARK_METAL.key, stringResource(R.string.PadSkinDarkMetal)),
            SettingOption(PadSkin.LINE.key, stringResource(R.string.PadSkinLine)),
            SettingOption(PadSkin.KEYCAP.key, stringResource(R.string.PadSkinKeycap)),
        )
        ChoiceRow(
            title = stringResource(R.string.PadSkinTitle),
            description = stringResource(R.string.PadSkinDesc),
            options = padSkins,
            value = PadSkin.fromKey(settings.padSkin).key,
            onChange = { chosen -> update { it.copy(padSkin = chosen) } },
            accent = LaneAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionVideo)) }
    laneCard(LaneAccent) {
        ToggleRow(
            title = stringResource(R.string.NativeLowLatencyDecoderTitle),
            description = stringResource(R.string.NativeLowLatencyDecoderDesc),
            checked = settings.nativeLowLatencyDecoder,
            onCheckedChange = { v -> update { it.copy(nativeLowLatencyDecoder = v) } },
            accent = LaneAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionController)) }
    laneCard(LaneAccent) {
        val pollingRates = listOf(
            SettingOption(250.0, stringResource(R.string.PollingRate250Hz)),
            SettingOption(125.0, stringResource(R.string.PollingRate125Hz)),
            SettingOption(62.5, stringResource(R.string.PollingRate62Hz)),
            SettingOption(31.25, stringResource(R.string.PollingRate31Hz)),
            SettingOption(16.0, stringResource(R.string.PollingRate16Hz)),
        )
        ChoiceRow(
            title = stringResource(R.string.GamepadPollingRateTitle),
            description = stringResource(R.string.GamepadPollingRateDesc),
            options = pollingRates,
            value = settings.pollingRate,
            onChange = { v -> update { it.copy(pollingRate = v) } },
            accent = LaneAccent,
        )
        SliderRow(
            title = stringResource(R.string.DeadZone),
            description = stringResource(R.string.DeadZoneDesc),
            value = settings.deadZone.toFloat(),
            range = 0.05f..0.5f,
            steps = 8,
            displayValue = String.format("%.2f", settings.deadZone),
            onValueChange = { v -> update { it.copy(deadZone = v.toDouble()) } },
            accent = LaneAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionSession)) }
    laneCard(LaneAccent) {
        val idleOptions = listOf(
            SettingOption(0.0, stringResource(R.string.AntiIdleOff)),
            SettingOption(15.0, stringResource(R.string.AntiIdle15m)),
            SettingOption(30.0, stringResource(R.string.AntiIdle30m)),
            SettingOption(60.0, stringResource(R.string.AntiIdle60m)),
            SettingOption(120.0, stringResource(R.string.AntiIdle120m)),
        )
        ChoiceRow(
            title = stringResource(R.string.AntiIdleTitle),
            description = stringResource(R.string.AntiIdleDesc),
            options = idleOptions,
            value = settings.antiIdleMaxMinutes,
            onChange = { v -> update { it.copy(antiIdleMaxMinutes = v) } },
            accent = LaneAccent,
        )
        ToggleRow(
            title = stringResource(R.string.BackgroundMuteTitle),
            description = stringResource(R.string.BackgroundMuteDesc),
            checked = settings.backgroundMute,
            onCheckedChange = { v -> update { it.copy(backgroundMute = v) } },
            accent = LaneAccent,
        )
        ToggleRow(
            title = stringResource(R.string.StereoAudioTitle),
            description = stringResource(R.string.StereoAudioDesc),
            checked = settings.stereoAudio,
            onCheckedChange = { v -> update { it.copy(stereoAudio = v) } },
            accent = LaneAccent,
        )
        ToggleRow(
            title = stringResource(R.string.EnableIPv6),
            description = stringResource(R.string.EnableIPv6Desc),
            checked = settings.ipv6,
            onCheckedChange = { v -> update { it.copy(ipv6 = v) } },
            accent = LaneAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionDiagnostics)) }
    laneCard(LaneAccent) {
        ActionRow(
            title = stringResource(R.string.DebugLogsTitle),
            description = stringResource(R.string.DebugLogsDesc),
            onClick = onDebugLogs,
        )
        ResetSettingsRow(onConfirmReset = onReset)
    }
}

private fun LazyListScope.xboxLane(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
) {
    item {
        val context = LocalContext.current
        var xboxStatus by remember { mutableStateOf(getXboxAccountStatus(context)) }
        var xboxPlaytime by remember { mutableStateOf<XboxPlaytimeState>(XboxPlaytimeState.Loading) }
        LaunchedEffect(xboxStatus.signedIn) {
            if (!xboxStatus.signedIn) {
                xboxPlaytime = XboxPlaytimeState.Loading
                return@LaunchedEffect
            }
            xboxPlaytime = XboxPlaytimeState.Loading
            xboxPlaytime = loadXboxPlaytime(context)
        }
        SectionLabel(stringResource(R.string.SectionAccount))
        SettingsCard(accent = XboxAccent) {
            XboxAccountRow(status = xboxStatus, onStatusChanged = { xboxStatus = it })
            XboxProfilesSection(status = xboxStatus, onStatusChanged = { xboxStatus = it })
            if (xboxStatus.signedIn) {
                InfoRow(
                    title = stringResource(R.string.XboxPlaytimeTitle),
                    value = xboxPlaytimeText(xboxPlaytime),
                    accent = XboxAccent,
                )
            }
        }
    }

    item { SectionLabel(stringResource(R.string.SectionVideo)) }
    laneCard(XboxAccent) {
        val context = LocalContext.current
        var default21x9 by remember {
            ensureMmkvInitialized(context)
            mutableStateOf(StreamVideoView.isDefault21x9Enabled())
        }
        val resolutions = listOf(
            SettingOption(720.0, "720p"),
            SettingOption(1080.0, "1080p"),
            SettingOption(1081.0, stringResource(R.string.Resolution1080pHQ)),
        )
        ChoiceRow(
            title = stringResource(R.string.Resolution),
            options = resolutions,
            value = settings.resolution,
            onChange = { v -> update { it.copy(resolution = v) } },
            accent = XboxAccent,
        )
        val codecs = listOf(
            SettingOption("", "Auto"),
            SettingOption("video/H264-4d", "H264 High"),
            SettingOption("video/H264-42e", "H264 Constrained Baseline"),
            SettingOption("video/H264-420", "H264 Baseline"),
            SettingOption("video/H264-640", "H264 High 4:4:4"),
        )
        ChoiceRow(
            title = stringResource(R.string.Codec),
            options = codecs,
            value = settings.codec,
            onChange = { v -> update { it.copy(codec = v) } },
            accent = XboxAccent,
        )
        ToggleRow(
            title = "Rasio Layar 21:9 (Ultrawide)",
            description = "Gunakan rasio layar penuh 21:9 secara otomatis saat memulai stream tanpa memotong HUD.",
            checked = default21x9,
            onCheckedChange = { enabled ->
                default21x9 = enabled
                ensureMmkvInitialized(context)
                runCatching { MMKV.defaultMMKV().encode(StreamVideoView.KEY_DEFAULT_21_9, enabled) }
            },
            accent = XboxAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionNetwork)) }
    laneCard(XboxAccent) {
        val regions = listOf(
            SettingOption("", stringResource(R.string.Default)),
            SettingOption("203.41.44.20", "Australia"),
            SettingOption("200.221.11.101", "Brazil"),
            SettingOption("194.25.0.68", "Europe"),
            SettingOption("210.131.113.123", "Japan"),
            SettingOption("168.126.63.1", "Korea"),
            SettingOption("4.2.2.2", "United States"),
        )
        ChoiceRow(
            title = stringResource(R.string.ForceRegionIp),
            description = stringResource(R.string.ForceRegionIpDesc),
            options = regions,
            value = settings.forceRegionIp,
            onChange = { v -> update { it.copy(forceRegionIp = v) } },
            accent = XboxAccent,
        )
        XboxSignalingServersRow(
            homeName = settings.signalingHomeName,
            cloudName = settings.signalingCloudName,
            onPickHome = { name -> update { it.copy(signalingHomeName = name) } },
            onPickCloud = { name -> update { it.copy(signalingCloudName = name) } },
        )
        val gameLanguages = listOf(
            SettingOption("ar-SA", "Arabic"),
            SettingOption("cs-CZ", "Czech"),
            SettingOption("da-DK", "Danish"),
            SettingOption("de-DE", "German"),
            SettingOption("el-GR", "Greek"),
            SettingOption("en-GB", "English (UK)"),
            SettingOption("en-US", "English (US)"),
            SettingOption("es-ES", "Spanish (Spain)"),
            SettingOption("es-MX", "Spanish (Mexico)"),
            SettingOption("fi-FI", "Finnish"),
            SettingOption("fr-FR", "French"),
            SettingOption("he-IL", "Hebrew"),
            SettingOption("hu-HU", "Hungarian"),
            SettingOption("it-IT", "Italian"),
            SettingOption("ja-JP", "Japanese"),
            SettingOption("ko-KR", "Korean"),
            SettingOption("nb-NO", "Norwegian"),
            SettingOption("nl-NL", "Dutch"),
            SettingOption("pl-PL", "Polish"),
            SettingOption("pt-BR", "Portuguese (Brazil)"),
            SettingOption("pt-PT", "Portuguese (Portugal)"),
            SettingOption("ru-RU", "Russian"),
            SettingOption("sk-SK", "Slovak"),
            SettingOption("sv-SE", "Swedish"),
            SettingOption("tr-TR", "Turkish"),
            SettingOption("zh-CN", "Chinese (Simplified)"),
            SettingOption("zh-TW", "Chinese (Traditional)"),
        )
        ChoiceRow(
            title = stringResource(R.string.PreferredGameLanguage),
            description = stringResource(R.string.PreferredGameLanguageDesc),
            options = gameLanguages,
            value = settings.preferredGameLanguage,
            onChange = { v -> update { it.copy(preferredGameLanguage = v) } },
            accent = XboxAccent,
        )
    }

    item { SectionLabel(stringResource(R.string.SectionSession)) }
    laneCard(XboxAccent) {
        ToggleRow(
            title = stringResource(R.string.EnableCoop),
            description = stringResource(R.string.EnableCoopDesc),
            checked = settings.coop,
            onCheckedChange = { v -> update { it.copy(coop = v) } },
            accent = XboxAccent,
        )
    }
}

private fun LazyListScope.gfnLane(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    onResyncGfnLibrary: () -> Unit,
) {
    item {
        val context = LocalContext.current
        var gfnStatus by remember { mutableStateOf(getGfnAccountStatus(context)) }
        var gfnPlaytime by remember { mutableStateOf<GfnPlaytimeState>(GfnPlaytimeState.Loading) }
        var gfnPlaytimeReload by remember { mutableIntStateOf(0) }
        var gfnServers by remember { mutableStateOf<List<GfnServerInfo>>(emptyList()) }
        LaunchedEffect(gfnStatus.signedIn, gfnPlaytimeReload) {
            if (!gfnStatus.signedIn) {
                gfnPlaytime = GfnPlaytimeState.Loading
                return@LaunchedEffect
            }
            gfnPlaytime = GfnPlaytimeState.Loading
            gfnPlaytime = loadGfnPlaytime(context)
        }
        LaunchedEffect(gfnStatus.signedIn) {
            if (!gfnStatus.signedIn) {
                gfnServers = emptyList()
                return@LaunchedEffect
            }
            gfnServers = loadGfnServers(context)
        }

        SectionLabel(stringResource(R.string.SectionAccount))
        SettingsCard(accent = GfnAccent) {
            GfnAccountRow(status = gfnStatus, onStatusChanged = { gfnStatus = it })
            if (gfnStatus.signedIn) {
                val gfnMembership = (gfnPlaytime as? GfnPlaytimeState.Loaded)?.data?.subscriptionTitle
                InfoRow(
                    title = stringResource(R.string.GfnMembershipTitle),
                    value = gfnMembership ?: stringResource(R.string.GfnMembershipUnknown),
                    accent = GfnAccent,
                )
                GfnPlaytimeRow(
                    state = gfnPlaytime,
                    onRetry = { gfnPlaytimeReload++ },
                )
                ActionRow(
                    title = stringResource(R.string.GfnResyncLibraryTitle),
                    description = stringResource(R.string.GfnResyncLibraryDesc),
                    onClick = onResyncGfnLibrary,
                )
            }
        }

        SectionLabel(stringResource(R.string.SectionVideo))
        SettingsCard(accent = GfnAccent) {
            val gfnResolutions = listOf(
                SettingOption("1280x720", stringResource(R.string.GfnRes720p)),
                SettingOption("1920x1080", stringResource(R.string.GfnRes1080p)),
                SettingOption("2560x1440", stringResource(R.string.GfnRes1440p)),
                SettingOption("3840x2160", stringResource(R.string.GfnRes4k)),
            )
            ChoiceRow(
                title = stringResource(R.string.GfnResolutionTitle),
                description = stringResource(R.string.GfnResolutionDesc),
                options = gfnResolutions,
                value = settings.gfnResolution,
                onChange = { v -> update { it.copy(gfnResolution = v) } },
                accent = GfnAccent,
            )
            val gfnFpsOptions = listOf(
                SettingOption(30.0, stringResource(R.string.GfnFps30)),
                SettingOption(60.0, stringResource(R.string.GfnFps60)),
                SettingOption(120.0, stringResource(R.string.GfnFps120)),
            )
            ChoiceRow(
                title = stringResource(R.string.GfnFpsTitle),
                description = stringResource(R.string.GfnFpsDesc),
                options = gfnFpsOptions,
                value = settings.gfnFps,
                onChange = { v -> update { it.copy(gfnFps = v) } },
                accent = GfnAccent,
            )
            val bitrateModes = listOf(
                SettingOption("auto", stringResource(R.string.GfnBitrateModeAuto)),
                SettingOption("custom", stringResource(R.string.GfnBitrateModeCustom)),
            )
            ChoiceRow(
                title = stringResource(R.string.GfnBitrateModeTitle),
                description = stringResource(R.string.GfnBitrateModeDesc),
                options = bitrateModes,
                value = settings.gfnBitrateMode,
                onChange = { v -> update { it.copy(gfnBitrateMode = v) } },
                accent = GfnAccent,
            )
            if (settings.gfnBitrateMode == "custom") {
                SliderRow(
                    title = stringResource(R.string.GfnBitrateTitle),
                    description = stringResource(R.string.GfnBitrateDesc),
                    value = settings.gfnBitrate.toFloat().coerceIn(5f, GFN_BITRATE_MAX.toFloat()),
                    range = 5f..GFN_BITRATE_MAX.toFloat(),
                    steps = GFN_BITRATE_MAX - 6,
                    displayValue = stringResource(R.string.GfnBitrateValue, settings.gfnBitrate.toInt()),
                    onValueChange = { v -> update { it.copy(gfnBitrate = v.toInt().toDouble()) } },
                    accent = GfnAccent,
                )
            }
            val gfnCodecs = listOf(
                SettingOption("H264", stringResource(R.string.GfnCodecH264)),
                SettingOption("H265", stringResource(R.string.GfnCodecH265)),
                SettingOption("AV1", stringResource(R.string.GfnCodecAv1)),
            )
            ChoiceRow(
                title = stringResource(R.string.GfnCodecTitle),
                description = stringResource(R.string.GfnCodecDesc),
                options = gfnCodecs,
                value = settings.gfnCodec,
                onChange = { v -> update { it.copy(gfnCodec = v) } },
                accent = GfnAccent,
            )
        }

        SectionLabel(stringResource(R.string.SectionNetwork))
        SettingsCard(accent = GfnAccent) {
            val gfnRegions = buildList {
                add(SettingOption("", stringResource(R.string.GfnRegionAuto)))
                for (server in gfnServers) {
                    add(SettingOption(server.id, server.title))
                }
                if (settings.gfnRegion.isNotEmpty() && gfnServers.none { it.id == settings.gfnRegion }) {
                    add(SettingOption(settings.gfnRegion, settings.gfnRegion))
                }
            }
            ChoiceRow(
                title = stringResource(R.string.GfnRegionTitle),
                description = stringResource(R.string.GfnRegionDesc),
                options = gfnRegions,
                value = settings.gfnRegion,
                onChange = { v -> update { it.copy(gfnRegion = v) } },
                accent = GfnAccent,
            )
        }
    }
}

@Composable
private fun xboxPlaytimeText(state: XboxPlaytimeState): String = when (state) {
    XboxPlaytimeState.Loading -> stringResource(R.string.XboxPlaytimeLoading)
    XboxPlaytimeState.Unavailable -> stringResource(R.string.XboxPlaytimeUnavailable)
    is XboxPlaytimeState.Loaded -> {
        val m = state.minutesRemaining
        val h = m / 60
        val rem = m % 60
        if (h > 0) stringResource(R.string.XboxPlaytimeRemainingHours, h, rem)
        else stringResource(R.string.XboxPlaytimeRemainingMinutes, m)
    }
}
