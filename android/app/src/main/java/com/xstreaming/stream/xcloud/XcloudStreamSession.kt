package com.xstreaming.stream.xcloud

import com.xstreaming.auth.AuthRepository
import com.xstreaming.auth.StreamToken
import com.xstreaming.input.GamepadFrame
import com.xstreaming.input.KeyInput
import com.xstreaming.input.KeyMouseBindings
import com.xstreaming.input.KeyMouseGamepadMapper
import com.xstreaming.input.GamepadControl
import com.xstreaming.input.MouseAim
import com.xstreaming.input.PointerInput
import com.xstreaming.stream.ConnectPhase
import com.xstreaming.stream.RumbleMotors
import com.xstreaming.stream.StreamPrompt
import com.xstreaming.stream.StreamRequest
import com.xstreaming.stream.StreamTrace
import com.xstreaming.stream.StreamSession
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.StreamStats
import com.xstreaming.stream.TouchPointerEvent
import com.xstreaming.xcloud.XcloudIceCandidateInfo
import com.xstreaming.xcloud.XcloudMetadataFrame
import com.xstreaming.xcloud.XcloudRumbleData
import com.xstreaming.xcloud.XcloudWebRtcClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioTrack
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** What one xCloud/xHome session reads from the app; built by [XcloudStreamModule]. */
internal class XcloudSessionDeps(
    val auth: AuthRepository,
    val http: XcloudHttp,
    val factory: () -> PeerConnectionFactory,
    val settings: (StreamRequest) -> XcloudSettings,
    val transferToken: XcloudTransferToken,
    val keyMouseBindings: () -> KeyMouseBindings,
    /** The mouse-look settings for this stream's game (its swipe-aim profile and the up/down choice). */
    val mouseAim: (StreamRequest) -> MouseAim = { MouseAim() },
)

/** The "user.settings" values an xCloud session uses. */
internal data class XcloudSettings(
    val resolution: Int = 720,
    val locale: String = "en-US",
    val preferIpv6: Boolean = false,
    val codec: String = "",
    val pollingRateHz: Double = 62.5,
    val coop: Boolean = false,
    val vibration: Boolean = true,
    /** Offer touch input to the game (RN: every device but a TV). */
    val touch: Boolean = false,
    /** Logged only: the audio device module itself follows AudioConfig, read when the factory is built. */
    val stereoAudio: Boolean = false,
)

/**
 * An xCloud (cloud gaming) or xHome (console) session, replacing what the
 * RN stream screen did with xcloudSessionClient.ts + lib/webrtc-native:
 *
 * 1. Streaming token from [AuthRepository], `POST /play`, wait for
 *    Provisioned (answering ReadyToConnect with the transfer token).
 * 2. Local offer from [XcloudWebRtcClient], SDP and ICE exchange over REST.
 * 3. On the message channel's handshake ack, the control channel authorizes
 *    and re-announces the pads, and the binary input channel starts.
 * 4. While streaming: keepalive at the service's pulse, a processed-frame
 *    report every 10 s (keeps the resolution stable), stats every second.
 *
 * Channel events and protocol state run on one worker thread.
 */
