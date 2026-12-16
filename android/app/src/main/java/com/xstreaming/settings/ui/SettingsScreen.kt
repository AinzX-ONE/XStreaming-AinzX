package com.xstreaming.settings.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tencent.mmkv.MMKV
import com.xstreaming.R
import com.xstreaming.core.ui.DisplayRefresh
import com.xstreaming.core.ui.FilterPill
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.PillGroupDivider
import com.xstreaming.core.ui.TabHeader
import com.xstreaming.core.ui.SessionTimePosition
import com.xstreaming.core.ui.UiMode
import com.xstreaming.core.ui.rememberIsTelevision
import com.xstreaming.core.diag.Diagnostics
import com.xstreaming.core.diag.LogDownload
import com.xstreaming.settings.GFN_RESOLUTIONS
import com.xstreaming.settings.GfnAccountLinkingApi
import com.xstreaming.settings.GfnCatalogCache
import com.xstreaming.settings.GfnCloudMatchApi
import com.xstreaming.settings.GfnQueueStatus
import com.xstreaming.settings.GfnQueueStatusApi
import com.xstreaming.settings.parseGfnResolution
import com.xstreaming.stream.gfn.GfnCodecSupport
import com.xstreaming.stream.gfn.GfnSettingsMapping
import com.xstreaming.stream.ui.video.StreamVideoView
import com.xstreaming.settings.GfnRegionOption
import com.xstreaming.settings.GfnSubscriptionInfo
import com.xstreaming.settings.GfnTokenRefresh
import com.xstreaming.settings.Settings
import com.xstreaming.settings.XboxContentAccessApi
import com.xstreaming.settings.clearXcloudData
import com.xstreaming.settings.clearXcloudSessionData
import com.xstreaming.settings.ensureMmkvInitialized
import com.xstreaming.settings.getGfnAccountStatus
import com.xstreaming.settings.getSignalingCloudRegions
import com.xstreaming.settings.getXboxAccountStatus
import com.xstreaming.settings.gfnGraphqlLocale
import com.xstreaming.settings.gfnLocaleSlug
import com.xstreaming.settings.saveSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Mirrors SettingsView.tsx's Lane type/laneRow -- which tab is showing.
private enum class SettingsLane { COMMON, XBOX, GFN }

