package com.xstreaming.stream.ui

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import com.xstreaming.R
import com.xstreaming.core.ui.PadSkin
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.SessionTimePosition
import com.xstreaming.core.ui.requestFocusSafely
import com.xstreaming.gamepad.model.GamepadLayout
import com.xstreaming.stream.StreamGameSettings
import com.xstreaming.stream.StreamSettingId
import com.xstreaming.stream.StreamSettingRows
import com.xstreaming.stream.StreamPhase
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.ui.video.StreamVideoView
import kotlinx.coroutines.delay

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun StreamScreen(
    controller: StreamController,
    onExit: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val perf by controller.perf.collectAsState()
    val settings by controller.settings.collectAsState()
    val layout by controller.padLayout.collectAsState()
    val showPerf by controller.showPerf.collectAsState()
    val micOn by controller.micOn.collectAsState()
    val volume by controller.volume.collectAsState()
    val looping by controller.loopingButtons.collectAsState()
    val latched by controller.latchedButtons.collectAsState()
    val mouseSensitivity by controller.mouseSensitivity.collectAsState()
    val swipeAim by controller.swipeAim.collectAsState()
    val inputMode by controller.inputMode.collectAsState()
    val keyboardOpen by controller.keyboardOpen.collectAsState()
    val editingPad by controller.editingPad.collectAsState()
    val activePadProfile by controller.activePadProfile.collectAsState()
    val padProfiles by controller.padProfiles.collectAsState()
    val coverAvailable by controller.coverAvailable.collectAsState()
    val coverOn by controller.coverOn.collectAsState()
    val prompt by controller.prompt.collectAsState()
    val remainingSeconds by controller.remainingSeconds.collectAsState()
    val screenPosition by controller.screenPosition.collectAsState()
    val fsr by controller.fsr.collectAsState()
    val gameSettings by controller.gameSettings.collectAsState()
    val railTab by controller.railTab.collectAsState()

    var railOpen by remember { mutableStateOf(false) }
    var railAutoFocus by remember { mutableStateOf(false) }
    var quitConfirmOpen by remember { mutableStateOf(false) }
    var streamAspect by remember { mutableFloatStateOf(16f / 9f) }

    val focusRequester = remember { FocusRequester() }
    val showExit = prompt == null && (state.phase == StreamPhase.ENDED || state.phase == StreamPhase.FAILED)

    LaunchedEffect(Unit) {
        controller.start()
        focusRequester.requestFocusSafely("stream-root")
    }
    LaunchedEffect(railOpen, editingPad, quitConfirmOpen, prompt, showExit) {
        if (!railOpen && !editingPad && !quitConfirmOpen && prompt == null && !showExit) {
            focusRequester.requestFocusSafely("stream-root-return")
        }
    }
    DisposableEffect(Unit) {
        onDispose { controller.release() }
    }

    val openMenuFromController = {
        if (!editingPad && prompt == null && !showExit && !quitConfirmOpen) {
            railAutoFocus = true
            railOpen = !railOpen
        }
    }

    BackHandler(enabled = true) {
        when {
            editingPad -> controller.closePadEditor()
            prompt != null -> prompt?.dismiss?.invoke()
            quitConfirmOpen -> quitConfirmOpen = false
            railOpen -> railOpen = false
            showExit -> {
                controller.disconnect()
                onExit()
            }
            else -> quitConfirmOpen = true
        }
    }

    val context = LocalContext.current
    val touchSlop = remember(context) { ViewConfiguration.get(context).scaledTouchSlop }
    val isGfn = controller.isGfn
    val connected = state.phase == StreamPhase.CONNECTED

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Palette.black)
            .focusRequester(focusRequester)
            .focusTarget()
            .pointerInteropFilter { event -> controller.onGenericMotion(event) }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == KeyEvent.ACTION_UP &&
                    (native.keyCode == KeyEvent.KEYCODE_BACK || native.keyCode == KeyEvent.KEYCODE_ESCAPE)
                ) {
                    return@onPreviewKeyEvent false
                }
                if (railOpen || editingPad || quitConfirmOpen || prompt != null || showExit) {
                    return@onPreviewKeyEvent false
                }
                controller.onKeyEvent(native, openMenuFromController)
            },
    ) {
        val density = LocalDensity.current
        val surfaceWidthDp = maxWidth.value.toDouble()
        val surfaceHeightDp = maxHeight.value.toDouble()
        val surfaceWidthPx = with(density) { maxWidth.toPx() }
        val surfaceHeightPx = with(density) { maxHeight.toPx() }
        LaunchedEffect(surfaceWidthDp, surfaceHeightDp) {
            controller.setSurfaceSize(surfaceWidthDp, surfaceHeightDp)
        }

        val resolvedLayout = remember(layout, surfaceWidthDp, surfaceHeightDp) {
            GamepadLayout.resolve(layout, surfaceWidthDp, surfaceHeightDp)
        }

        AndroidView(
            factory = { ctx ->
                StreamVideoView(
                    context = ctx,
                    eglContext = controller.eglContext,
                    onFirstFrame = controller::onFirstFrameRendered,
                    onFrameRendered = controller::onFrameRendered,
                    onFrameSize = { w, h -> if (w > 0 && h > 0) streamAspect = w / h.toFloat() },
                ).also { controller.attachVideoSink(it) }
            },
            update = { view ->
                view.setScreenPosition(screenPosition)
                view.setFsr(fsr, settings.fsrDisplayOptions)
                view.setPreferredFps(if (isGfn) settings.gfnFps.toInt() else 0)
            },
            onRelease = { view ->
                controller.attachVideoSink(null)
                view.release()
            },
            modifier = Modifier.fillMaxSize(),
        )

        val videoRect = remember(surfaceWidthPx, surfaceHeightPx, screenPosition, streamAspect) {
            resolveVideoRect(surfaceWidthPx, surfaceHeightPx, screenPosition, streamAspect)
        }
        val touchEnabled = connected && !editingPad && !railOpen && prompt == null && !quitConfirmOpen &&
            (inputMode == StreamInputMode.TOUCH || (!isGfn && inputMode == StreamInputMode.MOUSE))
        NativeTouchLayer(
            enabled = touchEnabled,
            isGfn = isGfn,
            videoRect = videoRect,
            touchSlop = touchSlop,
            onTouch = controller::onTouchFrame,
            onMouseMove = controller::onMouseMove,
            onMouseButton = controller::onMouseButton,
            onMouseWheel = controller::onMouseWheel,
        )
        MouseTrackpadLayer(
            enabled = connected && !editingPad && !railOpen && prompt == null && !quitConfirmOpen &&
                isGfn && inputMode == StreamInputMode.MOUSE,
            sensitivity = mouseSensitivity,
            touchSlop = touchSlop,
            onMove = controller::onMouseMove,
            onButton = controller::onMouseButton,
            onWheel = controller::onMouseWheel,
        )
        if (connected && !editingPad && inputMode == StreamInputMode.GAMEPAD) {
            val padSkin = PadSkin.fromKey(settings.padSkin)
            VirtualPadOverlay(
                layout = resolvedLayout,
                joystickMode = controller.joystickMode(),
                looping = looping,
                latched = latched,
                swipeAim = swipeAim,
                skin = padSkin,
                onPressIn = controller::onVirtualPressIn,
                onPressOut = controller::onVirtualPressOut,
                onStick = controller::onVirtualStick,
                onStickPress = controller::onVirtualStickPress,
                onSwipe = controller::onSwipeAim,
                onSwipeEnd = controller::onSwipeAimEnd,
            )
        }

        if (connected && showPerf && !editingPad) {
            PerfOverlay(perf)
        }

        val sessionTimePosition = SessionTimePosition.resolve(settings.sessionTimePosition)
        if (connected && !editingPad && sessionTimePosition != SessionTimePosition.OFF) {
            remainingSeconds?.let { remaining ->
                if (remaining > 0) SessionTimerChip(remaining, sessionTimePosition)
            }
        }
        if (connected && !editingPad && !railOpen) {
            MenuButton(
                onTap = {
                    railAutoFocus = false
                    railOpen = true
                },
                onLongPress = { controller.pressNexus() },
                modifier = Modifier.align(Alignment.TopStart),
            )
        }

        if (connected && !editingPad && isGfn && inputMode == StreamInputMode.TOUCH && keyboardOpen) {
            GfnVirtualKeyboard(
                onKey = controller::onGfnKeyboardKey,
                onClose = { controller.setKeyboardOpen(false) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        if (!connected && !showExit) {
            ConnectingOverlay(
                state = state,
                isGfn = isGfn,
                onCancel = {
                    controller.disconnect()
                    onExit()
                },
                onOpenMenu = {
                    railAutoFocus = false
                    railOpen = true
                },
            )
        }

        if (railOpen) {
            StreamControlRail(
                state = RailState(
                    connected = connected,
                    isGfn = isGfn,
                    inputMode = inputMode,
                    keyboardOpen = keyboardOpen,
                    mouseSensitivity = mouseSensitivity,
                    vibration = settings.vibration,
                    showMic = !isGfn && controller.micAvailable,
                    micOn = micOn,
                    volume = volume,
                    showPerf = showPerf,
                    coverAvailable = coverAvailable,
                    coverOn = coverOn,
                    screenPosition = screenPosition,
                    fsr = fsr,
                    tab = railTab,
                    streamSettings = StreamSettingRows.rowsFor(isGfn, settings, gameSettings),
                    streamSettingsCustom = StreamSettingRows.hasCustom(isGfn, gameSettings),
                ),
                actions = remember(controller) {
                    ControllerRailActions(controller, closeRail = { railOpen = false }, onExit = onExit)
                },
                autoFocus = railAutoFocus,
            )
        }

        if (editingPad) {
            val padSkin = PadSkin.fromKey(settings.padSkin)
            PadEditorOverlay(
                layout = resolvedLayout,
                surfaceWidth = surfaceWidthDp,
                surfaceHeight = surfaceHeightDp,
                isGfn = isGfn,
                profileName = activePadProfile,
                profiles = padProfiles,
                joystickMode = controller.joystickMode(),
                swipeAim = swipeAim,
                skin = padSkin,
                onSelectProfile = controller::selectPadProfile,
                onCreateProfile = controller::createPadProfile,
                onDeleteProfile = controller::deletePadProfile,
                onJoystickMode = controller::setJoystickMode,
                onSwipeAim = controller::setSwipeAim,
                onSave = controller::savePadLayout,
                onReset = controller::resetPadProfile,
                onClose = controller::closePadEditor,
            )
        }

        prompt?.let { active ->
            PromptDialog(
                prompt = active,
                onConfirm = { value ->
                    controller.dismissPrompt()
                    active.onConfirm(value)
                },
                onDismiss = {
                    controller.dismissPrompt()
                    active.dismiss()
                },
            )
        }

        if (quitConfirmOpen) {
            QuitConfirmDialog(
                onConfirm = {
                    quitConfirmOpen = false
                    controller.disconnect()
                    onExit()
                },
                onDismiss = { quitConfirmOpen = false },
            )
        }

        if (showExit) {
            ExitOverlay(
                state = state,
                onRetry = { controller.retry() },
                onExit = {
                    controller.disconnect()
                    onExit()
                },
            )
        }
    }

    RemainingTimeEffect(remainingSeconds) { text -> controller.announce(text) }
}

private class ControllerRailActions(
    private val controller: StreamController,
    private val closeRail: () -> Unit,
    private val onExit: () -> Unit,
) : RailActions {
    override fun close() = closeRail()
    override fun setInputMode(mode: StreamInputMode) = controller.setInputMode(mode)
    override fun editVirtualGamepad() {
        closeRail()
        controller.openPadEditor()
    }
    override fun resetVirtualGamepad() = controller.resetPadProfile()
    override fun setMouseSensitivity(value: Float) = controller.setMouseSensitivity(value)
    override fun setKeyboard(open: Boolean) {
        controller.setKeyboardOpen(open)
        if (open) closeRail()
    }
    override fun setVibration(enabled: Boolean) = controller.setVibration(enabled)
    override fun setMic(enabled: Boolean) = controller.setMicOn(enabled)
    override fun setVolume(value: Float) = controller.setVolume(value)
    override fun setShowPerf(enabled: Boolean) = controller.setShowPerf(enabled)
    override fun setCoverControls(enabled: Boolean) = controller.setCoverControls(enabled)
    override fun setScreenPosition(position: ScreenPosition) = controller.setScreenPosition(position)
    override fun setFsr(enabled: Boolean) = controller.setFsr(enabled)
    override fun cycleStreamSetting(id: StreamSettingId) = controller.cycleStreamSetting(id)
    override fun resetStreamSettings() = controller.resetStreamSettings()
    override fun selectTab(tab: RailTab) = controller.selectRailTab(tab)
    override fun pressNexus() = controller.pressNexus()
    override fun disconnect() {
        closeRail()
        controller.disconnect()
        onExit()
    }
}

@Composable
private fun RemainingTimeEffect(remainingSeconds: Int?, onWarn: (String) -> Unit) {
    var fired by remember { mutableStateOf(emptySet<Int>()) }
    val warnFive = stringResource(R.string.stream_time_warn_5m)
    val warnOne = stringResource(R.string.stream_time_warn_1m)
    LaunchedEffect(remainingSeconds) {
        val left = remainingSeconds ?: return@LaunchedEffect
        val threshold = GameTimeWarnings.check(left, fired) ?: return@LaunchedEffect
        fired = fired + threshold
        onWarn(if (threshold >= 300) warnFive else warnOne)
    }
}

@Composable
internal fun rememberMenuPress(
    onTap: () -> Unit,
    onLongPress: () -> Unit,
): MenuLongPress {
    var held by remember { mutableLongStateOf(0L) }
    val machine = remember(onTap, onLongPress) {
        MenuLongPress(onLongPress = onLongPress, onTap = onTap)
    }
    LaunchedEffect(held) {
        if (held <= 0L) return@LaunchedEffect
        delay(1000L)
        machine.tick(System.currentTimeMillis())
    }
    return remember(machine) {
        object {
            fun down(now: Long) {
                held = now
                machine.down(now)
            }
            fun up(now: Long) {
                held = 0L
                machine.up(now)
            }
            fun cancel() {
                held = 0L
                machine.cancel()
            }
        }
    }.let {
        MenuLongPress(
            onLongPress = onLongPress,
            onTap = onTap,
        )
    }
}

internal fun resolveStreamTitle(
    titleId: String,
    overrideTitle: String?,
    cachedTitle: String?,
    fallback: String,
): String = listOfNotNull(overrideTitle, cachedTitle, titleId.takeIf { it.isNotEmpty() }, fallback)
    .first { it.isNotBlank() }

internal fun connectMessageRes(state: StreamState): Int = when (state.phase) {
    StreamPhase.AUTHENTICATING -> R.string.stream_stage_auth
    StreamPhase.PROVISIONING -> R.string.stream_stage_provisioning
    StreamPhase.QUEUED -> R.string.stream_stage_queue
    StreamPhase.NEGOTIATING -> R.string.stream_stage_offer
    StreamPhase.CONNECTING_ICE -> R.string.stream_stage_ice
    StreamPhase.WAITING_MEDIA, StreamPhase.CONNECTED -> R.string.stream_stage_media
    StreamPhase.RECONNECTING -> R.string.stream_reconnecting
    StreamPhase.FAILED, StreamPhase.ENDED -> R.string.stream_connecting
}
