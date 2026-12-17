package com.xstreaming.stream.ui

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xstreaming.R
import com.xstreaming.app.AppContainer
import com.xstreaming.core.ui.DisplayRefresh
import com.xstreaming.core.ui.SessionTimePosition
import com.xstreaming.gamepad.model.ButtonConfig
import com.xstreaming.gamepad.model.GamepadLayout
import com.xstreaming.gamepad.model.GamepadProfileStore
import com.xstreaming.gamepad.model.SwipeConfig
import com.xstreaming.gamepad.ui.CoverDisplay
import com.xstreaming.gamepad.ui.CoverGamepadBus
import com.xstreaming.gamepad.ui.GamepadEditorResult
import com.xstreaming.gamepad.ui.saveEditorResult
import com.xstreaming.input.GamepadButtons
import com.xstreaming.input.GamepadFrame
import com.xstreaming.input.GamepadRumble
import com.xstreaming.input.KeyInput
import com.xstreaming.input.PointerInput
import com.xstreaming.settings.Settings
import com.xstreaming.stream.RumbleMotors
import com.xstreaming.stream.StreamGameSettingsStore
import com.xstreaming.stream.StreamSettingId
import com.xstreaming.stream.StreamSettingRow
import com.xstreaming.stream.StreamSettingRows
import com.xstreaming.stream.gfn.GfnCodecSupport
import com.xstreaming.stream.SessionTimerKind
import com.xstreaming.stream.StreamPrompt
import com.xstreaming.stream.StreamRequest
import com.xstreaming.stream.StreamSession
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.StreamTrace
import com.xstreaming.stream.StreamStats
import com.xstreaming.stream.TouchPointerEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A dialog the screen shows that is not a service prompt. */
sealed class StreamNotice {
    /** The session could not start; [retryable] offers Retry next to leaving. */
    data class ConnectFailed(val title: String, val message: String, val retryable: Boolean) : StreamNotice()

    /** Simple notice with one button (e.g. the microphone could not open). */
    data class Info(val title: String, val message: String) : StreamNotice()

    /** Offer to exempt the app from battery optimisation (once per stream). */
    object BatteryOptimization : StreamNotice()
}

/** An external HTTP/HTTPS page currently open in the in-app WebView overlay. */
internal data class ActiveWebUrl(val url: String, val title: String = "")

/**
 * Everything the stream screen does that is not drawing: the session's life,
 * the keep-alive service, background muting and anti-idle, rumble, service
 * prompts, game-time warnings and the settings the control rail changes.
 * Port of the non-visual half of pages/native-stream/index.tsx.
 *
 * Owned by the composition (remember + DisposableEffect); main thread only.
 * [activity] is used for strings and toasts in the user's locale.
 */