/**
 * Kotlin/Compose port of src/pages/settings/ui/SettingsView.tsx's lane-tab
 * structure (Common/Xbox/GeForce NOW). No JS/RN bridge: reads/writes the
 * same MMKV-backed Settings AppSettings.kt already exposes, so this and the
 * RN Settings screen stay on the same live data.
 *
 * [initialSettings] is read once by the caller (platform/settings/
 * SettingsEntry.kt). "Key mapping" calls [onOpenInputMapping], every
 * saved change is reported through [onSettingsChanged], and a GFN sign-in or
 * sign-out made here is reported through [onGfnAccountChanged], so the rest
 * of the app re-reads the account instead of keeping the old state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initialSettings: Settings,
    onOpenInputMapping: () -> Unit,
    onSettingsChanged: (Settings) -> Unit = {},
    onGfnAccountChanged: () -> Unit = {},
    appBuild: Int = 0,
    // Null hides the "Check for updates" row (screens/tests with no updater).
    onCheckUpdate: (suspend () -> UpdateCheckOutcome)? = null,
) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(initialSettings) }
    var lane by remember { mutableStateOf(SettingsLane.COMMON) }

    fun update(patch: (Settings) -> Settings) {
        val next = patch(settings)
        settings = next
        saveSettings(context, next)
        onSettingsChanged(next)
    }

    // The same chrome as Library/Store/Chart: title row, then one pill row
    // (Common | Xbox, GeForce NOW).
    val isTv = rememberIsTelevision()
    Column(Modifier.fillMaxSize().background(Palette.bg)) {
        TabHeader(title = stringResource(R.string.Settings), isTv = isTv)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterPill(
                label = stringResource(R.string.CommonSettings),
                active = lane == SettingsLane.COMMON,
                onClick = { lane = SettingsLane.COMMON },
                big = isTv,
                activeColor = SettingsAccent,
            )
            PillGroupDivider()
            FilterPill(
                label = stringResource(R.string.XboxSettings),
                active = lane == SettingsLane.XBOX,
                onClick = { lane = SettingsLane.XBOX },
                big = isTv,
                activeColor = XboxAccent,
            )
            FilterPill(
                label = stringResource(R.string.GfnSettings),
                active = lane == SettingsLane.GFN,
                onClick = { lane = SettingsLane.GFN },
                big = isTv,
                activeColor = GfnAccent,
            )
        }
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (lane) {
                SettingsLane.COMMON -> CommonLane(settings, ::update, onOpenInputMapping, appBuild, onCheckUpdate)
                SettingsLane.XBOX -> XboxLane(settings, ::update)
                SettingsLane.GFN -> GfnLane(settings, ::update, onGfnAccountChanged)
            }
        }
    }
}

// Mirrors SettingsView.tsx's 'common' lane: BasesSettings (locale),
// DisplaySettings (native_low_latency_decoder), GamepadSettings (the "Key
// mapping" row + polling_rate/dead_zone), Others (anti_idle_max_minutes).
@Composable
private fun CommonLane(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    onOpenInputMapping: () -> Unit,
    appBuild: Int,
    onCheckUpdate: (suspend () -> UpdateCheckOutcome)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportingLog by remember { mutableStateOf(false) }
    // API < 29 only: set while the file picker is open. Just the offered file name, which survives
    // a recreation (the log itself, up to ~1 MB, is too big for saved state): the result callback
    // reads the log again.
    var pendingLogName by rememberSaveable { mutableStateOf<String?>(null) }
    val pickLogLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        pendingLogName = null
        if (uri != null) {
            scope.launch { saveDebugLogToUri(context, uri) }
        }
    }

    SectionLabel(stringResource(R.string.BasesSettings))
    ChoiceRow(
        title = stringResource(R.string.app_language),
        description = stringResource(R.string.set_language_of_anystreaming),
        options = listOf(
            SettingOption("en", "English"),
            SettingOption("de", "Deutsch"),
            SettingOption("es", "Español"),
            SettingOption("pt", "Português"),
            SettingOption("ko", "한국어"),
            SettingOption("ja", "日本語"),
            SettingOption("hi", "हिन्दी"),
            SettingOption("zh", "简体中文"),
            SettingOption("zht", "繁體中文"),
        ),
        value = settings.locale,
        onChange = { v ->
            // Mirrors handleLocaleChange(): also turns off "follow system
            // locale" -- an explicit pick here must stick, the same as it
            // does on the JS screen.
            update { it.copy(locale = v, localeFollowSystem = false) }
            restartApp(context)
        },
    )

    // Applies at once: every screen reads the layout through core/ui/UiMode.
    ChoiceRow(
        title = stringResource(R.string.ui_mode),
        description = stringResource(R.string.UiModeDesc),
        options = listOf(
            SettingOption(UiMode.AUTO, stringResource(R.string.ui_mode_auto)),
            SettingOption(UiMode.PHONE, stringResource(R.string.ui_mode_phone)),
            SettingOption(UiMode.TV, stringResource(R.string.ui_mode_tv)),
        ),
        value = settings.uiMode,
        onChange = { v -> update { it.copy(uiMode = v) } },
    )

    SectionLabel(stringResource(R.string.DisplaySettings))
    SwitchRow(
        title = stringResource(R.string.ultra_low_latency_decoding),
        description = stringResource(R.string.UltraLowLatencyDecoderDesc),
        value = settings.nativeLowLatencyDecoder,
        onChange = { v ->
            update { it.copy(nativeLowLatencyDecoder = v) }
            restartAppDelayed(context)
        },
    )
    SwitchRow(
        title = stringResource(R.string.stereo_audio),
        description = stringResource(R.string.StereoAudioDesc),
        value = settings.stereoAudio,
        onChange = { v -> update { it.copy(stereoAudio = v) } },
    )
    ChoiceRow(
        title = stringResource(R.string.session_time_position),
        description = stringResource(R.string.SessionTimePositionDesc),
        options = listOf(
            SettingOption(SessionTimePosition.OFF, stringResource(R.string.session_time_position_off)),
            SettingOption(SessionTimePosition.TOP_END, stringResource(R.string.session_time_position_top_end)),
            SettingOption(SessionTimePosition.BOTTOM_END, stringResource(R.string.session_time_position_bottom_end)),
            SettingOption(SessionTimePosition.TOP_START, stringResource(R.string.session_time_position_top_start)),
            SettingOption(SessionTimePosition.BOTTOM_START, stringResource(R.string.session_time_position_bottom_start)),
        ),
        value = settings.sessionTimePosition,
        onChange = { v -> update { it.copy(sessionTimePosition = v) } },
    )

    ChoiceRow(
        title = stringResource(R.string.trailer_autoplay),
        description = stringResource(R.string.TrailerAutoplayDesc),
        options = listOf(
            SettingOption("off", stringResource(R.string.trailer_autoplay_off)),
            SettingOption("wifi", stringResource(R.string.trailer_autoplay_wifi)),
            SettingOption("always", stringResource(R.string.trailer_autoplay_always)),
        ),
        value = settings.trailerAutoplay,
        onChange = { v -> update { it.copy(trailerAutoplay = v) } },
    )

    SectionLabel(stringResource(R.string.GamepadSettings))
    ActionRow(
        title = stringResource(R.string.key_mapping),
        onClick = onOpenInputMapping,
    )
    ChoiceRow(
        title = stringResource(R.string.polling_rate),
        description = stringResource(R.string.modify_controller_response_rate),
        options = listOf(
            SettingOption(250.0, "250HZ"),
            SettingOption(83.33, "83.33HZ"),
            SettingOption(62.5, "62.5HZ"),
            SettingOption(50.0, "50HZ"),
            SettingOption(41.67, "41.67HZ"),
            SettingOption(35.71, "35.71HZ"),
            SettingOption(31.25, "31.25HZ"),
            SettingOption(27.78, "27.78HZ"),
            SettingOption(25.0, "25HZ"),
            SettingOption(22.73, "22.73HZ"),
            SettingOption(20.83, "20.83HZ"),
            SettingOption(19.23, "19.23HZ"),
            SettingOption(17.86, "17.86HZ"),
            SettingOption(16.67, "16.67HZ"),
        ),
        value = settings.pollingRate,
        onChange = { v -> update { it.copy(pollingRate = v) } },
    )
    SliderRow(
        title = stringResource(R.string.joystick_dead_zone),
        description = stringResource(R.string.config_joystick_dead_zone),
        min = 0f,
        max = 0.9f,
        step = 0.01f,
        value = settings.deadZone.toFloat(),
        onChange = { v -> update { it.copy(deadZone = v.toDouble()) } },
        // Locale.ROOT, not the default locale -- matches the JS SliderRow
        // this ports (v.toFixed(2), always '.'-separated) rather than a
        // locale that could show ',' as the decimal separator.
        formatValue = { v -> String.format(java.util.Locale.ROOT, "%.2f", v) },
    )

    SectionLabel(stringResource(R.string.Others))
    SliderRow(
        title = stringResource(R.string.anti_idle_max_duration_minutes),
        description = stringResource(R.string.AntiIdleMaxDesc),
        min = 0f,
        max = 180f,
        step = 5f,
        value = settings.antiIdleMaxMinutes.toFloat(),
        onChange = { v -> update { it.copy(antiIdleMaxMinutes = v.toDouble()) } },
        formatValue = { v -> "${v.toInt()}m" },
    )
    ActionRow(
        title = stringResource(R.string.debug_log_download),
        description = stringResource(R.string.debug_log_download_desc),
        onClick = {
            if (!exportingLog && pendingLogName == null) {
                exportingLog = true
                scope.launch {
                    try {
                        downloadDebugLog(context) { name ->
                            try {
                                pickLogLocation.launch(name)
                                pendingLogName = name
                            } catch (e: Exception) {
                                // ActivityNotFoundException: no file picker on this device (some TV /
                                // stripped-down ROMs). Nothing is pending, so the row stays usable.
                                toast(context, context.getString(R.string.debug_log_failed))
                            }
                        }
                    } finally {
                        exportingLog = false
                    }
                }
            }
        },
    )
    if (onCheckUpdate != null) {
        UpdateCheckRow(appBuild = appBuild, check = onCheckUpdate)
    }
}

/**
 * Saves the redacted app_debug.log to the device's Downloads folder, or says
 * there is nothing to save yet. Below API 29 (no MediaStore.Downloads) it
 * hands the suggested file name to [pickLocation], which opens the system
 * file picker; [saveDebugLogToUri] then writes the chosen document.
 */
