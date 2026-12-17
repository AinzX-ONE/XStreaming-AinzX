package com.xstreaming.stream.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.xstreaming.app.AppContainer
import androidx.compose.ui.res.stringResource
import com.xstreaming.R
import com.xstreaming.stream.StreamSettingId
import com.xstreaming.core.ui.PadSkin
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.SessionTimePosition
import com.xstreaming.core.ui.isTelevision
import com.xstreaming.gamepad.ui.VirtualGamepadEditor
import com.xstreaming.stream.StreamPrompt
import com.xstreaming.stream.StreamRequest
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.ui.video.StreamVideoView

/** Settings value of "resolution" that means the HQ (1080p high bitrate) profile. */
private const val RESOLUTION_HQ = 1081.0

/**
 * The stream screen (port of pages/native-stream): the video, the
 * handshake overlay until it is live, the perf panel, game-time banner,
 * the control rail (Back or Menu held for 2 s) and the service's prompts.
 */
@Composable
internal fun StreamScreen(container: AppContainer, request: StreamRequest, onExit: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    if (activity == null) {
        LaunchedEffect(Unit) { onExit() }
        return
    }
    // Fixed for this stream: the controller, window and focus all use the same mode (the UI-mode
    // setting can't be changed while streaming).
    val isTv = remember(request) { context.isTelevision() }
    val exit by rememberUpdatedState(onExit)
    val controller = remember(request) {
        StreamController(container, request, activity, isTv) { exit() }
    }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.close() }
    }
    // Landscape only once the stream is live: the queue / connecting screen stays as the player holds the phone.
    StreamWindowEffect(isTv, landscape = controller.everConnected)

    val settings by container.settings.settings.collectAsState()
    val padSkin = PadSkin.fromKey(settings.padSkin)
    val bindings by container.inputBindings.bindings.collectAsState()

    // Physical gamepad / keyboard / mouse.
    val router = remember(controller) {
        StreamInputRouter(activity, controller, bindings, settings.deadZone.toFloat(), settings.coop)
    }
    DisposableEffect(router) {
        router.install()
        onDispose { router.uninstall() }
    }
    LaunchedEffect(router, bindings) { router.setBindings(bindings) }
    LaunchedEffect(router, settings.deadZone) { router.setDeadZone(settings.deadZone.toFloat()) }
    LaunchedEffect(router) {
        snapshotFlow { controller.inputActive }.collect { router.refresh() }
    }

    // Foreground / background (RN AppState).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> controller.onForeground()
                Lifecycle.Event.ON_STOP -> controller.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Back opens / closes the control rail instead of leaving the stream.
    // Before the stream first connects there is nothing to keep: Back
    // leaves, as in the RN app.
    BackHandler { if (controller.everConnected) controller.toggleRail() else controller.disconnect() }
    // Declared later, so it wins while the editor is open: Back leaves the editor unsaved.
    BackHandler(enabled = controller.padEditorOpen) { controller.closePadEditor() }
    // Declared last, so it wins while the in-app external URL viewer is open.
    BackHandler(enabled = controller.activeWebUrl != null) { controller.closeWebUrl() }

    // Android 13+: the background keep-alive notification needs this.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(controller.everConnected) {
        if (controller.everConnected && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.setMic(true) else controller.showMicFailed()
    }
    val toggleMic by rememberUpdatedState<(Boolean) -> Unit> { enable ->
        if (!enable) {
            controller.setMic(false)
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            controller.setMic(true)
        } else {
            runCatching { micPermission.launch(Manifest.permission.RECORD_AUDIO) }.onFailure { controller.showMicFailed() }
        }
    }

    val state = controller.state
    val streaming = state == StreamState.Streaming
    val touchMode = controller.inputMode == StreamInputMode.TOUCH
    val position = ScreenPosition.of(settings.screenPosition)
    var frameAspect by remember { mutableStateOf(16f / 9f) }
    var boxWidth by remember { mutableStateOf(0) }
    var boxHeight by remember { mutableStateOf(0) }
    var videoView by remember { mutableStateOf<StreamVideoView?>(null) }
    DisposableEffect(Unit) {
        onDispose { videoView?.bind(null) }
    }

    Box(
        Modifier.fillMaxSize().background(Palette.black).onSizeChanged {
            boxWidth = it.width
            boxHeight = it.height
        },
    ) {
        AndroidView(
            factory = { ctx ->
                StreamVideoView(ctx).also { view ->
                    view.onFrameSizeChanged = { w, h -> if (w > 0 && h > 0) frameAspect = w.toFloat() / h }
                    videoView = view
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                view.bind(controller.session)
                view.setScreenPosition(position)
                view.setFsr(settings.fsr, settings.fsrDisplayOptions.sharpness.toFloat())
                view.setTargetFrameRate(controller.targetFrameRate)
            },
        )

        if (streaming && !controller.railOpen && controller.activeWebUrl == null) {
            when (controller.inputMode) {
                StreamInputMode.TOUCH -> NativeTouchLayer(
                    rect = resolveVideoRect(boxWidth.toFloat(), boxHeight.toFloat(), position, frameAspect),
                    onEvents = controller::onTouch,
                    onCleanup = controller::onTouchCleanup,
                )
                StreamInputMode.MOUSE -> if (controller.isGfn) MouseTrackpadLayer(
                    sensitivity = settings.gfnMouseTrackpadSensitivity.toFloat(),
                    onPointer = controller::onPointer,
                    onCleanup = controller::onPointerCleanup,
                )
                else -> Unit
            }
        }

        if (streaming && controller.inputMode == StreamInputMode.GAMEPAD && !controller.padEditorOpen && controller.activeWebUrl == null) {
            VirtualPadLayer(controller, padSkin)
        }

        // GFN Native touch: the profile's key buttons and the on-screen keyboard over the picture.
        if (streaming && touchMode && !controller.padEditorOpen && controller.activeWebUrl == null) {
            GfnKeyButtonsForProfile(controller)
            if (controller.gfnKeyboardOpen) {
                GfnVirtualKeyboard(
                    latch = controller.gfnKeys,
                    onClose = { controller.gfnKeyboardOpen = false },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        if (controller.showPerf && streaming) {
            StreamPerfPanel(
                request = request,
                stats = controller.stats,
                fsr = settings.fsr,
                hq = settings.resolution == RESOLUTION_HQ,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        controller.gameTimeBannerMinutes?.let { minutes ->
            GameTimeBanner(minutes, Modifier.align(Alignment.TopCenter).padding(top = 28.dp))
        }

        controller.timerBanner?.let { banner ->
            SessionTimerBannerView(banner, Modifier.align(Alignment.TopCenter).padding(top = 28.dp))
        }

        // The remaining-time clock sits in the corner chosen in Settings (top right by default),
        // below the stats strip when that shows and the clock is in a top corner.
        val clock = controller.sessionClockDisplay
        val clockPlacement = SessionTimePosition.placement(settings.sessionTimePosition, controller.showPerf)
        if (clock != null && clockPlacement != null && streaming) {
            StreamSessionClockPill(
                clock,
                Modifier
                    .align(clockPlacement.alignment)
                    .padding(
                        top = clockPlacement.topDp.dp,
                        bottom = clockPlacement.bottomDp.dp,
                        start = clockPlacement.startDp.dp,
                        end = clockPlacement.endDp.dp,
                    ),
            )
        }

        if (!controller.everConnected && !streaming) {
            StreamHandshakeOverlay(request, state, onCancel = controller::disconnect)
        }

        if (controller.railOpen) {
            StreamControlRail(
                state = RailState(
                    connected = streaming,
                    isGfn = controller.isGfn,
                    inputMode = controller.inputMode,
                    keyboardOpen = controller.gfnKeyboardOpen,
                    mouseSensitivity = settings.gfnMouseTrackpadSensitivity.toFloat(),
                    vibration = settings.vibration,
                    showMic = !controller.isGfn || controller.micAvailable,
                    micOn = controller.micOn,
                    volume = settings.audioGain.toFloat().coerceIn(0f, 1f),
                    showPerf = controller.showPerf,
                    coverAvailable = controller.coverAvailable,
                    coverOn = controller.coverPresented,
                    screenPosition = position,
                    fsr = settings.fsr,
                    tab = controller.railTab,
                    streamSettings = controller.streamSettingRows(stringResource(R.string.Auto)),
                    streamSettingsCustom = controller.hasGameStreamSettings,
                ),
                actions = remember(controller) { ControllerRailActions(controller) { enable -> toggleMic(enable) } },
                autoFocus = isTv || controller.railOpenedByKeys,
            )
        }

        controller.activeWebUrl?.let { web ->
            ExternalUrlWebOverlay(
                url = web.url,
                initialTitle = web.title,
                onClose = controller::closeWebUrl,
            )
        }

        when (val prompt = controller.prompts.firstOrNull()) {
            is StreamPrompt.MessageDialog -> MessagePromptDialog(prompt) { controller.answerMessage(prompt, it) }
            is StreamPrompt.TextInput -> TextPromptDialog(prompt) { controller.answerText(prompt, it) }
            is StreamPrompt.ExternalUrl -> ExternalUrlPromptDialog(prompt) { controller.answerExternalUrl(prompt, it) }
            else -> Unit
        }

        controller.notice?.let { notice ->
            StreamNoticeDialog(
                notice = notice,
                onDismiss = controller::dismissNotice,
                onRetry = controller::retry,
                onAcceptBattery = controller::acceptBatteryPrompt,
            )
        }

        if (controller.padEditorOpen) {
            VirtualGamepadEditor(
                store = controller.padProfileStore,
                profileName = controller.padProfile,
                profileLabel = request.title.ifEmpty { null },
                onSave = controller::savePadEditor,
                onCancel = controller::closePadEditor,
                onResetToDefault = if (controller.gameProfileKey.isNotEmpty()) controller::resetPadProfile else null,
                translucent = true,
                skin = padSkin,
                onSkinChange = { skin -> container.settings.update { it.copy(padSkin = skin.key) } },
            )
        }
    }
}

/**
 * The on-screen pad for this game's profile, laid out for the whole screen
 * (RN Dimensions 'window'); reloaded when the screen size changes or the
 * profile is saved.
 */
@Composable
private fun VirtualPadLayer(controller: StreamController, skin: PadSkin) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth.value.toDouble()
        val height = maxHeight.value.toDouble()
        val version = controller.padVersion
        val layout = remember(width, height, version) { controller.padLayout(width, height) }
        LaunchedEffect(layout) { controller.usePadLayout(layout) }
        val swipe = controller.padSwipe
        VirtualPadOverlay(
            layout = layout,
            joystickMode = controller.padJoystickMode,
            looping = controller.padLooping,
            latched = controller.padLatched,
            swipeAim = swipe.sensitivity > 0 && controller.swipeAimGate,
            onPressIn = controller::padPressIn,
            onPressOut = controller::padPressOut,
            onStick = controller::padStick,
            onStickPress = controller::padStickPress,
            onSwipe = controller::padSwipeMove,
            onSwipeEnd = controller::padSwipeEnd,
            skin = skin,
        )
    }
}

/** The rail's buttons, wired to the controller (settings writes, session calls). */
private class ControllerRailActions(
    private val controller: StreamController,
    private val toggleMic: (Boolean) -> Unit,
) : RailActions {
    override fun close() = controller.closeRail()
    override fun setInputMode(mode: StreamInputMode) = controller.switchInputMode(mode)
    override fun editVirtualGamepad() = controller.openPadEditor()
    override fun setMouseSensitivity(value: Float) = controller.setMouseSensitivity(value)
    override fun setKeyboard(open: Boolean) {
        controller.gfnKeyboardOpen = open
    }
    override fun setVibration(enabled: Boolean) = controller.setVibration(enabled)
    override fun setMic(enabled: Boolean) = toggleMic(enabled)
    override fun setVolume(value: Float) = controller.setVolume(value)
    override fun setShowPerf(enabled: Boolean) {
        controller.showPerf = enabled
    }
    override fun setCoverControls(enabled: Boolean) = controller.setCoverControls(enabled)
    override fun setScreenPosition(position: ScreenPosition) = controller.setScreenPosition(position)
    override fun setFsr(enabled: Boolean) = controller.setFsr(enabled)
    override fun cycleStreamSetting(id: StreamSettingId) = controller.cycleStreamSetting(id)
    override fun resetStreamSettings() = controller.resetStreamSettings()
    override fun selectTab(tab: RailTab) {
        controller.railTab = tab
    }
    override fun pressNexus() = controller.pressNexus()
    override fun disconnect() = controller.disconnect()
}
