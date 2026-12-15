package com.xstreaming.stream.gfn

import com.xstreaming.stream.StreamGameSettingsStore
import com.xstreaming.stream.gameKey
import android.content.Context
import com.xstreaming.R
import com.xstreaming.StreamKeepAliveService
import com.xstreaming.auth.AuthRepository
import com.xstreaming.core.data.SettingsRepository
import com.xstreaming.core.ui.isTelevision
import com.xstreaming.gfn.GfnConnectionState
import com.xstreaming.gfn.GfnTimerKind
import com.xstreaming.gfn.GfnTimerNotification
import com.xstreaming.gfn.GfnWebRtcClient
import com.xstreaming.gfn.GfnWebRtcFactory
import com.xstreaming.input.GamepadFrame
import com.xstreaming.input.KeyInput
import com.xstreaming.input.PointerInput
import com.xstreaming.settings.parseGfnResolution
import com.xstreaming.stream.ConnectPhase
import com.xstreaming.stream.SessionTimerKind
import com.xstreaming.stream.StreamPrompt
import com.xstreaming.stream.StreamRequest
import com.xstreaming.stream.StreamSession
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.StreamStats
import com.xstreaming.stream.StreamTrace
import com.xstreaming.stream.TouchPointerEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.webrtc.AudioTrack
import org.webrtc.RTCStatsReport
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * A GeForce NOW stream: CloudMatch session (queue included) ->
 * [GfnWebRtcClient] (nvst signaling + WebRTC) -> input. Kotlin port of
 * features/gfn-session/api/streamAdapter.ts, behind the [StreamSession]
 * contract S7's stream screen drives.
 *
 * [start] returns as soon as the work is launched; progress arrives on
 * [state]. While queued (backgrounded or not) the existing keep-alive
 * foreground service shows the live queue position; once the stream is
 * connected the stream screen owns the in-stream keep-alive.
 */