private suspend fun downloadDebugLog(context: Context, pickLocation: (name: String) -> Unit) {
    val name = LogDownload.fileName(System.currentTimeMillis())
    // Reading up to ~1 MB and writing it: off the UI thread.
    val outcome = withContext(Dispatchers.IO) {
        try {
            LogDownload.deleteLegacyShareCopies(context)
            val text = LogDownload.redactedLog(context) ?: return@withContext LogOutcome.Empty
            if (LogDownload.canSaveDirectly()) {
                LogOutcome.Saved(LogDownload.saveToDownloads(context, name, text))
            } else {
                LogOutcome.NeedsLocation
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diagnostics.logError("log download", e)
            LogOutcome.Failed
        }
    }
    when (outcome) {
        LogOutcome.Empty -> toast(context, context.getString(R.string.debug_log_empty))
        LogOutcome.Failed -> toast(context, context.getString(R.string.debug_log_failed))
        is LogOutcome.Saved -> toast(context, context.getString(R.string.debug_log_saved, outcome.savedName))
        LogOutcome.NeedsLocation -> pickLocation(name)
    }
}

/** API < 29: writes the log to the document the user picked. */
private suspend fun saveDebugLogToUri(context: Context, uri: Uri) {
    val ok = withContext(Dispatchers.IO) {
        try {
            val text = LogDownload.redactedLog(context) ?: throw IOException("The log is empty")
            LogDownload.saveToUri(context, uri, text)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diagnostics.logError("log download", e)
            false
        }
    }
    toast(context, context.getString(if (ok) R.string.debug_log_saved_file else R.string.debug_log_failed))
}

private sealed interface LogOutcome {
    object Empty : LogOutcome
    object Failed : LogOutcome
    class Saved(val savedName: String) : LogOutcome
    object NeedsLocation : LogOutcome
}

private fun toast(context: Context, message: String) =
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()

// Mirrors SettingsView.tsx's 'xbox' lane: SectionAccount (the Xbox account
// row + its playtime row), SectionVideo (resolution/codec),
// SectionRegionSignaling (force_region_ip/signaling_cloud),
// SectionSignInLanguage (preferred_game_language).
@Composable
private fun XboxLane(settings: Settings, update: ((Settings) -> Settings) -> Unit) {
    val context = LocalContext.current
    var xboxStatus by remember { mutableStateOf(getXboxAccountStatus(context)) }
    var xboxPlaytime by remember { mutableStateOf<XboxContentAccessApi.XboxStreamingTimeResult?>(null) }

    // Mirrors useSettingsScreen.ts's own loadStreamingTime() effect: re-runs
    // whenever XboxAccountRow signs in/out (xboxStatus.signedIn changing),
    // not just once at mount.
    LaunchedEffect(xboxStatus.signedIn) {
        if (!xboxStatus.signedIn) {
            xboxPlaytime = null
            return@LaunchedEffect
        }
        xboxPlaytime = null
        xboxPlaytime = XboxContentAccessApi.loadXboxStreamingTime(context, resolveXboxMarket(settings.preferredGameLanguage))
    }

    // Seeded synchronously (not emptyList()) so an already-warm cache (the
    // common case: a previous session's silent refresh already wrote it)
    // shows the row in the very first frame, instead of a one-frame flicker
    // while a LaunchedEffect that always started empty caught up.
    var signalingCloudRegions by remember(xboxStatus.signedIn) {
        mutableStateOf(if (xboxStatus.signedIn) getSignalingCloudRegions(context) else emptyList())
    }

    // runSilentAuthCheck's own background refresh (on launch, and again
    // whenever the network comes back) can rewrite this cache
    // (SignalingCloudRegions.kt) at any later, unpredictable time while
    // this screen stays open -- unlike signing in or changing
    // force_region_ip, which both restart the whole app (restartApp /
    // restartAppDelayed below) and so don't need this lane to notice an
    // update in place. So this keeps polling well past the seed's first
    // read, not just until it first finds something: fast for the first
    // ~45s (15 x 3s, catching a refresh still in flight right after
    // sign-in), then slower for up to a further ~10 minutes (20 x 30s,
    // still generous enough for a later reconnect-triggered refresh)
    // before giving up for good -- bounded, rather than polling local
    // storage for however much longer this screen happens to stay open.
    // Only ever accepts a NON-EMPTY result, matching
    // signalingCloudRegions.ts's own sticky-cache semantics (see
    // saveSignalingCloudRegions's own guard): a later read that comes back
    // empty (a transient hiccup, not a real "no regions" state so long as
    // this user is still signed in) must not blank out an already-good
    // list.
    LaunchedEffect(xboxStatus.signedIn) {
        if (!xboxStatus.signedIn) {
            return@LaunchedEffect
        }
        repeat(35) { attempt ->
            delay(if (attempt < 15) 3000L else 30000L)
            val regions = withContext(Dispatchers.IO) { getSignalingCloudRegions(context) }
            if (regions.isNotEmpty() && regions != signalingCloudRegions) {
                signalingCloudRegions = regions
            }
        }
    }

    SectionLabel(stringResource(R.string.SectionAccount))
    XboxAccountRow(status = xboxStatus, onStatusChanged = { xboxStatus = it })
    XboxProfilesSection(status = xboxStatus, onStatusChanged = { xboxStatus = it })
    if (xboxStatus.signedIn) {
        InfoRow(
            title = stringResource(R.string.XboxPlaytimeTitle),
            value = xboxPlaytimeText(xboxPlaytime),
            accent = XboxAccent,
        )
    }

    SectionLabel(stringResource(R.string.SectionVideo))
    ChoiceRow(
        title = stringResource(R.string.Resolution),
        description = stringResource(R.string.set_resolution_support_720p_1080p_1080p_hq),
        options = listOf(
            SettingOption(720.0, "720P"),
            SettingOption(1080.0, "1080P"),
            SettingOption(1081.0, "1080P(HQ)/1440P"),
        ),
        value = settings.resolution,
        onChange = { v -> update { it.copy(resolution = v) } },
    )
    ChoiceRow(
        title = stringResource(R.string.Codec),
        description = stringResource(
            R.string.if_your_device_supports_newer_codecs_it_can_reduce_the_video_bandwidth_requirements,
        ),
        options = listOf(
            SettingOption("", "Auto"),
            SettingOption("video/H264-4d", "H264-High"),
            SettingOption("video/H264-42e", "H264-Medium"),
            SettingOption("video/H264-420", "H264-Low"),
        ),
        value = settings.codec,
        onChange = { v -> update { it.copy(codec = v) } },
    )
    var default20x9 by remember {
        ensureMmkvInitialized(context)
        mutableStateOf(StreamVideoView.isDefault20x9Enabled())
    }
    SwitchRow(
        title = "Rasio Layar 20:9 (Full Screen)",
        description = "Minta resolusi native 20:9 (2400x1080) ke server Xbox agar penuh di layar HP tanpa gepeng.",
        value = default20x9,
        onChange = { enabled ->
            default20x9 = enabled
            ensureMmkvInitialized(context)
            runCatching { MMKV.defaultMMKV().encode(StreamVideoView.KEY_DEFAULT_20_9, enabled) }
        },
    )

    SectionLabel(stringResource(R.string.SectionRegionSignaling))
    ChoiceRow(
        title = stringResource(R.string.set_region),
        description = stringResource(
            R.string.changing_the_region_allows_you_to_use_xgpu_services_without_a_proxy,
        ),
        options = listOf(
            SettingOption("", stringResource(R.string.Default)),
            SettingOption("203.41.44.20", stringResource(R.string.Australia)),
            SettingOption("200.221.11.101", stringResource(R.string.Brazil1)),
            SettingOption("169.150.198.66", stringResource(R.string.Brazil2)),
            SettingOption("194.25.0.68", stringResource(R.string.Europe)),
            SettingOption("104.211.224.146", stringResource(R.string.south_india)),
            SettingOption("104.211.96.159", stringResource(R.string.central_india)),
            SettingOption("138.199.21.239", stringResource(R.string.Japan1)),
            SettingOption("210.131.113.123", stringResource(R.string.Japan2)),
            SettingOption("168.126.63.1", stringResource(R.string.Korea1)),
            SettingOption("121.125.60.151", stringResource(R.string.Korea2)),
            SettingOption("4.2.2.2", stringResource(R.string.united_states1)),
            SettingOption("143.244.47.65", stringResource(R.string.united_states2)),
            SettingOption("45.134.212.66", stringResource(R.string.Poland)),
        ),
        value = settings.forceRegionIp,
        onChange = { v ->
            // Mirrors handleForceRegionChange(): the region change can make
            // the cached stream/web token and xCloud catalog stale (wrong
            // region's data), so drop them before restarting.
            clearXcloudSessionData(context)
            update { it.copy(forceRegionIp = v) }
            restartAppDelayed(context)
        },
    )
    // Options come from the signed-in account's xCloud streaming token's
    // own getRegions(), cached in MMKV by the still-JS authSession.ts
    // whenever it refreshes (see SignalingCloudRegions.kt) -- unlike every
    // other row here, there's no fixed option list to fall back on, so
    // this one simply doesn't render until that cache has something (same
    // as the JS screen's own row showing nothing useful before the first
    // sign-in/token refresh) -- see the LaunchedEffect above that loads
    // [signalingCloudRegions].
    if (signalingCloudRegions.isNotEmpty()) {
        // Mirrors useSettingsScreen.ts's own signalingCloudValue resolution:
        // the stored choice if it's still one of the current options, else
        // whichever region the token itself marks as its default.
        val signalingCloudValue = if (signalingCloudRegions.any { it.name == settings.signalingCloudName }) {
            settings.signalingCloudName
        } else {
            signalingCloudRegions.firstOrNull { it.isDefault }?.name ?: ""
        }
        ChoiceRow(
            title = stringResource(R.string.signal_server),
            description = stringResource(
                R.string.the_signaling_server_is_a_server_for_stream_negotiation_if_the_host_cannot_connect_please_try_modifying_this_option,
            ),
            options = signalingCloudRegions.map { SettingOption(it.name, it.name) },
            value = signalingCloudValue,
            onChange = { v -> update { it.copy(signalingCloudName = v) } },
        )
    }
    // No xcloud_native_webrtc switch: the RN app used it to fall back to its
    // JS WebRTC client, which no longer exists, so every session uses the
    // native client. The stored value is kept but nothing reads it.

    SectionLabel(stringResource(R.string.SectionSignInLanguage))
    ChoiceRow(
        title = stringResource(R.string.preferred_language_of_game),
        description = stringResource(R.string.set_language_of_cloud_game),
        options = PREFERRED_GAME_LANGUAGE_OPTIONS,
        value = settings.preferredGameLanguage,
        onChange = { v ->
            // Mirrors handlePreferredLanguageChange(): a different game
            // language can return a different catalog, so the cached one
            // needs dropping too -- no restart, same as the JS handler.
            clearXcloudData(context)
            update { it.copy(preferredGameLanguage = v) }
        },
    )
}

// Region-subtag shapes a BCP-47 tag's region can take: an ISO 3166 alpha-2
// country, or a 3-digit UN M49 area code. Shared (not recompiled per call)
// by resolveXboxMarket()/regionFromLocaleTag() below.
private val ALPHA2_REGION = Regex("^[A-Za-z]{2}$")
private val NUMERIC_REGION = Regex("^\\d{3}$")

// Mirrors storePrice.ts's deriveMarketLanguage(): the device's own region
// when it has one (an ISO 3166 alpha-2 country, from Locale -- the native
// equivalent of locale.ts's getSystemRegion(), without needing to re-parse
// a raw locale tag string the way that TS helper does), else whatever
// region tag the preferred_game_language setting itself carries, else "US".
private fun resolveXboxMarket(preferredGameLanguage: String): String {
    val deviceRegion = java.util.Locale.getDefault().country
    if (ALPHA2_REGION.matches(deviceRegion)) {
        return deviceRegion.uppercase()
    }
    return regionFromLocaleTag(preferredGameLanguage).ifEmpty { "US" }
}

// Mirrors locale.ts's parseRegion(): the BCP-47 region subtag (2 letters or
// 3 digits) from a locale tag, tolerant of a script subtag, e.g.
// "zh-Hant-TW" -> "TW", "en-US" -> "US", "ja" -> "".
private fun regionFromLocaleTag(tag: String): String {
    if (tag.isEmpty()) {
        return ""
    }
    val base = tag.split("@")[0].replace("_", "-")
    val parts = base.split("-")
    // Keep only the core language[-script-region] subtags: a
    // single-character subtag after the language starts a BCP-47
    // extension/private-use section, and everything after it is not region.
    val core = mutableListOf<String>()
    for ((i, part) in parts.withIndex()) {
        if (i >= 1 && part.length == 1) {
            break
        }
        core.add(part)
    }
    // Region follows language (and optional script) in BCP-47 order; scan
    // from the end so a 4-letter script subtag (e.g. "Hant") is never
    // mistaken for it.
    for (i in core.size - 1 downTo 1) {
        val part = core[i]
        if (ALPHA2_REGION.matches(part) || NUMERIC_REGION.matches(part)) {
            return part.uppercase()
        }
    }
    return ""
}

// Mirrors useSettingsScreen.ts's xboxPlaytimeDescription().
@Composable
private fun xboxPlaytimeText(result: XboxContentAccessApi.XboxStreamingTimeResult?): String {
    if (result == null) {
        return stringResource(R.string.XboxPlaytimeLoading)
    }
    if (result is XboxContentAccessApi.XboxStreamingTimeResult.Failed) {
        val unavailable = stringResource(R.string.XboxPlaytimeUnavailable)
        return if (result.reason != null) "$unavailable (${result.reason})" else unavailable
    }
    val summary = (result as XboxContentAccessApi.XboxStreamingTimeResult.Ok).summary
        ?: return stringResource(R.string.XboxPlaytimeNone)

    @Composable
    fun left(time: XboxContentAccessApi.TimeLeft, key: Int, unlimitedKey: Int): String {
        if (time is XboxContentAccessApi.TimeLeft.Unlimited) {
            return stringResource(unlimitedKey)
        }
        val totalMinutes = (time as XboxContentAccessApi.TimeLeft.Limited).seconds / 60
        return stringResource(key, totalMinutes / 60, totalMinutes % 60)
    }

    // Ad-free time, when there is any (or no limit on it); with ads, when
    // the account has that kind. An account with neither shows 0.
    val parts = mutableListOf<String>()
    val adFreeSeconds = (summary.adFree as? XboxContentAccessApi.TimeLeft.Limited)?.seconds ?: 0
    if (summary.adFree is XboxContentAccessApi.TimeLeft.Unlimited || adFreeSeconds > 0) {
        parts.add(left(summary.adFree, R.string.XboxPlaytimeAdFree, R.string.XboxPlaytimeAdFreeUnlimited))
    }
    summary.adSupported?.let {
        parts.add(left(it, R.string.XboxPlaytimeAdSupported, R.string.XboxPlaytimeAdSupportedUnlimited))
    }
    return if (parts.isNotEmpty()) parts.joinToString(" · ") else stringResource(R.string.XboxPlaytimeAdFree, 0, 0)
}

// bases.ts's preferred_game_language option labels are literal English
// text, not translation keys (unlike the country names above) -- ported
// verbatim, same as that file, EXCEPT "fi-FI": bases.ts mislabels it
// "Swedish" (duplicating "sv-SE"'s own label) -- a pre-existing bug in that
// file, left alone there (out of scope for this PR), but fixed here since
// this label is a cosmetic, independent copy with no shared-state
// compatibility requirement -- unlike this app's stored setting VALUES
// (the "fi-FI" string itself is unchanged, so this fix affects only how
// the option reads, not what gets saved).
private val PREFERRED_GAME_LANGUAGE_OPTIONS = listOf(
    SettingOption("", "Default"),
    SettingOption("ar-SA", "Arabic (Saudi Arabia)"),
    SettingOption("cs-CZ", "Czech"),
    SettingOption("da-DK", "Danish"),
    SettingOption("de-DE", "German"),
    SettingOption("el-GR", "Greek"),
    SettingOption("en-GB", "English (United Kingdom)"),
    SettingOption("en-US", "English (United States)"),
    SettingOption("es-ES", "Spanish (Spain)"),
    SettingOption("es-MX", "Spanish (Mexico)"),
    SettingOption("fi-FI", "Finnish"),
    SettingOption("fr-FR", "French"),
    SettingOption("he-IL", "Hebrew"),
    SettingOption("hu-HU", "Hungarian"),
    SettingOption("it-IT", "Italian"),
    SettingOption("ja-JP", "日本語"),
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
    SettingOption("zh-CN", "简体中文"),
    SettingOption("zh-TW", "繁體中文"),
)

// Mirrors SettingsView.tsx's 'gfn' lane: SectionAccount (the GFN account
// row + its playtime/queue figures + the resync-library row), SectionVideo
// (gfn_resolution/gfn_fps/gfn_bitrate_mode/gfn_bitrate/gfn_region).
@Composable
private fun GfnLane(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    onGfnAccountChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The panel's top refresh rate, for the note on the 120 FPS choice.
    val maxRefreshRate = remember { DisplayRefresh.maxRefreshRate(context) }
    var gfnStatus by remember { mutableStateOf(getGfnAccountStatus(context)) }
    var gfnRegions by remember { mutableStateOf<List<GfnRegionOption>>(emptyList()) }
    var gfnSubscription by remember { mutableStateOf<GfnSubscriptionInfo?>(null) }
    var gfnPlaytimeLoading by remember { mutableStateOf(false) }
    var gfnPlaytimeFailed by remember { mutableStateOf(false) }
    var gfnQueue by remember { mutableStateOf<GfnQueueStatus?>(null) }
    var gfnQueueLoading by remember { mutableStateOf(false) }
    var gfnResyncing by remember { mutableStateOf(false) }
    var gfnResyncResult by remember { mutableStateOf<String?>(null) }

    // Mirrors useSettingsScreen.ts's loadGfnPlaytime()/gfnRegions-loading/
    // queue-status-loading effects, all keyed on gfnSignedIn: re-runs
    // whenever GfnAccountRow signs in/out (gfnStatus.signedIn changing),
    // not just once at mount.
    LaunchedEffect(gfnStatus.signedIn) {
        if (!gfnStatus.signedIn) {
            gfnRegions = emptyList()
            gfnSubscription = null
            gfnPlaytimeFailed = false
            gfnQueue = null
            // Also resets gfnQueueLoading: a sign-out that happens WHILE a
            // previous (signedIn=true) run of this effect was still
            // suspended -- e.g. awaiting getValidGfnJwt() -- cancels that
            // run before it ever reaches the launch{} that would otherwise
            // clear this, leaving the queue row stuck on "Checking the
            // queue..." forever.
            gfnQueueLoading = false
            return@LaunchedEffect
        }
        gfnPlaytimeLoading = true
        gfnPlaytimeFailed = false
        gfnQueueLoading = true
        try {
            val jwt = GfnTokenRefresh.getValidGfnJwt(context)
            val userId = if (jwt != null) GfnTokenRefresh.getValidGfnUserId(context) else null
            if (jwt == null || userId == null) {
                gfnPlaytimeFailed = true
                gfnQueue = null
                gfnQueueLoading = false
            } else {
                val serverInfo = GfnCloudMatchApi.fetchGfnServerInfo(context, jwt)
                gfnRegions = serverInfo.regions
                // Mirrors useSettingsScreen.ts's own queue-status load:
                // the same vpcId the subscription call below uses,
                // launched (not awaited) so it runs IN PARALLEL with that
                // call -- matching that TS code's own comment ("it loads
                // in parallel and never affects the playtime row"), rather
                // than making the playtime row wait on the unofficial,
                // possibly slow/unresponsive queue tracker.
                launch {
                    try {
                        gfnQueue = serverInfo.vpcId?.let { GfnQueueStatusApi.fetchGfnQueueStatus(it) }
                    } finally {
                        gfnQueueLoading = false
                    }
                }
                val subscription = GfnCloudMatchApi.fetchGfnSubscription(
                    context,
                    jwt,
                    userId,
                    gfnGraphqlLocale(settings.locale),
                    serverInfo.vpcId,
                )
                if (subscription != null) {
                    gfnSubscription = subscription
                } else {
                    gfnPlaytimeFailed = true
                }
            }
        } catch (e: CancellationException) {
            // Structured concurrency: switching lanes (or leaving the
            // screen) cancels this LaunchedEffect -- must keep propagating,
            // not be treated as an ordinary playtime-load failure. Every
            // GFN suspend function this effect calls already does the same.
            throw e
        } catch (e: Exception) {
            gfnPlaytimeFailed = true
        } finally {
            gfnPlaytimeLoading = false
        }
    }

    SectionLabel(stringResource(R.string.SectionAccount))
    GfnAccountRow(
        status = gfnStatus,
        onStatusChanged = {
            gfnStatus = it
            onGfnAccountChanged()
        },
    )
    InfoRow(
        title = stringResource(R.string.GfnPlaytimeTitle),
        value = gfnPlaytimeText(gfnStatus.signedIn, gfnPlaytimeLoading, gfnSubscription, gfnPlaytimeFailed),
        accent = GfnAccent,
    )
    InfoRow(
        title = stringResource(R.string.GfnQueueTitle),
        value = gfnQueueText(gfnQueue, gfnQueueLoading),
        accent = GfnAccent,
    )
    ActionRow(
        title = stringResource(R.string.GfnResyncLibraryTitle),
        description = gfnResyncDescriptionText(gfnStatus.signedIn, gfnResyncing, gfnResyncResult),
        onClick = {
            if (gfnStatus.signedIn && !gfnResyncing) {
                scope.launch {
                    gfnResyncing = true
                    gfnResyncResult = null
                    try {
                        gfnResyncResult = resyncGfnLibrary(context, settings)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        gfnResyncResult = context.getString(
                            R.string.GfnResyncLibraryFailedDetail,
                            e.message ?: e.toString(),
                        )
                    } finally {
                        gfnResyncing = false
                    }
                }
            }
        },
    )

    SectionLabel(stringResource(R.string.SectionVideo))
    ChoiceRow(
        title = stringResource(R.string.GfnResolutionTitle),
        description = stringResource(R.string.GfnResolutionDesc),
        // Grouped by aspect ratio; the row itself shows "1080P · 16:9" so the ratio is visible
        // without opening the dialog.
        options = gfnResolutionOptions(settings.gfnResolution),
        value = settings.gfnResolution,
        onChange = { v -> update { it.copy(gfnResolution = v) } },
        accent = GfnAccent,
    )
    ChoiceRow(
        title = stringResource(R.string.GfnFpsTitle),
        description = stringResource(R.string.GfnFpsDesc),
        options = listOf(
            SettingOption(30.0, "30 FPS"),
            SettingOption(60.0, "60 FPS"),
            // Always offered; a display that cannot do about 120 Hz only gets a note.
            SettingOption(
                120.0,
                if (DisplayRefresh.needsHigherRefreshNote(maxRefreshRate)) {
                    stringResource(R.string.GfnFps120NeedsDisplay)
                } else {
                    "120 FPS"
                },
            ),
        ),
        value = settings.gfnFps,
        onChange = { v -> update { it.copy(gfnFps = v) } },
        accent = GfnAccent,
    )
    // One slider: 0 is Auto, anything above is a custom cap in Mbps.
    val autoLabel = stringResource(R.string.Auto)
    InlineSliderRow(
        title = stringResource(R.string.GfnBitrateTitle),
        description = stringResource(R.string.GfnBitrateDesc),
        min = 0f,
        max = 150f,
        step = 5f,
        value = if (settings.gfnBitrateMode == "custom") settings.gfnBitrate.toFloat().coerceIn(5f, 150f) else 0f,
        onChange = { v ->
            update {
                if (v <= 0f) it.copy(gfnBitrateMode = "auto") else it.copy(gfnBitrateMode = "custom", gfnBitrate = v.toDouble())
            }
        },
        formatValue = { v -> if (v <= 0f) autoLabel else "${v.toInt()} Mbps" },
        accent = GfnAccent,
    )
    // Only worth a row when the device offers more than H.264.
    val codecOptions = GfnCodecSupport.offeredHere(settings.gfnCodec)
    if (codecOptions.size > 1) ChoiceRow(
        title = stringResource(R.string.Codec),
        description = stringResource(
            R.string.if_your_device_supports_newer_codecs_it_can_reduce_the_video_bandwidth_requirements,
        ),
        options = codecOptions.map {
            SettingOption(it, if (it == "H264") "H.264" else if (it == "H265") "H.265" else it)
        },
        value = GfnSettingsMapping.normalizeCodec(settings.gfnCodec).takeIf { it in codecOptions } ?: "H264",
        onChange = { v -> update { it.copy(gfnCodec = v) } },
        accent = GfnAccent,
    )
    ChoiceRow(
        title = stringResource(R.string.GfnRegionTitle),
        description = stringResource(R.string.GfnRegionDesc),
        options = listOf(SettingOption("", stringResource(R.string.Auto))) +
            gfnRegions.map { SettingOption(it.url, it.name) },
        value = settings.gfnRegion,
        onChange = { v -> update { it.copy(gfnRegion = v) } },
        accent = GfnAccent,
    )
    // No gfn_native_webrtc switch, for the same reason as xcloud_native_webrtc.
}

// The picker's options. A stored size that is not in the list (a value written by an older or a
// hand-edited build) is kept as one more choice so the row never shows a raw "WxH" string.
private fun gfnResolutionOptions(current: String): List<SettingOption<String>> {
    val listed = GFN_RESOLUTIONS.map { SettingOption(it.value, it.label, group = it.ratio) }
    if (listed.any { it.value == current }) return listed
    val extra = parseGfnResolution(current) ?: return listed
    return listOf(SettingOption(extra.value, extra.label, group = extra.ratio)) + listed
}

// Mirrors useSettingsScreen.ts's gfnPlaytimeDescription().
@Composable
private fun gfnPlaytimeText(
    signedIn: Boolean,
    loading: Boolean,
    subscription: GfnSubscriptionInfo?,
    failed: Boolean,
): String {
    if (!signedIn) {
        return stringResource(R.string.GfnPlaytimeSignedOutDesc)
    }
    if (loading && subscription == null) {
        return stringResource(R.string.GfnPlaytimeLoading)
    }
    if (subscription != null) {
        if (subscription.isUnlimited) {
            return stringResource(R.string.GfnPlaytimeUnlimited)
        }
        val totalMinutes = maxOf(0, Math.round(subscription.remainingHours * 60).toInt())
        return stringResource(R.string.GfnPlaytimeRemaining, totalMinutes / 60, totalMinutes % 60)
    }
    if (failed) {
        return stringResource(R.string.GfnPlaytimeUnavailable)
    }
    return stringResource(R.string.GfnPlaytimeLoading)
}

// Mirrors useSettingsScreen.ts's gfnQueueDescription().
@Composable
private fun gfnQueueText(queue: GfnQueueStatus?, loading: Boolean): String {
    if (queue != null) {
        return stringResource(R.string.GfnQueueValue, queue.waiting, queue.etaMinutes)
    }
    return if (loading) stringResource(R.string.GfnQueueLoading) else stringResource(R.string.GfnQueueUnavailable)
}

// Mirrors useSettingsScreen.ts's gfnResyncDescription().
@Composable
private fun gfnResyncDescriptionText(signedIn: Boolean, resyncing: Boolean, result: String?): String {
    if (!signedIn) {
        return stringResource(R.string.GfnResyncLibrarySignedOutDesc)
    }
    if (resyncing) {
        return stringResource(R.string.GfnResyncLibraryLoading)
    }
    return result ?: stringResource(R.string.GfnResyncLibraryDesc)
}

// Mirrors useSettingsScreen.ts's handleGfnResync() -- the caller (this row's
// onClick) already guards on gfnSignedIn/!gfnResyncing and owns the
// resyncing/result state; this just does the work and returns the
// gfnResyncResult value to set (null means "all confirmed", clearing back to
// the normal description).
//
// fetchGfnLinkedStores finds which stores to ask NVIDIA to re-check (this
// account's own Connections list); syncGfnStoreConnection is the on-demand
// trigger for each, the same POST the "Refresh" button on
// play.geforcenow.com/mall/#/layout/settings/connections makes per store.
// Each returns 202 (queued, not synchronous), so this waits NVIDIA's own
// quoted sync interval once, after firing all of them, before re-reading the
// catalog -- otherwise the refetch races the syncs and just sees the old
// state again. Both catalog calls write to the SAME MMKV keys the (still-JS)
// Library screen reads, so no direct coupling to that screen is needed.
//
// Runs on Dispatchers.IO: this row's onClick launches it from
// rememberCoroutineScope(), which defaults to Compose's main dispatcher, but
// GfnCatalogClient's GraphQL calls (fetchGfnLinkedStores/fetchGfnOwnedGames/
// fetchGfnFullCatalog) use plain blocking OkHttp execute() with no dispatcher
// switch of their own -- on the main thread that throws
// NetworkOnMainThreadException (silently swallowed by those calls' own
// catch-and-fall-back-to-empty), or for the full-catalog crawl's up to 40
// pages, risks an ANR.
private suspend fun resyncGfnLibrary(context: Context, settings: Settings): String? = withContext(Dispatchers.IO) {
    val tokens = GfnTokenRefresh.getValidTokens(context)
        ?: return@withContext context.getString(R.string.GfnResyncLibraryFailed)
    // ALS's Bearer token is the id_token (same value GFNJWT-scheme calls
    // use), not the OAuth access_token -- see GfnAccountLinkingApi.kt's own
    // comment on how that was confirmed.
    val jwt = tokens.idToken ?: tokens.accessToken
    val linkedStores = GfnCatalogCache.fetchGfnLinkedStores(jwt)
    // No linked-store data (the query failed, or this account genuinely has
    // none) falls back to the one store this has always confirmed works,
    // rather than syncing nothing at all.
    val platforms = linkedStores.mapNotNull { it["store"] as? String }.ifEmpty { listOf("STEAM") }
    val syncResults = platforms.map { platform ->
        async { platform to GfnAccountLinkingApi.syncGfnStoreConnection(platform, jwt) }
    }.awaitAll()
    if (syncResults.any { it.second.ok }) {
        delay(GfnAccountLinkingApi.STORE_SYNC_WAIT_MS)
    }
    val localeSlug = gfnLocaleSlug(settings.locale)
    val graphqlLocale = gfnGraphqlLocale(settings.locale)
    listOf(
        async { GfnCatalogCache.fetchGfnOwnedGames(context, jwt, localeSlug, graphqlLocale) },
        async { GfnCatalogCache.fetchGfnFullCatalog(context, jwt, localeSlug, graphqlLocale) },
    ).awaitAll()
    // All stores confirmed clears back to the normal description; any
    // unconfirmed sync keeps its platform + HTTP status visible as this
    // row's description until the next attempt.
    val failed = syncResults.filter { !it.second.ok }
    if (failed.isEmpty()) {
        null
    } else {
        context.getString(
            R.string.GfnResyncLibraryUnconfirmed,
            failed.joinToString(", ") { "${it.first} (HTTP ${it.second.status})" },
        )
    }
}