internal class StreamController(
    private val container: AppContainer,
    val request: StreamRequest,
    private val activity: Activity,
    private val isTelevision: Boolean,
    private val onExit: () -> Unit,
) {
    val isGfn: Boolean = request is StreamRequest.Gfn

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val keepAlive = StreamKeepAliveBridge(activity)
    private val wifiLock = StreamWifiLock(activity)
    private val rumbleOut = GamepadRumble(activity)

    var session by mutableStateOf<StreamSession?>(null)
        private set
    var state by mutableStateOf<StreamState>(StreamState.Idle)
        private set
    var stats by mutableStateOf<StreamStats?>(null)
        private set
    var micAvailable by mutableStateOf(false)
        private set

    /** True once the stream has been live; failures after that leave the screen. */
    var everConnected by mutableStateOf(false)
        private set

    var railOpen by mutableStateOf(false)
        private set

    /** The rail was opened from a controller or keyboard: start D-pad focus on it. */
    var railOpenedByKeys by mutableStateOf(false)
        private set

    /** The control rail's last-used tab: kept for this stream session, not across launches. */
    var railTab by mutableStateOf(RailTab.INPUT)
    var inputMode by mutableStateOf(StreamInputMode.OFF)
        private set
    var showPerf by mutableStateOf(false)

    /** GFN on-screen keyboard shown (Native touch only). */
    var gfnKeyboardOpen by mutableStateOf(false)

    /** Shift/Ctrl/Alt/Win latch shared by the GFN keyboard and the profile's key buttons. */
    val gfnKeys = GfnKeyLatch { vk, modifiers, down -> sendVirtualKey(vk, modifiers, down) }
    var micOn by mutableStateOf(false)
        private set

    /** Service prompts waiting to be shown, the first one on screen. */
    val prompts = mutableStateListOf<StreamPrompt>()
    /** External page open in the in-app WebView overlay (gacha/wish history etc.). */
    var activeWebUrl by mutableStateOf<ActiveWebUrl?>(null)
        private set
    var notice by mutableStateOf<StreamNotice?>(null)
        private set

    /** Minutes left, while the game-time banner shows. */
    var gameTimeBannerMinutes by mutableStateOf<Int?>(null)
        private set

    /** What the HUD session clock shows now; null before the first connect or with the setting off. */
    var sessionClockDisplay by mutableStateOf<SessionClockDisplay?>(null)
        private set

    /** The banner for a GeForce NOW timer warning (session limit, idle timeout), while it shows. */
    var timerBanner by mutableStateOf<SessionTimerBanner?>(null)
        private set

    var inForeground by mutableStateOf(true)
        private set
    private var backgroundMuted = false
    private var batteryPromptShown = false
    private var exited = false

    private var sessionJobs: Job? = null
    private var antiIdleJob: Job? = null
    private var bannerJob: Job? = null
    private var timerBannerJob: Job? = null
    private var readyNotified = false
    /** The connecting notification stays up from WebRTC connect until the session timer starts (the ad gap). */
    private var holdingConnecting = false
    private var readyFallbackJob: Job? = null
    private var lastTimerBannerKind: SessionTimerKind? = null
    private var lastTimerBannerAtMs = 0L
    private val sessionClock = SessionClock()
    private var menuJob: Job? = null
    private val gameTime = GameTimeWarnings()
    private val menuLongPress = MenuLongPress()
    private var menuDown = false
    private val lastSent = HashMap<Int, GamepadFrame>()

    /** The latest frame of each physical controller (merged with the on-screen pad for pad 0). */
    private val physical = HashMap<Int, GamepadFrame>()

    // ---- on-screen virtual gamepad (S9's profiles and editor) ----

    private val padStore = GamepadProfileStore(container.keyValueStore)

    /** RN gameProfileKey: per game and per service; '' means the default profile. */
    val gameProfileKey: String = when (request) {
        is StreamRequest.Gfn -> if (request.appId.isNotEmpty()) "gfn:${request.appId}" else ""
        is StreamRequest.XcloudCloud -> if (request.titleId.isNotEmpty()) "xcloud:${request.titleId}" else ""
        is StreamRequest.XcloudHome -> if (request.serverId.isNotEmpty()) "xcloud:${request.serverId}" else ""
    }

    /** This game's own touch-controller profile, made from the default on its first launch. */
    val padProfile: String = runCatching { padStore.ensureGameProfile(gameProfileKey) }
        .getOrDefault(GamepadProfileStore.DEFAULT_PROFILE)
    val padProfileStore: GamepadProfileStore get() = padStore

    /** The input mode chosen per game (restored in [start], saved when the player changes it). */
    private val inputModeStore = StreamInputModeStore(container.keyValueStore)

    // ---- per-game stream settings (side panel, display tab) ----

    private val gameSettingsStore = StreamGameSettingsStore(container.keyValueStore)
    private val gfnCodecs: List<String> by lazy { GfnCodecSupport.offeredHere(settings.gfnCodec) }

    /** Bumped on every change so the panel re-reads the stored per-game values. */
    var gameSettingsVersion by mutableStateOf(0)
        private set

    /** The panel's rows: this game's own values over the app-wide defaults (they apply from the next launch). */
    fun streamSettingRows(autoLabel: String): List<StreamSettingRow> {
        gameSettingsVersion // read so a change recomposes the panel
        if (gameProfileKey.isEmpty()) return emptyList()
        return StreamSettingRows.rows(isGfn, gameSettingsStore.effective(settings, gameProfileKey), gfnCodecs, autoLabel)
    }

    val hasGameStreamSettings: Boolean
        get() {
            gameSettingsVersion
            return !gameSettingsStore.get(gameProfileKey).isEmpty
        }

    /** The player tapped a stream setting: its next value is stored for this game. The running stream keeps its own. */
    fun cycleStreamSetting(id: StreamSettingId) {
        if (gameProfileKey.isEmpty()) return
        val effective = gameSettingsStore.effective(settings, gameProfileKey)
        val stored = gameSettingsStore.get(gameProfileKey)
        gameSettingsStore.put(gameProfileKey, StreamSettingRows.cycle(id, effective, stored, gfnCodecs))
        gameSettingsVersion++
        toast(activity.getString(R.string.stream_settings_next_launch))
    }

    /** Back to the app-wide defaults for this game. */
    fun resetStreamSettings() {
        gameSettingsStore.clear(gameProfileKey)
        gameSettingsVersion++
    }

    /** Bumped whenever the profile's layout is saved or reset, so the overlay reloads it. */
    var padVersion by mutableStateOf(0)
        private set
    var padJoystickMode by mutableStateOf(1)
        private set
    var padSwipe by mutableStateOf(SwipeConfig())
        private set
    var padLooping by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Toggle-hold buttons latched on now (every skin draws them lit). */
    var padLatched by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Swipe-aim's activation (always / while LT or LB held) is met now. */
    var swipeAimGate by mutableStateOf(false)
        private set
    var padEditorOpen by mutableStateOf(false)
        private set

    // ---- foldable cover screen (RN CoverDisplayManager + coverGamepadBus) ----

    /** The cover display can show our buttons now (device unfolded): the rail offers the toggle. */
    var coverAvailable by mutableStateOf(false)
        private set

    /** The cover buttons are on the outer display now. */
    var coverPresented by mutableStateOf(false)
        private set

    /** The player turned the cover off from the rail: no auto-present until they turn it on. */
    private var coverHidden = false

    /** Cover buttons reach the game (a stream is connected). */
    private var coverLive = false
    private var virtualFrame: GamepadFrame? = null
    private val padHandler = Handler(Looper.getMainLooper())
    private val pad = VirtualPadEngine(
        timers = { delayMs, block ->
            val runnable = Runnable(block)
            padHandler.postDelayed(runnable, delayMs)
            PadCancellable { padHandler.removeCallbacks(runnable) }
        },
        onFrame = { frame ->
            // Cover buttons press the same pad, also while the on-screen pad is hidden.
            virtualFrame = if ((inputMode == StreamInputMode.GAMEPAD || coverPresented) && !padEditorOpen) frame else null
            flushPad(0)
        },
        haptic = { ms -> buzz(ms) },
    ).also {
        it.vibration = true
        it.onLooping = { names -> padLooping = names }
        it.onLatched = { names -> padLatched = names }
        it.onSwipeGate = { gate -> swipeAimGate = gate }
    }

    /** Called by the input router when the rail opens/closes so it can drop held input. */
    var onInputReset: (() -> Unit)? = null

    val settings: Settings get() = container.settings.settings.value

    /**
     * The frame rate to ask the display for: a GeForce NOW stream above 60 fps (a 120 fps stream
     * needs a 120 Hz panel); 0 for none. Fixed for the stream, read once at [start].
     */
    val targetFrameRate: Float by lazy {
        // The frame rate this game launched with (its own choice, else the app-wide one).
        val fps = gameSettingsStore.effective(settings, gameProfileKey).gfnFps
        if (isGfn && fps > DisplayRefresh.HINT_ABOVE_FPS) fps.toFloat() else 0f
    }

    /** Whether game input should go to the session now. */
    val inputActive: Boolean
        get() = state == StreamState.Streaming && !railOpen && prompts.isEmpty() && notice == null &&
            inForeground && !padEditorOpen && activeWebUrl == null

    init {
        refreshPadConfig()
    }

    fun start() {
        // The mode this game was last played in; a game with no stored choice keeps the default.
        applyInputMode(StreamInputModeStore.restore(inputModeStore.get(gameProfileKey), isGfn))
        if (targetFrameRate > 0f) {
            val asked = DisplayRefresh.apply(activity.window, activity, targetFrameRate)
            StreamTrace.step(request, "display: asked for a refresh rate for ${targetFrameRate.toInt()} fps: $asked")
        }
        keepAlive.attach(activity, Runnable { scope.launch { disconnect() } })
        if (!isTelevision) {
            CoverDisplay.watch()
            scope.launch { CoverDisplay.status.collect { onCoverStatus(it) } }
            scope.launch {
                CoverDisplay.presented.collect { shown ->
                    coverPresented = shown
                    // Held cover buttons must not stay down once the cover is gone.
                    if (!shown && inputMode != StreamInputMode.GAMEPAD) pad.reset()
                }
            }
        }
        scope.launch {
            while (true) {
                delay(1_000)
                checkGameTime()
                tickSessionClock()
            }
        }
        startSession()
    }

    private fun startSession() {
        StreamTrace.step(request, "screen: start session")
        val created = try {
            container.streams.create(request)
        } catch (e: Exception) {
            notice = StreamNotice.ConnectFailed(
                activity.getString(R.string.stream_warning),
                e.message ?: activity.getString(R.string.stream_failed_to_connect),
                retryable = true,
            )
            return
        }
        session = created
        // Started from the background (e.g. a notification action): silent from the first sound.
        if (!inForeground && !isTelevision && settings.backgroundMute) {
            backgroundMuted = true
            applyVolume()
        }
        val jobs = SupervisorJob(scope.coroutineContext[Job])
        sessionJobs = jobs
        val sessionScope = CoroutineScope(scope.coroutineContext + jobs)
        sessionScope.launch { created.state.collect { onState(created, it) } }
        sessionScope.launch { created.stats.collect { stats = it } }
        sessionScope.launch { created.micAvailable.collect { micAvailable = it } }
        sessionScope.launch { created.rumbleMotors.collect { onRumble(it) } }
        sessionScope.launch { created.prompts.collect { onPrompt(it) } }
        sessionScope.launch {
            try {
                created.start()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (state !is StreamState.Failed && state !is StreamState.Ended) {
                    onState(created, StreamState.Failed(e.message ?: "", retryable = true))
                }
            }
        }
    }

    private fun onState(owner: StreamSession, next: StreamState) {
        if (owner !== session) return
        val previous = state
        state = next
        // A queue position changes every few seconds; the session logs those itself, once each.
        if (next !is StreamState.Queued || previous !is StreamState.Queued) {
            StreamTrace.step(request, "state ${StreamTrace.describe(next)}")
        }
        when (next) {
            is StreamState.Connecting -> if (!isGfn && !isTelevision && previous !is StreamState.Connecting && previous !is StreamState.Queued && !everConnected) {
                // GFN runs its own queue keep-alive; xCloud's starts here (RN "Connecting...").
                keepAlive.start(
                    request.title.ifEmpty { activity.getString(R.string.stream_connecting) },
                    activity.getString(R.string.stream_connecting),
                    activity.getString(R.string.stream_disconnect),
                )
            }
            is StreamState.Queued -> if (!isGfn && !isTelevision && !everConnected) {
                // xCloud's queue wait, in the connecting notification (GFN's session does its own).
                val position = next.position
                val eta = next.etaSeconds?.let { (it + 59) / 60 }
                val text = when {
                    position != null && eta != null -> activity.getString(R.string.stream_queue_notify_position, position, eta)
                    position != null -> activity.getString(R.string.stream_queue_notify_position_only, position)
                    eta != null -> activity.getString(R.string.stream_queue_notify_eta, eta)
                    else -> activity.getString(R.string.stream_queue_notify_waiting)
                }
                keepAlive.update(
                    request.title.ifEmpty { activity.getString(R.string.stream_connecting) },
                    text,
                    activity.getString(R.string.stream_disconnect),
                )
            }
            StreamState.Streaming -> if (previous != StreamState.Streaming) onConnected(owner)
            is StreamState.Failed -> onFailed(next)
            is StreamState.Ended -> onEnded()
            else -> Unit
        }
    }

    private fun onConnected(owner: StreamSession) {
        val first = !everConnected
        everConnected = true
        wifiLock.acquire()
        // Connected while the app is in the background: mute from the first sound, not only
        // once the keep-alive is promoted (that waits for the session timer).
        if (!inForeground && !isTelevision && settings.backgroundMute) backgroundMuted = true
        applyVolume()
        if (first) {
            toast(activity.getString(R.string.stream_connected))
            if (settings.coop) {
                scope.launch {
                    delay(3_000)
                    toast(activity.getString(R.string.stream_coop_tips))
                }
            }
        }
        val hold = first && !isTelevision && !readyNotified
        if (hold) {
            // Keep the "Connecting..." notification through the ads (WebRTC is up, the session
            // timer is not): it is released by notifyReadyOnce.
            holdingConnecting = true
            keepAlive.update(
                request.title.ifEmpty { activity.getString(R.string.stream_connecting) },
                activity.getString(R.string.stream_connecting),
                activity.getString(R.string.stream_disconnect),
            )
            // The "ready" heads-up waits for the service to state the time left (which on a
            // free plan only happens after the ads); a stream that never does is announced anyway.
            readyFallbackJob?.cancel()
            readyFallbackJob = scope.launch {
                delay(READY_FALLBACK_MS)
                notifyReadyOnce("no time reported within ${READY_FALLBACK_MS / 1000}s")
            }
        } else {
            // Clean slate for the in-stream keep-alive.
            keepAlive.stop()
            if (!isTelevision) keepAlive.arm()
            // Connected while in the background: no ON_STOP will come to promote the service.
            if (!inForeground) promoteBackground()
        }
        // Cover-screen buttons follow this game's profile.
        if (first) runCatching { CoverGamepadBus.setLayout(padStore.coverLayout(padProfile)) }
        startCover()
        if (first && !isTelevision && !batteryPromptShown) {
            batteryPromptShown = true
            if (!keepAlive.isIgnoringBatteryOptimizations() && notice == null) {
                notice = StreamNotice.BatteryOptimization
            }
        }
        owner.requestKeyframe()
    }

    private fun onFailed(failure: StreamState.Failed) {
        tearDownBackground()
        if (everConnected) {
            toast(activity.getString(R.string.stream_reconnect_failed))
            exit()
            return
        }
        val base = when (request) {
            is StreamRequest.Gfn -> activity.getString(R.string.stream_gfn_launch_failed)
            is StreamRequest.XcloudHome -> activity.getString(R.string.stream_nat_failed)
            is StreamRequest.XcloudCloud -> activity.getString(R.string.stream_failed_to_connect)
        }
        val message = if (failure.message.isBlank() || failure.message == base) base else "$base\n\n${failure.message}"
        notice = StreamNotice.ConnectFailed(activity.getString(R.string.stream_warning), message, failure.retryable)
    }

    private fun onEnded() {
        tearDownBackground()
        if (notice is StreamNotice.ConnectFailed) return
        exit()
    }

    private fun tearDownBackground() {
        keepAlive.stop()
        stopAntiIdle()
        wifiLock.release()
        rumbleOut.stop()
    }

    // ---- notices ----

    fun dismissNotice() {
        val current = notice
        notice = null
        if (current is StreamNotice.ConnectFailed) exit()
    }

    fun retry() {
        notice = null
        stopSession()
        state = StreamState.Idle
        startSession()
    }

    fun acceptBatteryPrompt() {
        notice = null
        keepAlive.requestDisableBatteryOptimization()
    }

    // ---- prompts ----

    private fun onPrompt(prompt: StreamPrompt) {
        when (prompt) {
            is StreamPrompt.GameTime -> {
                val now = SystemClock.elapsedRealtime()
                gameTime.onReport(prompt.secondsLeft, prompt.active, now)
                sessionClock.onGameTime(prompt.secondsLeft, prompt.active, now)
                // The clock runs once the game is really playing (after any ads).
                if (prompt.active) notifyReadyOnce("game time running")
            }
            is StreamPrompt.SessionTimer -> {
                val now = SystemClock.elapsedRealtime()
                sessionClock.onSessionTimer(prompt.kind, prompt.secondsLeft, now)
                if (prompt.kind != SessionTimerKind.IDLE && prompt.secondsLeft != null) notifyReadyOnce("session time known")
                if (prompt.banner) {
                    showTimerBanner(prompt.kind, prompt.secondsLeft)
                } else if (prompt.kind != SessionTimerKind.IDLE && prompt.secondsLeft != null) {
                    // The session length GeForce NOW states after connecting is not a warning, but the
                    // time left is counted down here, so it gets the same banners at 10, 5 and 1
                    // minute(s) left that xCloud's game time gets (shown for GameTimeWarnings.VISIBLE_MS).
                    gameTime.onReport(prompt.secondsLeft, true, now)
                }
            }
            is StreamPrompt.MessageDialog, is StreamPrompt.TextInput -> {
                if (prompts.isEmpty() && activeWebUrl == null) releaseGameInput()
                prompts.add(prompt)
            }
            is StreamPrompt.ExternalUrl -> {
                if (activeWebUrl?.url == prompt.url ||
                    prompts.any { it is StreamPrompt.ExternalUrl && it.url == prompt.url }
                ) {
                    runCatching { prompt.respond(false) }
                    return
                }
                if (prompts.isEmpty() && activeWebUrl == null) releaseGameInput()
                prompts.add(prompt)
            }
        }
    }

    /** The player chose button [index] of the dialog on screen (or dismissed it: null). */
    fun answerMessage(prompt: StreamPrompt.MessageDialog, button: StreamPrompt.MessageDialog.Button?) {
        if (!prompts.remove(prompt)) return
        resumeGameInput()
        val result = button?.result ?: if (prompt.buttons.isEmpty()) prompt.defaultIndex else prompt.cancelIndex
        try {
            prompt.respond(result)
        } catch (_: Exception) {
        }
        if (button != null && button.label.uppercase().contains("QUIT")) {
            scope.launch {
                delay(500)
                disconnect()
            }
        }
    }

    fun answerText(prompt: StreamPrompt.TextInput, text: String?) {
        if (!prompts.remove(prompt)) return
        resumeGameInput()
        try {
            prompt.submit(text)
        } catch (_: Exception) {
        }
    }

    fun answerExternalUrl(prompt: StreamPrompt.ExternalUrl, open: Boolean) {
        if (!prompts.remove(prompt)) return
        try {
            prompt.respond(open)
        } catch (_: Exception) {
        }
        if (open) {
            activeWebUrl = ActiveWebUrl(prompt.url, prompt.title)
        } else if (activeWebUrl == null) {
            resumeGameInput()
        }
    }

    fun closeWebUrl() {
        if (activeWebUrl == null) return
        activeWebUrl = null
        resumeGameInput()
    }

    private fun cancelPrompts() {
        val pending = prompts.toList()
        prompts.clear()
        pending.forEach { p ->
            try {
                when (p) {
                    is StreamPrompt.MessageDialog -> p.respond(p.cancelIndex)
                    is StreamPrompt.TextInput -> p.submit(null)
                    is StreamPrompt.ExternalUrl -> p.respond(false)
                    is StreamPrompt.GameTime, is StreamPrompt.SessionTimer -> Unit
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun tickSessionClock() {
        sessionClockDisplay =
            if (SessionTimePosition.placement(settings.sessionTimePosition, statsShown = false) != null) {
                sessionClock.display(SystemClock.elapsedRealtime())
            } else {
                null
            }
    }

    /**
     * The "stream ready" heads-up, sent once per stream, only to a player who left the app: when
     * the service has told us how long the session lasts (GeForce NOW's SESSION_LENGTH_TIMER,
     * xCloud's running game time), not when WebRTC connects -- on a free xCloud plan that is
     * before the ads, and the game is not playable yet.
     */
    private fun notifyReadyOnce(reason: String) {
        if (readyNotified) return
        readyNotified = true
        readyFallbackJob?.cancel()
        releaseConnecting()
        if (isTelevision || inForeground) return
        StreamTrace.step(request, "ready notification ($reason)")
        keepAlive.notifyReady(
            request.title.ifEmpty { activity.getString(R.string.stream_connecting) },
            activity.getString(if (isGfn) R.string.gfn_ready_notify_body else R.string.stream_ready_body),
        )
    }

    /** Hands the held "Connecting..." notification over to the normal in-stream keep-alive. */
    private fun releaseConnecting() {
        if (!holdingConnecting) return
        holdingConnecting = false
        keepAlive.stop()
        if (!isTelevision) keepAlive.arm()
        if (!inForeground) promoteBackground()
    }

    /** A timer warning's banner; the same kind repeating within [TIMER_BANNER_DEBOUNCE_MS] is not shown again. */
    private fun showTimerBanner(kind: SessionTimerKind, secondsLeft: Long?) {
        val now = SystemClock.elapsedRealtime()
        if (kind == lastTimerBannerKind && now - lastTimerBannerAtMs < TIMER_BANNER_DEBOUNCE_MS) return
        lastTimerBannerKind = kind
        lastTimerBannerAtMs = now
        timerBanner = SessionClock.banner(kind, secondsLeft)
        timerBannerJob?.cancel()
        timerBannerJob = scope.launch {
            delay(GameTimeWarnings.VISIBLE_MS)
            timerBanner = null
        }
    }

    private fun checkGameTime() {
        val minutes = gameTime.check(SystemClock.elapsedRealtime()) ?: return
        gameTimeBannerMinutes = minutes
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(GameTimeWarnings.VISIBLE_MS)
            gameTimeBannerMinutes = null
        }
    }

    // ---- input ----

    /** Physical gamepad frames from the input router (all players). */
    fun onGamepadFrames(frames: List<GamepadFrame>) {
        val now = SystemClock.uptimeMillis()
        val down = frames.any { it.isPressed(GamepadButtons.MENU) }
        menuDown = down
        if (menuLongPress.update(down, now)) openRail(byKeys = true)
        if (down) {
            if (menuJob == null && !menuLongPress.suppressMenu) {
                menuJob = scope.launch {
                    delay(MENU_HOLD_MS)
                    menuJob = null
                    if (menuLongPress.update(menuDown, SystemClock.uptimeMillis())) openRail(byKeys = true)
                }
            }
        } else {
            menuJob?.cancel()
            menuJob = null
        }
        for (frame in frames) physical[frame.index] = frame
        for (frame in frames) flushPad(frame.index)
    }

    /** Sends pad [index] as the game should see it now, if it changed. */
    private fun flushPad(index: Int) {
        if (!inputActive) return
        val s = session ?: return
        var out = physical[index] ?: GamepadFrame(index = index)
        if (menuLongPress.suppressMenu) out = out.copy(buttons = out.buttons and GamepadButtons.MENU.inv())
        val virtual = virtualFrame
        if (index == 0 && virtual != null) out = mergeFrames(out, virtual)
        if (lastSent[index] != out) {
            lastSent[index] = out
            s.sendGamepad(out)
        }
    }

    // ---- virtual gamepad ----

    /** The player picked [mode] in the rail: switch to it and remember it for this game. */
    fun switchInputMode(mode: StreamInputMode) {
        if (mode == inputMode) return
        applyInputMode(mode)
        inputModeStore.put(gameProfileKey, mode)
    }

    private fun applyInputMode(mode: StreamInputMode) {
        if (mode == inputMode) return
        if (inputMode == StreamInputMode.GAMEPAD) pad.reset()
        if (inputMode == StreamInputMode.TOUCH) {
            // As the RN app: no latched Shift survives into another input mode.
            gfnKeyboardOpen = false
            gfnKeys.releaseAll()
        }
        inputMode = mode
        if (mode == StreamInputMode.GAMEPAD) refreshPadConfig()
    }

    /** The profile's layout for a play surface of [width] x [height] dp (RN Dimensions 'window'). */
    fun padLayout(width: Double, height: Double): List<ButtonConfig> =
        runCatching { GamepadLayout.resolve(padStore.layout(padProfile), width, height) }
            .getOrElse { GamepadLayout.buildDefault(width, height) }

    /** The layout on screen now: which buttons turbo, toggle-hold and run macros. */
    fun usePadLayout(layout: List<ButtonConfig>) = pad.setLayout(layout)

    fun padPressIn(name: String) = pad.pressIn(name)
    fun padPressOut(name: String) = pad.pressOut(name)
    fun padStick(right: Boolean, x: Float, y: Float) = pad.stick(right, x, y)
    fun padStickPress(right: Boolean, pressed: Boolean) = pad.stickPress(right, pressed)
    fun padSwipeMove(dx: Float, dy: Float) = pad.swipeMove(dx, dy)
    fun padSwipeEnd() = pad.swipeEnd()

    fun openPadEditor() {
        closeRail()
        pad.reset()
        padEditorOpen = true
    }

    fun closePadEditor() {
        padEditorOpen = false
    }

    fun savePadEditor(result: GamepadEditorResult) {
        runCatching { padStore.saveEditorResult(padProfile, result) }
        padSaved()
    }

    /** Throws away this game's customizations: its profile is made again from the default. */
    fun resetPadProfile() {
        if (gameProfileKey.isEmpty()) return
        runCatching {
            padStore.resetGameProfile(gameProfileKey)
            CoverGamepadBus.setLayout(padStore.coverLayout(padProfile))
        }
        padSaved()
    }

    private fun padSaved() {
        refreshPadConfig()
        padVersion++
        padEditorOpen = false
        inputMode = StreamInputMode.GAMEPAD
        inputModeStore.put(gameProfileKey, StreamInputMode.GAMEPAD)
    }

    private fun refreshPadConfig() {
        padJoystickMode = runCatching { if (padStore.joystickMode(padProfile) == 0) 0 else 1 }.getOrDefault(1)
        padSwipe = runCatching { padStore.swipeConfig(padProfile) }.getOrDefault(SwipeConfig())
        pad.deadZone = settings.deadZone
        pad.swipe = padSwipe
    }

    private fun buzz(ms: Long) {
        if (!settings.vibration) return
        try {
            val vibrator = activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    fun onKey(input: KeyInput) {
        if (inputActive) session?.sendKey(input)
    }

    fun onPointer(input: PointerInput) {
        if (inputActive) session?.sendPointer(input)
    }

    /** On-screen key (GFN): presses only while input goes to the game, releases always reach it. */
    private fun sendVirtualKey(vk: Int, modifiers: Int, down: Boolean) {
        if (down && !inputActive) return
        if (state == StreamState.Streaming) session?.sendVirtualKey(vk, modifiers, down)
    }

    /** A held key is let go because input moved away from the game: always reaches the session. */
    fun onKeyRelease(keyCode: Int) {
        if (state == StreamState.Streaming) session?.sendKey(KeyInput(keyCode, false))
    }

    /** Mouse buttons let go for the same reason. */
    fun onPointerRelease() {
        if (state == StreamState.Streaming) session?.sendPointer(PointerInput(buttons = 0))
    }

    /** Trackpad / touch overlay clean-up, sent even while the rail is open. */
    fun onPointerCleanup(input: PointerInput) {
        if (state == StreamState.Streaming) session?.sendPointer(input)
    }

    fun onTouchCleanup(events: List<TouchPointerEvent>) {
        if (events.isNotEmpty() && state == StreamState.Streaming) session?.sendTouch(events)
    }

    fun onTouch(events: List<TouchPointerEvent>) {
        if (events.isNotEmpty() && inputActive) session?.sendTouch(events)
    }

    /**
     * Lets go of every pad button the game sees (rail or dialog opened, focus
     * lost). The on-screen pad keeps its toggle-hold latches and loop macros
     * unless [keepLatches] is false; they reach the game again on [resumeGameInput].
     */
    private fun releaseGameInput(keepLatches: Boolean = true) {
        if (keepLatches) pad.releaseHeld() else pad.reset()
        physical.clear()
        val s = session
        if (s != null && state == StreamState.Streaming) {
            for (index in lastSent.keys.toList()) {
                val neutral = GamepadFrame(index = index)
                if (lastSent[index] != neutral) s.sendGamepad(neutral)
                lastSent[index] = neutral
            }
        }
        onInputReset?.invoke()
    }

    fun openRail(byKeys: Boolean = false) {
        if (railOpen || activeWebUrl != null) return
        railOpenedByKeys = byKeys
        railOpen = true
        releaseGameInput()
    }

    fun closeRail() {
        if (!railOpen) return
        railOpen = false
        menuLongPress.reset()
        onInputReset?.invoke()
        resumeGameInput()
    }

    /** Input is the game's again: send what the on-screen pad still holds (latches, loops). */
    private fun resumeGameInput() {
        if (inputActive) flushPad(0)
    }

    /** The window got focus back. */
    fun onFocusGained() = resumeGameInput()

    /** The window lost focus (a system dialog or shade): the release of held controls may never come. */
    fun onFocusLost() = releaseGameInput()

    fun toggleRail() = if (railOpen) closeRail() else openRail()

    fun pressNexus() {
        closeRail()
        val s = session ?: return
        if (state != StreamState.Streaming) return
        scope.launch {
            val base = lastSent[0] ?: GamepadFrame(index = 0)
            s.sendGamepad(base.copy(buttons = base.buttons or GamepadButtons.NEXUS))
            delay(NEXUS_PRESS_MS)
            s.sendGamepad(base)
            lastSent[0] = base
        }
    }

    // ---- foldable cover screen ----

    /** Connected: cover touches drive the pad; show the cover now if unfolded and the profile wants it. */
    private fun startCover() {
        if (isTelevision || coverLive) return
        coverLive = true
        coverHidden = false
        // Ignored while the rail, a dialog or the editor holds input, so a hold-toggle
        // button can't latch there and reach the game once input resumes.
        CoverGamepadBus.setHandlers(
            { name -> if (inputActive) padPressIn(name) },
            { name -> if (inputActive) padPressOut(name) },
        )
        CoverGamepadBus.setActive(true)
        onCoverStatus(CoverDisplay.status.value)
    }

    private fun stopCover() {
        if (!coverLive) return
        coverLive = false
        CoverGamepadBus.clearHandlers()
        CoverGamepadBus.setActive(false)
        CoverDisplay.dismiss()
    }

    /** Device opened / closed: auto-present the cover controls when unfolded during a game. */
    private fun onCoverStatus(status: CoverDisplay.Status) {
        coverAvailable = status == CoverDisplay.Status.AVAILABLE || status == CoverDisplay.Status.ACTIVE
        if (status == CoverDisplay.Status.AVAILABLE && coverLive && !coverHidden &&
            runCatching { padStore.coverEnabled(padProfile) }.getOrDefault(false)
        ) {
            CoverDisplay.present(activity)
        }
    }

    /** The rail's "Cover controls" toggle. */
    fun setCoverControls(enabled: Boolean) {
        if (enabled) {
            coverHidden = false
            CoverDisplay.present(activity)
        } else {
            coverHidden = true
            CoverDisplay.dismiss()
        }
    }

    // ---- settings from the rail ----

    fun setVibration(enabled: Boolean) {
        container.settings.update { it.copy(vibration = enabled) }
        if (!enabled) rumbleOut.stop()
    }

    fun setVolume(value: Float) {
        val volume = roundVolume(value)
        container.settings.update { it.copy(audioGain = volume.toDouble()) }
        applyVolume()
    }

    fun setMouseSensitivity(value: Float) {
        val sensitivity = roundMouseSensitivity(value)
        container.settings.update { it.copy(gfnMouseTrackpadSensitivity = sensitivity.toDouble()) }
    }

    fun setScreenPosition(position: ScreenPosition) {
        container.settings.update { it.copy(screenPosition = position.key) }
    }

    fun setFsr(enabled: Boolean) {
        container.settings.update { it.copy(fsr = enabled) }
    }

    private fun applyVolume() {
        val gain = if (backgroundMuted) 0f else settings.audioGain.toFloat().coerceIn(0f, 1f)
        session?.setAudioVolume(gain)
    }

    /** Turns the mic on/off; the screen asks for RECORD_AUDIO before turning it on. */
    fun setMic(enabled: Boolean) {
        val s = session ?: return
        scope.launch {
            val ok = try {
                s.setMicEnabled(enabled)
            } catch (_: Exception) {
                false
            }
            if (enabled && !ok) {
                micOn = false
                showMicFailed()
            } else {
                micOn = enabled && ok
            }
        }
    }

    fun showMicFailed() {
        notice = StreamNotice.Info(
            activity.getString(R.string.stream_warning),
            activity.getString(R.string.stream_mic_failed),
        )
    }

    // ---- rumble ----

    private fun onRumble(values: Map<Int, RumbleMotors>) {
        if (!settings.vibration) return
        // Every pad's rumble goes to the connected controllers, as in the RN app.
        fun pct(motor: (RumbleMotors) -> Float) =
            ((values.values.maxOfOrNull(motor) ?: 0f).coerceIn(0f, 1f) * 100f).roundToInt()
        val strongPct = pct { it.strong }
        val weakPct = pct { it.weak }
        val ltPct = pct { it.leftTrigger }
        val rtPct = pct { it.rightTrigger }
        if (strongPct <= 0 && weakPct <= 0 && ltPct <= 0 && rtPct <= 0) {
            rumbleOut.vibrate(0, 0, 0, 0, 0, 3)
        } else {
            // Held until the session reports the rumble over (it resets to 0).
            rumbleOut.vibrate(RUMBLE_MAX_MS, weakPct, strongPct, ltPct, rtPct, 3)
        }
    }

    // ---- foreground / background ----

    fun onForeground() {
        if (inForeground) return
        inForeground = true
        keepAlive.cancelReady()
        if (everConnected && state == StreamState.Streaming) keepAlive.demote()
        stopAntiIdle()
        if (backgroundMuted) {
            backgroundMuted = false
            applyVolume()
        }
        session?.requestKeyframe()
    }

    fun onBackground() {
        if (!inForeground) return
        inForeground = false
        releaseGameInput(keepLatches = false)
        if (isTelevision) {
            // Google TV: leaving the app (Home, another app) ends the stream and
            // frees the seat -- nobody is there to keep it for, and a notification
            // service is no use on a TV. This is ON_STOP, so a system overlay
            // (volume / input pickers) that only pauses the activity does not end it.
            StreamTrace.step(request, "screen: app backgrounded on TV; disconnecting")
            disconnect()
            return
        }
        promoteBackground()
    }

    /** Keeps the live session alive while the app is in the background (foreground service, anti-idle). */
    private fun promoteBackground() {
        // Never on TV: backgrounding there ends the stream instead (onBackground).
        if (isTelevision || state != StreamState.Streaming) return
        if (settings.backgroundMute) {
            backgroundMuted = true
            applyVolume()
        }
        val minutes = settings.antiIdleMaxMinutes.toInt()
        val deadline = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        keepAlive.promote(
            activity.getString(R.string.stream_background_title),
            activity.getString(if (deadline > 0) R.string.stream_background_anti_idle else R.string.stream_background_body),
            activity.getString(R.string.stream_disconnect),
            deadline,
        )
        if (deadline > 0) startAntiIdle(deadline)
    }

    private fun startAntiIdle(deadlineEpochMs: Long) {
        if (antiIdleJob != null) return
        antiIdleJob = scope.launch {
            while (true) {
                delay(ANTI_IDLE_INTERVAL_MS)
                if (System.currentTimeMillis() >= deadlineEpochMs) break
                antiIdleNudge(ANTI_IDLE_NUDGE)
                delay(ANTI_IDLE_NUDGE_MS)
                antiIdleNudge(0f)
            }
            antiIdleJob = null
        }
    }

    private fun stopAntiIdle() {
        val job = antiIdleJob ?: return
        antiIdleJob = null
        job.cancel()
        antiIdleNudge(0f)
    }

    private fun antiIdleNudge(x: Float) {
        if (state != StreamState.Streaming) return
        val frame = GamepadFrame(index = 0, rightX = x)
        session?.sendGamepad(frame)
        lastSent[0] = frame
    }

    // ---- leaving ----

    /** The player chose Disconnect (rail, notification, or a QUIT dialog button). */
    fun disconnect() {
        StreamTrace.step(request, "screen: disconnect")
        // Leave first: the screen pops at once, the session is released right after (its slow parts run in the background).
        exit()
        stopSession()
    }

    private fun stopSession() {
        stopCover()
        cancelPrompts()
        activeWebUrl = null
        sessionJobs?.cancel()
        sessionJobs = null
        val s = session ?: return
        session = null
        try {
            s.stop()
        } catch (_: Exception) {
        }
        lastSent.clear()
        physical.clear()
        micOn = false
    }

    private fun exit() {
        if (exited) return
        exited = true
        onExit()
    }

    /** The screen is going away: release everything. */
    fun close() {
        if (targetFrameRate > 0f) DisplayRefresh.reset(activity.window)
        pad.reset()
        gfnKeys.releaseAll()
        padHandler.removeCallbacksAndMessages(null)
        stopSession()
        tearDownBackground()
        keepAlive.attach(null, null)
        bannerJob?.cancel()
        menuJob?.cancel()
        scope.cancel()
    }

    private fun toast(text: String) {
        try {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val MENU_HOLD_MS = 2_000L
        const val NEXUS_PRESS_MS = 150L
        const val RUMBLE_MAX_MS = 10_000
        const val ANTI_IDLE_INTERVAL_MS = 45_000L
        const val ANTI_IDLE_NUDGE_MS = 250L
        const val ANTI_IDLE_NUDGE = 0.12f
        const val TIMER_BANNER_DEBOUNCE_MS = 30_000L
        /** Free plans may show up to two minutes of ads before the game; the heads-up waits that long at most. */
        const val READY_FALLBACK_MS = 150_000L
    }
}