internal class XcloudStreamSession(
    override val request: StreamRequest,
    private val deps: XcloudSessionDeps,
) : StreamSession {
    private val kind = if (request is StreamRequest.XcloudHome) XcloudKind.HOME else XcloudKind.CLOUD
    private val targetId = when (request) {
        is StreamRequest.XcloudCloud -> request.titleId
        is StreamRequest.XcloudHome -> request.serverId
        is StreamRequest.Gfn -> request.appId
    }

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "xcloud-session").apply { isDaemon = true }
    }
    private val dispatcher = worker.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val stateFlow = MutableStateFlow<StreamState>(StreamState.Idle)
    override val state: StateFlow<StreamState> = stateFlow.asStateFlow()
    private val statsFlow = MutableStateFlow<StreamStats?>(null)
    override val stats: StateFlow<StreamStats?> = statsFlow.asStateFlow()
    private val rumbleFlow = MutableStateFlow<Map<Int, Pair<Float, Float>>>(emptyMap())
    override val rumble: StateFlow<Map<Int, Pair<Float, Float>>> = rumbleFlow.asStateFlow()
    private val motorsFlow = MutableStateFlow<Map<Int, RumbleMotors>>(emptyMap())
    override val rumbleMotors: Flow<Map<Int, RumbleMotors>> = motorsFlow.asStateFlow()
    private val promptChannel = Channel<StreamPrompt>(Channel.UNLIMITED)
    override val prompts: Flow<StreamPrompt> = promptChannel.receiveAsFlow()

    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private var connectJob: Job? = null

    // Worker-thread state.
    @Volatile private var settings = XcloudSettings()
    private var api: XcloudSessionApi? = null
    @Volatile private var client: XcloudWebRtcClient? = null
    private var message: XcloudMessageChannel? = null
    private var control: XcloudControlChannel? = null
    private val connected = CompletableDeferred<Unit>()
    private var streaming = false
    private var loopsStarted = false

    // Peer-connection generation: a replaced client's late callbacks are ignored.
    @Volatile private var clientGen = 0

    // In-stream reconnect state (worker thread).
    private var reconnectJob: Job? = null
    private var dropGraceCancel: (() -> Unit)? = null
    private var reconnectAttempts = 0
    private var lastReconnectAtMs = 0L
    private var keyframeRequested = false
    private var rumbleReset: ScheduledFuture<*>? = null
    private val statsTracker = XcloudStatsTracker()

    @Volatile private var videoTrack: VideoTrack? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var audioVolume = 1f
    private val sinks = CopyOnWriteArraySet<VideoSink>()

    private val pads = XcloudPadState()
    private var mapper: KeyMouseGamepadMapper? = null
    private var mouseButtons = 0
    private val aimLock = Any()
    private var mouseAim: MouseAim? = null
    private var aimReset: ScheduledFuture<*>? = null

    override suspend fun start() {
        if (stopped.get()) return
        if (!started.compareAndSet(false, true)) {
            connectJob?.join()
            return
        }
        val job = scope.launch { connect() }
        connectJob = job
        job.join()
    }

    private suspend fun connect() {
        try {
            settings = deps.settings(request)
            StreamTrace.step(
                request,
                "launch requested res=${settings.resolution} codec=${settings.codec} pollHz=${settings.pollingRateHz} stereo=${settings.stereoAudio}",
            )
            stateFlow.value = StreamState.Connecting(ConnectPhase.AUTHENTICATING)
            val token = streamToken() ?: run {
                StreamTrace.step(request, "sign-in token missing")
                stateFlow.value = StreamState.Failed("Sign in to Xbox to stream", retryable = false)
                return
            }
            StreamTrace.step(request, "sign-in token ok")
            val sessionApi = XcloudSessionApi(
                http = deps.http,
                host = token.baseUri,
                kind = kind,
                tokens = tokenSource(token),
                transferToken = { deps.transferToken.fetch() },
                options = XcloudSessionOptions(
                    resolution = settings.resolution,
                    locale = settings.locale,
                    preferIpv6 = settings.preferIpv6,
                ),
            )
            api = sessionApi

            stateFlow.value = StreamState.Connecting(ConnectPhase.PROVISIONING)
            var queue = XcloudQueueInfo(null, null)
            val onQueue: (XcloudQueueInfo) -> Unit = { info ->
                if (info != queue) StreamTrace.step(request, "queue position=${info.position ?: "?"} eta=${info.etaSeconds ?: "?"}s")
                queue = info
            }
            val onState: (String) -> Unit = { name ->
                if (!stopped.get()) {
                    stateFlow.value = if (name == "WaitingForResources") {
                        StreamState.Queued(position = queue.position, etaSeconds = queue.etaSeconds)
                    } else {
                        StreamState.Connecting(ConnectPhase.PROVISIONING)
                    }
                }
            }
            val resumeTarget = closeOtherSessions(sessionApi)
            var resumed = false
            if (resumeTarget != null) {
                resumed = try {
                    StreamTrace.step(request, "resuming session ${resumeTarget.sessionId} (${resumeTarget.state})")
                    sessionApi.resumeSession(resumeTarget.sessionId, onState, onQueue)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: XcloudCancelled) {
                    throw e
                } catch (e: Exception) {
                    StreamTrace.step(request, "resume failed ${e.javaClass.simpleName}: ${e.message}; starting a new session")
                    runCatching { sessionApi.stopById(resumeTarget.sessionId) }
                    false
                }
            }
            if (!resumed) sessionApi.startSession(targetId, onQueue = onQueue, onState = onState)

            StreamTrace.step(request, "session provisioned")
            enterPhase(ConnectPhase.SIGNALING)
            StreamTrace.step(request, "webrtc: creating client")
            val rtc = createClient()
            val offer = rtc.awaitOffer()
            StreamTrace.step(request, "signaling: offer created ${offer.length}B")
            val answer = sessionApi.sendSdpOffer(XcloudSdp.preferCodec(offer, settings.codec))
            StreamTrace.step(request, "signaling: answer received ${answer.length}B")
            rtc.awaitRemote(answer)

            enterPhase(ConnectPhase.ICE)
            val remote = sessionApi.sendIceCandidates(awaitLocalCandidates(rtc))
            rtc.addRemoteIceCandidates(remote)

            if (!streaming) enterPhase(ConnectPhase.WAITING_FOR_VIDEO)
            connected.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: XcloudCancelled) {
            // stop() was called while waiting; its own state stands.
        } catch (e: Exception) {
            if (stopped.get()) return
            val retryable = (e as? XcloudSessionException)?.retryable ?: true
            stateFlow.value = StreamState.Failed(e.message ?: e.toString(), retryable)
            // A session that failed to start can keep holding what the
            // service attached to it and make the next start fail too.
            releaseRemote()
        }
    }

    /**
     * Looks at the sessions the account already has: closes the ones this launch
     * does not want and returns the one to reconnect to (same title / console),
     * or null to start a new one. Every step is traced and a failure here never
     * stops the launch.
     */
    private suspend fun closeOtherSessions(sessionApi: XcloudSessionApi): XcloudActiveSession? {
        val active = XcloudActiveSessions.parse(sessionApi.activeSessions())
        val plan = XcloudActiveSessions.plan(active, kind, targetId)
        StreamTrace.step(request, "active sessions: ${active.size} plan=${plan.javaClass.simpleName}")
        val stop = when (plan) {
            is XcloudSessionPlan.Resume -> plan.stopFirst
            is XcloudSessionPlan.StopThenCreate -> plan.stop
            XcloudSessionPlan.Create -> emptyList()
        }
        for (other in stop) {
            if (stopped.get()) break
            StreamTrace.step(request, "closing other session ${other.sessionId} (${other.state})")
            try {
                sessionApi.stopById(other.sessionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                StreamTrace.step(request, "close failed ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return (plan as? XcloudSessionPlan.Resume)?.target
    }

    /**
     * Moves to the next connect phase, unless the peer connection already
     * failed or the session was stopped meanwhile: then the connect attempt
     * ends quietly and the Failed/Ended state it set stands.
     */
    private fun enterPhase(phase: ConnectPhase) {
        val current = stateFlow.value
        if (stopped.get() || current is StreamState.Failed || current is StreamState.Ended) throw XcloudCancelled()
        stateFlow.value = StreamState.Connecting(phase)
    }

    private suspend fun streamToken(): StreamToken? =
        if (kind == XcloudKind.HOME) deps.auth.xhomeStreamToken() else deps.auth.xcloudStreamToken()

    private fun tokenSource(initial: StreamToken) = object : XcloudGsTokenSource {
        @Volatile private var current = initial.token
        override suspend fun token(): String = current
        override suspend fun refresh(): String? {
            deps.auth.invalidateStreamTokens()
            val next = streamToken()?.token ?: return null
            current = next
            return next
        }
    }

    // ---- WebRTC ----

    private fun createClient(): XcloudWebRtcClient {
        val gen = ++clientGen
        val rtc = XcloudWebRtcClient(
            factory = deps.factory(),
            onTrack = { video, audio -> post { if (gen == clientGen) onTrack(video, audio) } },
            onState = { state, detail -> post { if (gen == clientGen) onPeerState(state, detail) } },
            onChannelOpen = { name -> post { onChannelOpen(name) } },
            onChannelMessage = { name, data -> post { onChannelMessage(name, data) } },
            onChannelClose = { name -> post { onChannelClose(name) } },
            onRenegotiationOffer = { sdp -> scope.launch { renegotiateChat(sdp) } },
            onRumble = { data -> post { onRumble(data) } },
        )
        client = rtc
        rtc.init()
        rtc.setPollRate(settings.pollingRateHz)
        // Xbox takes the touch-point count once, at connect time, so offer
        // touch up front (as the RN app did on every device but a TV); the
        // menu's Touch mode decides whether any touch is sent.
        rtc.setMaxTouchPoints(if (settings.touch) MAX_TOUCH_POINTS else 0)
        rtc.setGamepadState(pads.snapshot())

        val send = { name: String -> { text: String -> sendOn(rtc, name, text) } }
        control = XcloudControlChannel(send(CHANNEL_CONTROL), ::schedule, settings.coop)
        val systemUi = XcloudSystemUi(
            emit = { promptChannel.trySend(it) },
            exiting = { stopped.get() },
            trace = { msg -> StreamTrace.step(request, msg) },
        )
        message = XcloudMessageChannel(
            send = send(CHANNEL_MESSAGE),
            config = XcloudMessageChannel.Config(
                supportedSystemUis = XcloudSystemUi.SUPPORTED_SYSTEM_UIS,
                touchInputEnabled = settings.touch,
            ),
            listener = object : XcloudMessageChannel.Listener {
                override fun onReady() {
                    control?.start()
                    rtc.startInput()
                }

                override fun onSystemUi(message: XcloudIncomingMessage) = systemUi.onSystemUi(message)
                override fun onMessage(message: XcloudIncomingMessage) = systemUi.onMessage(message)
            },
        )
        return rtc
    }

    private fun sendOn(rtc: XcloudWebRtcClient, name: String, text: String): Boolean {
        if (!rtc.isChannelOpen(name)) return false
        rtc.sendOnChannel(name, text)
        return true
    }

    private suspend fun XcloudWebRtcClient.awaitOffer(): String = suspendCancellableCoroutine { cont ->
        createOffer { offer, error ->
            if (!cont.isActive) return@createOffer
            if (offer != null) {
                cont.resume(offer.description)
            } else {
                cont.resumeWith(Result.failure(XcloudSessionException(error ?: "createOffer failed")))
            }
        }
    }

    private suspend fun XcloudWebRtcClient.awaitRemote(sdp: String) = suspendCancellableCoroutine<Unit> { cont ->
        setRemoteOffer(sdp) { error ->
            if (!cont.isActive) return@setRemoteOffer
            if (error == null) cont.resume(Unit) else cont.resumeWith(Result.failure(XcloudSessionException(error)))
        }
    }

    /**
     * The RN client sent whatever candidates had been gathered right after
     * setRemoteDescription; wait for gathering to settle instead (no new
     * candidate for [ICE_SETTLE_MS]), up to [ICE_MAX_WAIT_MS].
     */
    private suspend fun awaitLocalCandidates(rtc: XcloudWebRtcClient): List<XcloudIceCandidateInfo> {
        var waited = 0L
        var lastCount = -1
        var stableFor = 0L
        while (waited < ICE_MAX_WAIT_MS) {
            val count = rtc.getIceCandidates().size
            if (count > 0 && count == lastCount) {
                stableFor += ICE_POLL_MS
                if (stableFor >= ICE_SETTLE_MS) break
            } else {
                stableFor = 0
            }
            lastCount = count
            delay(ICE_POLL_MS)
            waited += ICE_POLL_MS
        }
        return rtc.getIceCandidates().map { XcloudIceCandidateInfo(it.sdp, it.sdpMid, it.sdpMLineIndex) }
    }

    private fun onTrack(video: VideoTrack?, audio: AudioTrack?) {
        StreamTrace.step(request, "webrtc: remote track video=${video != null} audio=${audio != null}")
        if (stopped.get()) return
        video?.let { track ->
            videoTrack = track
            sinks.forEach { runCatching { track.addSink(it) } }
        }
        audio?.let { track ->
            audioTrack = track
            runCatching { track.setVolume(audioVolume.toDouble()) }
        }
        if (videoTrack != null && audioTrack != null && !keyframeRequested) {
            keyframeRequested = true
            control?.sendVideoKeyframeRequested(false)
        }
    }

    private fun onPeerState(state: String, detail: String?) {
        StreamTrace.step(request, "webrtc: $state" + (detail?.let { " ($it)" }.orEmpty()))
        if (stopped.get()) return
        when (state) {
            "connected" -> if (!streaming) {
                streaming = true
                dropGraceCancel?.invoke()
                dropGraceCancel = null
                stateFlow.value = StreamState.Streaming
                connected.complete(Unit)
                if (!loopsStarted) {
                    loopsStarted = true
                    startLoops()
                }
            }
            "disconnected" -> if (streaming && dropGraceCancel == null) {
                // Transient by spec and often heals; reconnect only if it does not.
                dropGraceCancel = schedule(DROP_GRACE_MS) {
                    dropGraceCancel = null
                    if (streaming && !stopped.get()) reconnectOrEnd("Connection lost")
                }
            }
            "failed" -> {
                if (streaming) {
                    reconnectOrEnd("Connection lost")
                } else {
                    stateFlow.value = StreamState.Failed(
                        "Could not connect to the stream (NAT or network)" + (detail?.let { ": $it" } ?: ""),
                    )
                    connected.complete(Unit)
                    releaseLocal()
                    releaseRemote()
                }
            }
            "closed" -> if (streaming) end("Streaming is closed")
        }
    }

    /**
     * The peer of a live stream dropped: re-offer to the same service session (a few bounded
     * attempts, "reconnecting" state meanwhile), and end the stream only when that fails.
     */
    private fun reconnectOrEnd(reason: String) {
        if (stopped.get()) return
        if (reconnectJob?.isActive == true) return
        val sessionApi = api
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReconnectAtMs > RECONNECT_BUDGET_RESET_MS) reconnectAttempts = 0
        if (sessionApi == null || reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            end(reason)
            return
        }
        reconnectAttempts++
        lastReconnectAtMs = now
        val attempt = reconnectAttempts
        StreamTrace.step(request, "reconnect $attempt/$MAX_RECONNECT_ATTEMPTS ($reason)")
        dropGraceCancel?.invoke()
        dropGraceCancel = null
        streaming = false
        keyframeRequested = false
        stateFlow.value = StreamState.Connecting(ConnectPhase.RECONNECTING)
        reconnectJob = scope.launch {
            try {
                releaseLocal()
                delay(RECONNECT_BACKOFF_MS * attempt)
                if (stopped.get()) return@launch
                val rtc = createClient()
                val offer = rtc.awaitOffer()
                val answer = sessionApi.sendSdpOffer(XcloudSdp.preferCodec(offer, settings.codec))
                rtc.awaitRemote(answer)
                val remote = sessionApi.sendIceCandidates(awaitLocalCandidates(rtc))
                rtc.addRemoteIceCandidates(remote)
                // "connected" in onPeerState completes the reconnect; give it a bounded time.
                delay(RECONNECT_CONNECT_TIMEOUT_MS)
                if (!streaming && !stopped.get()) {
                    StreamTrace.step(request, "reconnect $attempt timed out")
                    post { reconnectOrEnd(reason) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stopped.get()) return@launch
                StreamTrace.step(request, "reconnect $attempt failed ${e.javaClass.simpleName}: ${e.message}")
                post { reconnectOrEnd(reason) }
            }
        }
    }

    private fun onChannelOpen(name: String) {
        when (name) {
            CHANNEL_MESSAGE -> message?.onOpen()
        }
    }

    private fun onChannelMessage(name: String, data: String) {
        if (name == CHANNEL_MESSAGE) message?.onMessage(data)
        // Control and chat messages are only logged by the RN client.
    }

    private fun onChannelClose(name: String) {
        when (name) {
            CHANNEL_MESSAGE -> message?.onClose()
            CHANNEL_CONTROL -> control?.onClose()
        }
    }

    private fun onRumble(data: XcloudRumbleData) {
        if (!settings.vibration) return
        rumbleReset?.cancel(false)
        val motors = RumbleMotors(
            strong = data.strongMagnitude.toFloat().coerceIn(0f, 1f),
            weak = data.weakMagnitude.toFloat().coerceIn(0f, 1f),
            leftTrigger = data.leftTrigger.toFloat().coerceIn(0f, 1f),
            rightTrigger = data.rightTrigger.toFloat().coerceIn(0f, 1f),
        )
        motorsFlow.value = mapOf(0 to motors)
        rumbleFlow.value = mapOf(0 to (motors.strong to motors.weak))
        val holdMs = (data.startDelay + data.duration).toLong().coerceAtLeast(1)
        rumbleReset = worker.schedule({
            motorsFlow.value = mapOf(0 to RumbleMotors())
            rumbleFlow.value = mapOf(0 to (0f to 0f))
        }, holdMs, TimeUnit.MILLISECONDS)
    }

    private suspend fun renegotiateChat(sdp: String) {
        val sessionApi = api ?: return
        try {
            val answer = sessionApi.sendChatSdp(sdp)
            client?.awaitRemote(answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The RN client only logged a failed chat renegotiation.
        }
    }

    // ---- loops while streaming ----

    private fun startLoops() {
        val sessionApi = api ?: return
        scope.launch {
            while (isActive) {
                delay(sessionApi.keepaliveIntervalMs())
                try {
                    sessionApi.sendKeepalive()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep trying; the peer connection's state decides when the stream ends.
                }
            }
        }
        scope.launch {
            delay(FIRST_FRAME_REPORT_MS)
            while (isActive) {
                client?.addProcessedFrame(stableProcessedFrame())
                delay(FRAME_REPORT_INTERVAL_MS)
            }
        }
        scope.launch {
            while (isActive) {
                delay(STATS_INTERVAL_MS)
                readStats()?.let { statsFlow.value = statsTracker.update(it) }
            }
        }
    }

    private suspend fun readStats(): List<XcloudStatSample>? {
        val rtc = client ?: return null
        return withTimeoutOrNull(STATS_INTERVAL_MS) {
            suspendCancellableCoroutine { cont ->
                rtc.getStats { report ->
                    val samples = report?.statsMap?.values?.map { s ->
                        XcloudStatSample(s.type, s.timestampUs, s.members)
                    }
                    if (cont.isActive) cont.resume(samples)
                }
            }
        }
    }

    // ---- StreamSession ----

    override fun attachVideo(sink: VideoSink) {
        sinks.add(sink)
        videoTrack?.let { runCatching { it.addSink(sink) } }
    }

    override fun detachVideo(sink: VideoSink) {
        sinks.remove(sink)
        videoTrack?.let { runCatching { it.removeSink(sink) } }
    }

    override fun sendGamepad(frame: GamepadFrame) {
        push { pads.setPad(frame) }
    }

    override fun sendKey(input: KeyInput) {
        keyMapper().key(input.keyCode, input.down)
    }

    override fun sendPointer(input: PointerInput) {
        val mapper = keyMapper()
        val changed = input.buttons xor mouseButtons
        if (changed != 0) {
            for ((bit, button) in XCLOUD_MOUSE_BUTTONS) {
                if (changed and bit != 0) mapper.mouseButton(button, input.buttons and bit != 0)
            }
            mouseButtons = input.buttons
        }
        if (input.wheel != 0f || input.wheelX != 0f) mapper.wheel(input.wheelX, input.wheel)
        if (input.dx != 0f || input.dy != 0f) aim(input.dx, input.dy)
    }

    /** RN handleMouseAimMove: mouse movement drives the right stick, recentred once it stops. */
    private fun aim(dx: Float, dy: Float) {
        synchronized(aimLock) { aimLocked(dx, dy) }
    }

    private fun aimLocked(dx: Float, dy: Float) {
        // Read once per movement burst, so a change in the editor applies to the next one.
        val config = mouseAim ?: runCatching { deps.mouseAim(request) }.getOrDefault(MouseAim()).also { mouseAim = it }
        val (x, y) = config.stick(dx, dy)
        push { pads.aim(x, y) }
        aimReset?.cancel(false)
        aimReset = try {
            worker.schedule({ recentreAim() }, MouseAim.RECENTRE_MS, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            null
        }
    }

    private fun recentreAim() {
        synchronized(aimLock) {
            aimReset = null
            mouseAim = null
            push { pads.aim(0f, 0f) }
        }
    }

    /** RN NativeTouchOverlay -> queuePointerInput: fingers on the picture as Xbox touch points. */
    override fun sendTouch(events: List<TouchPointerEvent>) {
        if (!settings.touch || events.isEmpty()) return
        client?.queuePointerInput(events.map { it.toXcloud() })
    }

    override fun setAudioVolume(volume: Float) {
        audioVolume = volume.coerceIn(0f, 1f)
        audioTrack?.let { runCatching { it.setVolume(audioVolume.toDouble()) } }
    }

    /** Needs RECORD_AUDIO, which the stream screen asks for; the mic track goes out through a chat renegotiation. */
    override suspend fun setMicEnabled(enabled: Boolean): Boolean {
        if (stopped.get()) return false
        return withContext(dispatcher) { toggleMic(enabled) }
    }

    private fun toggleMic(enabled: Boolean): Boolean {
        val rtc = client ?: return false
        return if (enabled) {
            rtc.startMic()
        } else {
            rtc.stopMic()
            true
        }
    }

    override fun requestKeyframe() {
        post { control?.sendVideoKeyframeRequested(false) }
    }

    override fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        stateFlow.value = StreamState.Ended()
        promptChannel.close()
        post { releaseLocal() }
        api?.markStopped()
        releaseRemote()
        scope.cancel()
        worker.schedule({ worker.shutdown() }, 100, TimeUnit.MILLISECONDS)
    }

    /** Worker thread: tear down the channels and the peer connection (idempotent). */
    private fun releaseLocal() {
        message?.destroy()
        message = null
        control?.destroy()
        control = null
        client?.dispose()
        client = null
        rumbleReset?.cancel(false)
        aimReset?.cancel(false)
        mapper?.releaseAll()
    }

    /** Session ended from the service side: report it and clean up like [stop]. */
    private fun end(reason: String) {
        stop()
        stateFlow.value = StreamState.Ended(reason)
    }

    /** DELETE the session in the background, bounded, so a closed screen never waits on it. */
    private fun releaseRemote() {
        val sessionApi = api ?: return
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            withTimeoutOrNull(STOP_TIMEOUT_MS) {
                runCatching { sessionApi.stop() }
            }
        }
    }

    private fun keyMapper(): KeyMouseGamepadMapper = mapper ?: KeyMouseGamepadMapper(
        sink = object : KeyMouseGamepadMapper.Sink {
            override fun press(control: GamepadControl) = push { pads.press(control, true) }
            override fun release(control: GamepadControl) = push { pads.press(control, false) }
            override fun moveLeftStick(x: Float, y: Float) = push { pads.moveLeftStick(x, y) }
        },
        bindings = deps.keyMouseBindings(),
    ).also { mapper = it }

    /** Builds and hands over the frame under the pad lock, so a frame built earlier never overwrites a newer one. */
    private fun push(frames: () -> List<com.xstreaming.xcloud.XcloudGamepadFrame>) {
        synchronized(pads) { client?.setGamepadState(frames()) }
    }

    private fun post(block: () -> Unit) {
        if (worker.isShutdown) return
        try {
            worker.execute(block)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // Session already shut down.
        }
    }

    private fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val future = try {
            worker.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            return {}
        }
        return { future.cancel(false) }
    }

    private companion object {
        const val CHANNEL_CONTROL = com.xstreaming.xcloud.CHANNEL_CONTROL
        const val CHANNEL_MESSAGE = com.xstreaming.xcloud.CHANNEL_MESSAGE

        const val ICE_POLL_MS = 100L
        const val ICE_SETTLE_MS = 500L
        const val ICE_MAX_WAIT_MS = 3_000L
        const val FIRST_FRAME_REPORT_MS = 2_000L
        const val FRAME_REPORT_INTERVAL_MS = 10_000L
        const val STATS_INTERVAL_MS = 1_000L
        const val STOP_TIMEOUT_MS = 5_000L
        const val DROP_GRACE_MS = 8_000L
        const val MAX_RECONNECT_ATTEMPTS = 3
        const val RECONNECT_BACKOFF_MS = 1_500L
        const val RECONNECT_CONNECT_TIMEOUT_MS = 20_000L
        const val RECONNECT_BUDGET_RESET_MS = 60_000L
        const val PROCESSED_FRAME_DECODE_MS = 10.0
        const val MAX_TOUCH_POINTS = 10

        /** native-stream's createStableResolutionProcessedFrame(): a steady 10 ms decode. */
        fun stableProcessedFrame(): XcloudMetadataFrame {
            val decoded = System.nanoTime() / 1_000_000.0
            val submitted = decoded - PROCESSED_FRAME_DECODE_MS
            return XcloudMetadataFrame(
                serverDataKey = System.currentTimeMillis().toDouble(),
                firstFramePacketArrivalTimeMs = submitted,
                frameSubmittedTimeMs = submitted,
                frameDecodedTimeMs = decoded,
                frameRenderedTimeMs = decoded,
            )
        }
    }
}