class GfnStreamSession(
    override val request: StreamRequest.Gfn,
    private val appContext: Context,
    private val auth: AuthRepository,
    private val settingsRepository: SettingsRepository,
    private val gameSettings: StreamGameSettingsStore,
    private val cloudMatch: GfnCloudMatchApi,
) : StreamSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateFlow = MutableStateFlow<StreamState>(StreamState.Idle)
    private val statsFlow = MutableStateFlow<StreamStats?>(null)
    private val micFlow = MutableStateFlow(false)
    override val state: StateFlow<StreamState> = stateFlow.asStateFlow()
    override val stats: StateFlow<StreamStats?> = statsFlow.asStateFlow()
    override val micAvailable: StateFlow<Boolean> = micFlow.asStateFlow()

    // The server's timer warnings (session limit, idle timeout) for the stream screen's banner and clock.
    private val promptChannel = Channel<StreamPrompt>(Channel.UNLIMITED)
    override val prompts: Flow<StreamPrompt> = promptChannel.receiveAsFlow()

    // GFN sends no rumble over the WebRTC path (nor did the RN adapter).
    override val rumble: StateFlow<Map<Int, Pair<Float, Float>>> = MutableStateFlow(emptyMap())

    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)

    @Volatile private var client: GfnWebRtcClient? = null
    @Volatile private var cloudSession: GfnCloudMatchSession? = null
    private val cloudSessionLock = Any()
    @Volatile private var token: String? = null
    @Volatile private var regionLabel: String = ""

    private val videoLock = Any()
    private var videoTrack: VideoTrack? = null
    private val sinks = LinkedHashSet<VideoSink>()
    @Volatile private var firstFrameSeen = false
    @Volatile private var peerConnected = false
    private val firstFrameSink = VideoSink { _: VideoFrame -> onFirstFrame() }

    @Volatile private var remoteAudio: AudioTrack? = null
    @Volatile private var audioVolume = 1f

    @Volatile private var lastFrame: GamepadFrame? = null
    private var inputJob: Job? = null
    private var statsJob: Job? = null
    private var disconnectGraceJob: Job? = null
    private val statsCollector = GfnStatsCollector()

    private val modifiers = GfnModifierTracker()
    private var pointerButtons = 0
    private val touchLock = Any()
    private val touch = GfnTouchGestureTracker(
        object : GfnTouchGestureCallbacks {
            override fun moveCursor(x: Float, y: Float, warp: Boolean) {
                client?.sendMouseAbsolute(x, y, warp)
            }

            override fun buttonDown(button: Int) {
                client?.sendMouseButtonDown(button)
            }

            override fun buttonUp(button: Int) {
                client?.sendMouseButtonUp(button)
            }

            override fun wheel(delta: Int) {
                client?.sendMouseWheel(delta)
            }
        },
        GfnTimer { delayMs, action ->
            val job = scope.launch {
                delay(delayMs)
                synchronized(touchLock) { action() }
            }
            return@GfnTimer { job.cancel() }
        },
    )

    private var keepAliveShown = false
    private var keepAliveText = ""

    override suspend fun start() {
        if (!started.compareAndSet(false, true) || stopped.get()) {
            return
        }
        scope.launch { launch() }
    }

    private fun setState(next: StreamState) {
        if (stopped.get()) return
        stateFlow.value = next
    }

    private suspend fun launch() {
        try {
            StreamTrace.step(request, "launch requested appId=${request.appId}")
            setState(StreamState.Connecting(ConnectPhase.AUTHENTICATING))
            val jwt = auth.gfnJwt()
            if (jwt.isNullOrEmpty()) {
                StreamTrace.step(request, "sign-in token missing")
                setState(StreamState.Failed(appContext.getString(R.string.gfn_sign_in_required), retryable = false))
                return
            }
            StreamTrace.step(request, "sign-in token ok")
            token = jwt
            settingsRepository.reload()
            // This game's own choices (side panel) over the app-wide defaults.
            val settings = gameSettings.effective(settingsRepository.settings.value, request.gameKey)
            val mapped = GfnSettingsMapping.streamSettings(settings)
            // A stored H.265/AV1 choice this device cannot hardware-decode would let the server's
            // offer land on a software decoder (which aborts at this resolution): use H.264.
            val codec = GfnCodecSupport.usable(mapped.codec)
            if (!codec.equals(mapped.codec, ignoreCase = true)) {
                StreamTrace.step(request, "codec ${mapped.codec} has no hardware decoder here; using $codec")
            }
            val streamSettings = mapped.copy(codec = codec)
            StreamTrace.step(
                request,
                "settings res=${streamSettings.resolution} " +
                    "ratio=${parseGfnResolution(streamSettings.resolution)?.ratio ?: "?"} fps=${streamSettings.fps} " +
                    "maxMbps=${streamSettings.maxBitrateMbps} codec=${streamSettings.codec} " +
                    "regionOverride=${settings.gfnRegion.isNotBlank()}",
            )
            setState(StreamState.Connecting(ConnectPhase.PROVISIONING))
            val ready = cloudMatch.launch(
                appId = request.appId,
                token = jwt,
                settings = streamSettings,
                regionOverrideUrl = settings.gfnRegion.takeIf { it.isNotBlank() },
                onCreated = {
                    StreamTrace.step(request, "cloudmatch session created")
                    recordCloudSession(it)
                },
                onProgress = { onQueueProgress(it) },
            )
            recordCloudSession(ready)
            if (stopped.get()) return
            regionLabel = GfnCloudMatchCodec.regionLabel(ready.streamingBaseUrl)
            StreamTrace.step(request, "cloudmatch session ready region=$regionLabel")

            // The "ready" heads-up for a player who left the app is sent by StreamController once the
            // session length is known (SESSION_LENGTH_TIMER), not here when the seat is ready.
            setState(StreamState.Connecting(ConnectPhase.SIGNALING))
            connect(ready)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            StreamTrace.step(request, "launch failed ${e.javaClass.simpleName}: ${e.message}")
            stopKeepAlive()
            cancelReadyNotification()
            val c = client
            client = null
            safe { c?.dispose() }
            releaseCloudSession()
            setState(StreamState.Failed(e.message ?: e.toString()))
        }
    }

    @Volatile private var lastQueueTraced = -1

    private fun onQueueProgress(p: GfnLaunchProgress) {
        if (stopped.get() || p.status != 1) return
        val n = p.queuePosition ?: 0
        if (n != lastQueueTraced) {
            lastQueueTraced = n
            StreamTrace.step(request, "queue position=$n")
        }
        val queued = n > 1
        val eta = GfnQueue.estimateEtaMinutes(n)
        showKeepAlive(
            if (queued) {
                appContext.getString(R.string.gfn_queue_notify_position, n, eta)
            } else {
                appContext.getString(R.string.gfn_queue_keepalive)
            },
        )
        setState(
            if (queued) {
                StreamState.Queued(position = n, etaSeconds = eta * 60)
            } else {
                StreamState.Connecting(ConnectPhase.PROVISIONING)
            },
        )
    }

    // Bumped per peer connection so a replaced client's late state callbacks are ignored.
    @Volatile private var clientGen = 0

    // In-stream reconnect (a dropped peer of a stream that was live): re-signal to the same CloudMatch session.
    @Volatile private var everStreamed = false
    @Volatile private var inReconnect = false
    private var reconnectAttempts = 0
    private var reconnectJob: Job? = null
    private var lastReconnectAtMs = 0L

    /** True when a reconnect was started (the caller must not end the stream). */
    private fun tryReconnect(reason: String): Boolean {
        if (stopped.get() || !everStreamed || reconnectJob?.isActive == true) return reconnectJob?.isActive == true
        val session = synchronized(cloudSessionLock) { cloudSession } ?: return false
        val now = android.os.SystemClock.elapsedRealtime()
        // A connection that held for a while earns a fresh budget.
        if (now - lastReconnectAtMs > RECONNECT_BUDGET_RESET_MS) reconnectAttempts = 0
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) return false
        reconnectAttempts++
        lastReconnectAtMs = now
        val attempt = reconnectAttempts
        StreamTrace.step(request, "reconnect $attempt/$MAX_RECONNECT_ATTEMPTS ($reason)")
        clearDisconnectGrace()
        inReconnect = true
        firstFrameSeen = false
        setState(StreamState.Connecting(ConnectPhase.RECONNECTING))
        reconnectJob = scope.launch {
            val old = client
            client = null
            clientGen++
            peerConnected = false
            safe { old?.dispose() }
            // Another device may have claimed the session: re-signalling to it would fight for the seat.
            val jwt = token
            if (jwt != null && !GfnTakeover.mayReconnect(cloudMatch.ownership(session, jwt))) {
                markTakenOver("reconnect")
                return@launch
            }
            delay(RECONNECT_BACKOFF_MS * attempt)
            if (stopped.get()) return@launch
            try {
                connect(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                StreamTrace.step(request, "reconnect failed ${e.javaClass.simpleName}: ${e.message}")
                if (!tryReconnect("connect error")) endAfterDrop("Connection lost")
            }
        }
        return true
    }

    // Set once the session is known to belong to another device: this client neither reconnects to it nor deletes it.
    @Volatile private var takenOver = false

    private fun markTakenOver(where: String) {
        takenOver = true
        StreamTrace.step(request, "takeover detected ($where): the session now belongs to another device; not reconnecting, not deleting it")
        endAfterDrop(appContext.getString(R.string.gfn_taken_over))
    }

    // Set once the server is known to have ended the session: nothing to reconnect to or delete.
    @Volatile private var sessionGone = false

    private fun markSessionGone(where: String) {
        sessionGone = true
        StreamTrace.step(request, "session gone ($where): ending without reconnect, not deleting it")
        endAfterDrop(appContext.getString(R.string.gfn_session_ended))
    }

    // Asked as soon as the peer drops (in parallel with the grace): a session another device took over
    // or the server ended never comes back, so there is no reason to keep the player waiting for it.
    private var dropProbeJob: Job? = null

    private fun startDropProbe() {
        if (!everStreamed || stopped.get() || dropProbeJob?.isActive == true) return
        val session = synchronized(cloudSessionLock) { cloudSession } ?: return
        val jwt = token ?: return
        dropProbeJob = scope.launch {
            val ownership = cloudMatch.ownership(session, jwt)
            val liveness = if (ownership == GfnOwnership.TAKEN_OVER) GfnLiveness.UNKNOWN else cloudMatch.liveness(session, jwt)
            // The peer healed (or the stream was left) while the answers were on the way.
            if (stopped.get() || peerConnected || stateFlow.value is StreamState.Ended) return@launch
            when (GfnDropPolicy.afterDrop(ownership, liveness)) {
                GfnDropAction.END_TAKEN_OVER -> {
                    disconnectGraceJob?.cancel()
                    disconnectGraceJob = null
                    markTakenOver("drop probe")
                }
                GfnDropAction.END_SESSION_GONE -> {
                    disconnectGraceJob?.cancel()
                    disconnectGraceJob = null
                    markSessionGone("drop probe")
                }
                GfnDropAction.WAIT ->
                    StreamTrace.step(request, "drop probe: ownership=$ownership liveness=$liveness, waiting for the peer to heal")
            }
        }
    }

    private fun endAfterDrop(detail: String?) {
        stopKeepAlive()
        cancelReadyNotification()
        setState(StreamState.Ended(detail))
    }

    private fun connect(session: GfnCloudMatchSession) {
        StreamTrace.step(request, "webrtc: getting the peer connection factory")
        val factory = GfnWebRtcFactory.get(appContext)
        StreamTrace.step(request, "webrtc: factory ready, creating client")
        val gen = ++clientGen
        val newClient = GfnWebRtcClient(
            session = session.toWebRtcSession(),
            factory = factory,
            onTrack = { video, audio ->
                StreamTrace.step(request, "webrtc: remote track video=${video != null} audio=${audio != null}")
                if (!stopped.get()) {
                    video?.let { onVideoTrack(it) }
                    audio?.let {
                        remoteAudio = it
                        // A mute set before the track existed (session started in the background).
                        safe { it.setVolume(audioVolume.toDouble()) }
                    }
                }
            },
            onState = { s, detail -> if (gen == clientGen) onConnectionState(s, detail) },
            onMicAvailable = { micFlow.value = true },
            onTimerNotification = { onTimerNotification(it) },
        )
        client = newClient
        if (stopped.get()) {
            newClient.dispose()
            client = null
            return
        }
        StreamTrace.step(request, "webrtc: connecting signaling")
        newClient.connect()
    }

    private fun onConnectionState(s: GfnConnectionState, detail: String?) {
        StreamTrace.step(request, "webrtc: ${s.name.lowercase()}" + (detail?.let { " ($it)" }.orEmpty()))
        if (stopped.get()) return
        when (s) {
            GfnConnectionState.CONNECTED -> {
                // A real recovery (or the first connect).
                clearDisconnectGrace()
                peerConnected = true
                // The queue notification stays: StreamController holds it until the session timer starts.
                startInputLoop()
                startStatsLoop()
                setState(
                    if (firstFrameSeen) {
                        StreamState.Streaming
                    } else {
                        StreamState.Connecting(if (inReconnect) ConnectPhase.RECONNECTING else ConnectPhase.WAITING_FOR_VIDEO)
                    },
                )
            }
            GfnConnectionState.FAILED -> {
                // Terminal ICE/peer state: no grace period.
                clearDisconnectGrace()
                // A signaling route the server answers 404/410 for belongs to a session that is gone
                // (ended, or moved to another device): every reconnect would get the same answer.
                if (everStreamed && GfnDropPolicy.signalingSaysGone(detail)) {
                    markSessionGone("signaling HTTP ${GfnDropPolicy.httpCodeOf(detail)}")
                    return
                }
                if (tryReconnect("ice failed")) return
                stopKeepAlive()
                cancelReadyNotification()
                setState(StreamState.Failed(detail ?: "failed"))
            }
            GfnConnectionState.DISCONNECTED -> {
                // WebRTC's 'disconnected' is transient by spec and often heals
                // within seconds (a path change, a radio idling right after the
                // queue finished in the background). Wait before calling it a
                // close; CONNECTED cancels this. The latest reason wins.
                peerConnected = false
                disconnectDetail = detail ?: "disconnected"
                startDropProbe()
                if (disconnectGraceJob == null) {
                    disconnectGraceJob = scope.launch {
                        delay(DISCONNECT_GRACE_MS)
                        disconnectGraceJob = null
                        if (tryReconnect(disconnectDetail ?: "disconnected")) return@launch
                        endAfterDrop(disconnectDetail)
                    }
                }
            }
            GfnConnectionState.SIGNALING -> {
                clearDisconnectGrace()
                setState(StreamState.Connecting(if (inReconnect) ConnectPhase.RECONNECTING else ConnectPhase.SIGNALING))
            }
            GfnConnectionState.NEGOTIATING, GfnConnectionState.CONNECTING -> {
                clearDisconnectGrace()
                setState(StreamState.Connecting(if (inReconnect) ConnectPhase.RECONNECTING else ConnectPhase.ICE))
            }
        }
    }

    @Volatile private var disconnectDetail: String? = null

    private fun clearDisconnectGrace() {
        disconnectGraceJob?.cancel()
        disconnectGraceJob = null
        dropProbeJob?.cancel()
        dropProbeJob = null
    }

    // ---- video ----

    private fun onVideoTrack(track: VideoTrack) {
        synchronized(videoLock) {
            videoTrack?.let { old -> sinks.forEach { safe { old.removeSink(it) } } }
            videoTrack = track
            firstFrameSeen = false
            safe { track.addSink(firstFrameSink) }
            sinks.forEach { safe { track.addSink(it) } }
        }
    }

    private fun onFirstFrame() {
        if (firstFrameSeen) return
        firstFrameSeen = true
        everStreamed = true
        inReconnect = false
        StreamTrace.step(request, "video: first decoded frame")
        // Removing a sink from inside its own onFrame can deadlock the
        // broadcaster; do it off the frame thread.
        scope.launch {
            synchronized(videoLock) { videoTrack?.let { safe { it.removeSink(firstFrameSink) } } }
            if (peerConnected) setState(StreamState.Streaming)
        }
    }

    override fun attachVideo(sink: VideoSink) {
        synchronized(videoLock) {
            if (sinks.add(sink)) videoTrack?.let { safe { it.addSink(sink) } }
        }
    }

    override fun detachVideo(sink: VideoSink) {
        synchronized(videoLock) {
            if (sinks.remove(sink)) videoTrack?.let { safe { it.removeSink(sink) } }
        }
    }

    // ---- input ----

    private fun startInputLoop() {
        if (inputJob != null) return
        inputJob = scope.launch {
            while (isActive) {
                val rate = settingsRepository.settings.value.pollingRate.takeIf { it > 0 } ?: 60.0
                delay(maxOf(4L, (1000.0 / rate).roundToInt().toLong()))
                lastFrame?.let { frame -> client?.sendGamepad(GfnInputMapping.toGfn(frame)) }
            }
        }
    }

    override fun sendGamepad(frame: GamepadFrame) {
        // GFN's WebRTC input is a single XInput pad (controller 0). As in the
        // RN app, every pad is sent as controller 0 (the last one that changed
        // wins), so a pad that isn't index 0 (e.g. a remote took index 0) still works.
        lastFrame = frame
        // Send now for latency; the loop resends periodically.
        client?.sendGamepad(GfnInputMapping.toGfn(frame))
    }

    override fun sendKey(input: KeyInput) {
        val vk = GfnKeyMap.toVk(input.keyCode) ?: return
        val mask = modifiers.onKey(vk, input.down)
        val c = client ?: return
        if (input.down) c.sendKeyDown(vk, mask) else c.sendKeyUp(vk, mask)
    }

    override fun sendVirtualKey(vk: Int, modifiers: Int, down: Boolean) {
        val c = client ?: return
        if (down) c.sendKeyDown(vk, modifiers) else c.sendKeyUp(vk, modifiers)
    }

    override fun sendPointer(input: PointerInput) {
        val c = client ?: return
        val dx = input.dx.roundToInt()
        val dy = input.dy.roundToInt()
        if (dx != 0 || dy != 0) c.sendMouseMove(dx, dy)
        val (down, up) = synchronized(this) {
            val changes = GfnInputMapping.buttonChanges(pointerButtons, input.buttons)
            pointerButtons = input.buttons
            changes
        }
        down.forEach { c.sendMouseButtonDown(it) }
        up.forEach { c.sendMouseButtonUp(it) }
        val wheel = input.wheel.roundToInt()
        val wheelX = input.wheelX.roundToInt()
        if (wheel != 0 || wheelX != 0) c.sendMouseWheel(wheel, wheelX)
    }

    override fun sendTouch(events: List<TouchPointerEvent>) {
        synchronized(touchLock) { touch.handleEvents(events) }
    }

    // ---- audio ----

    override suspend fun setMicEnabled(enabled: Boolean): Boolean {
        val c = client ?: return false
        return withContext(Dispatchers.Default) {
            if (enabled) {
                c.startMic()
            } else {
                c.stopMic()
                false
            }
        }
    }

    override fun setAudioVolume(volume: Float) {
        audioVolume = volume.coerceIn(0f, 1f)
        safe { remoteAudio?.setVolume(audioVolume.toDouble()) }
    }

    // ---- stats ----

    private fun startStatsLoop() {
        if (statsJob != null) return
        statsJob = scope.launch {
            while (isActive) {
                val report = readStats()
                if (report != null) {
                    val entries = report.statsMap.values.map {
                        GfnStatEntry(it.type, it.id, it.timestampUs, it.members)
                    }
                    statsFlow.value = statsCollector.collect(entries, regionLabel)
                }
                delay(STATS_INTERVAL_MS)
            }
        }
    }

    private suspend fun readStats(): RTCStatsReport? {
        val c = client ?: return null
        return suspendCancellableCoroutine { cont ->
            c.getStats { report -> if (cont.isActive) cont.resume(report) }
        }
    }

    // ---- keep-alive notification (queue phase) ----

    // Google TV ends the stream when the app is backgrounded (StreamController),
    // so no queue/keep-alive foreground service is ever started there.
    private val onTelevision: Boolean by lazy { runCatching { appContext.isTelevision() }.getOrDefault(false) }

    private fun showKeepAlive(text: String) {
        if (onTelevision) return
        if (keepAliveShown && keepAliveText == text) return
        keepAliveText = text
        val disconnect = appContext.getString(R.string.gfn_disconnect)
        safe {
            if (!keepAliveShown) {
                // Android forbids starting a foreground service from the
                // background, so this first runs while the queue starts in the
                // foreground; later text updates are background-safe.
                keepAliveShown = true
                StreamKeepAliveService.start(appContext, request.title, text, disconnect, 0L)
            } else {
                StreamKeepAliveService.updateNotification(appContext, request.title, text, disconnect)
            }
        }
    }

    // Deliberately leaves the "seat ready" notification alone: it should
    // survive until the user comes back (see cancelReadyNotification).
    private fun stopKeepAlive() {
        keepAliveText = ""
        if (keepAliveShown) {
            keepAliveShown = false
            safe { StreamKeepAliveService.stop(appContext) }
        }
    }

    private fun cancelReadyNotification() {
        safe { StreamKeepAliveService.cancelReady(appContext) }
    }

    // ---- teardown ----

    private fun onTimerNotification(notification: GfnTimerNotification) {
        if (stopped.get()) return
        val kind = when (notification.kind) {
            GfnTimerKind.LIMIT -> SessionTimerKind.LIMIT
            GfnTimerKind.IDLE -> SessionTimerKind.IDLE
            GfnTimerKind.MAX -> SessionTimerKind.MAX
            null -> return
        }
        StreamTrace.step(request, "timer warning kind=$kind secondsLeft=${notification.secondsLeft}")
        promptChannel.trySend(StreamPrompt.SessionTimer(kind, notification.secondsLeft, banner = !notification.isSessionLength))
    }

    override fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        promptChannel.close()
        StreamTrace.step(request, "stop")
        val current = stateFlow.value
        // A drop since the stream was live: the peer is down, reconnecting, or the screen shows its end.
        val connectionLost = everStreamed &&
            (!peerConnected || inReconnect || current is StreamState.Failed || current is StreamState.Ended)
        if (current !is StreamState.Failed && current !is StreamState.Ended) {
            stateFlow.value = StreamState.Ended()
        }
        clearDisconnectGrace()
        stopKeepAlive()
        cancelReadyNotification()
        synchronized(touchLock) { touch.dispose() }
        modifiers.clear()
        synchronized(videoLock) {
            videoTrack?.let { track ->
                safe { track.removeSink(firstFrameSink) }
                sinks.forEach { safe { track.removeSink(it) } }
            }
            videoTrack = null
            sinks.clear()
        }
        remoteAudio = null
        val c = client
        client = null
        scope.cancel()
        // Closing the peer connection takes a while; the screen must not wait for it.
        if (c != null) {
            StreamTrace.step(request, "stop: peer connection disposed in the background")
            CoroutineScope(Dispatchers.Default + NonCancellable).launch { safe { c.dispose() } }
        }
        // Free the seat on NVIDIA's side, also when cancelled mid-queue (unless another device took it over).
        releaseCloudSession(checkOwnership = everStreamed, connectionLost = connectionLost)
    }

    // A session created after stop() began is released at once.
    private fun recordCloudSession(session: GfnCloudMatchSession) {
        synchronized(cloudSessionLock) { cloudSession = session }
        if (stopped.get()) releaseCloudSession()
    }

    // Deletes the CloudMatch session once (stop() and a failed launch both
    // land here), so a failed or abandoned launch doesn't keep a seat or a
    // queue slot on NVIDIA's side.
    private fun releaseCloudSession(checkOwnership: Boolean = false, connectionLost: Boolean = false) {
        val session: GfnCloudMatchSession
        synchronized(cloudSessionLock) {
            session = cloudSession ?: return
            cloudSession = null
        }
        val jwt = token ?: return
        val alreadyTakenOver = takenOver
        val alreadyGone = sessionGone
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            if (alreadyGone) {
                StreamTrace.step(request, "skip delete: the session is already gone")
                return@launch
            }
            // A stream that was live may have been claimed by another device: deleting the session
            // would end that device's game. A launch that never streamed owns its session outright.
            if (checkOwnership) {
                if (alreadyTakenOver) {
                    StreamTrace.step(request, "skip delete: the session was taken over by another device")
                    return@launch
                }
                val ownership = cloudMatch.ownership(session, jwt)
                if (!GfnTakeover.shouldDelete(ownership, connectionLost)) {
                    StreamTrace.step(request, "skip delete: ownership=$ownership connectionLost=$connectionLost (the session stays for a resume or times out)")
                    return@launch
                }
                StreamTrace.step(request, "delete session: ownership=$ownership connectionLost=$connectionLost")
            }
            cloudMatch.stop(session, jwt)
        }
    }

    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
        }
    }

    companion object {
        private const val DISCONNECT_GRACE_MS = 8000L
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private const val RECONNECT_BACKOFF_MS = 1500L
        private const val RECONNECT_BUDGET_RESET_MS = 60_000L
        private const val STATS_INTERVAL_MS = 1000L
    }
}
