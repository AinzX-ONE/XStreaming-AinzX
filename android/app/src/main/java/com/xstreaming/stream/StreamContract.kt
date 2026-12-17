package com.xstreaming.stream

import android.net.Uri
import com.xstreaming.input.GamepadFrame
import com.xstreaming.input.KeyInput
import com.xstreaming.input.PointerInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import org.webrtc.VideoSink

/**
 * Contract between the session streams (S5 xcloud, S6 gfn) and the stream
 * screen (S7). S7 only ever sees [StreamSession]; it never imports
 * stream.xcloud or stream.gfn. Add members with defaults; don't break callers.
 */
sealed class StreamRequest {
    abstract val title: String

    /** xCloud cloud gaming. RN route: NativeStream {streamType: 'cloud', sessionId}. */
    data class XcloudCloud(
        val titleId: String,
        override val title: String,
        val posterUrl: String? = null,
    ) : StreamRequest()

    /** Xbox console streaming. RN route: NativeStream {streamType: 'home', sessionId}. */
    data class XcloudHome(
        val serverId: String,
        override val title: String,
    ) : StreamRequest()

    /** GeForce NOW. RN route: NativeStream {streamType: 'gfn', appId}. */
    data class Gfn(
        val appId: String,
        override val title: String,
    ) : StreamRequest()

    /** Navigation route query string ("kind=...&id=...&title=..."), see [fromArgs]. */
    fun toQuery(): String {
        val (kind, id, extra) = when (this) {
            is XcloudCloud -> Triple(KIND_CLOUD, titleId, posterUrl)
            is XcloudHome -> Triple(KIND_HOME, serverId, null)
            is Gfn -> Triple(KIND_GFN, appId, null)
        }
        return "kind=$kind&id=${Uri.encode(id)}&title=${Uri.encode(title)}" +
            (extra?.let { "&extra=${Uri.encode(it)}" } ?: "")
    }

    companion object {
        const val KIND_CLOUD = "cloud"
        const val KIND_HOME = "home"
        const val KIND_GFN = "gfn"

        fun fromArgs(kind: String?, id: String?, title: String?, extra: String?): StreamRequest? {
            if (id.isNullOrEmpty()) return null
            val name = title.orEmpty()
            return when (kind) {
                KIND_CLOUD -> XcloudCloud(id, name, extra?.takeIf { it.isNotEmpty() })
                KIND_HOME -> XcloudHome(id, name)
                KIND_GFN -> Gfn(id, name)
                else -> null
            }
        }
    }
}

sealed class StreamState {
    object Idle : StreamState()

    /** Waiting in a service queue (GFN, or xCloud provisioning). */
    data class Queued(val position: Int?, val etaSeconds: Int? = null) : StreamState()

    /** Handshake in progress; [phase] drives StreamHandshakeOverlay. */
    data class Connecting(val phase: ConnectPhase) : StreamState()

    object Streaming : StreamState()

    data class Ended(val reason: String? = null) : StreamState()

    data class Failed(val message: String, val retryable: Boolean = true) : StreamState()
}

/** [RECONNECTING]: a live stream's peer dropped and the session is re-signalling to the same server session. */
enum class ConnectPhase { AUTHENTICATING, PROVISIONING, SIGNALING, ICE, WAITING_FOR_VIDEO, RECONNECTING }

data class StreamStats(
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val fps: Double = 0.0,
    val bitrateKbps: Double = 0.0,
    val rttMs: Double = 0.0,
    val packetLossPercent: Double = 0.0,
    val decodeMs: Double = 0.0,
    /** Short server-region label for the overlay (e.g. GFN "jp-01"), or null. */
    val regionLabel: String? = null,
)

/** What a finger did over the video. Added by S6 (gfn); defaults keep S5/S7 unaffected. */
enum class TouchAction { DOWN, MOVE, UP }

/** One finger's event; [x]/[y] are normalized 0..1 of the video viewport. */
data class TouchPointerEvent(
    val action: TouchAction,
    val pointerId: Int,
    val x: Float,
    val y: Float,
)

/** One pad's rumble, each motor 0..1: the two body motors and the impulse triggers. */
data class RumbleMotors(
    val strong: Float = 0f,
    val weak: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
)

private val NO_MIC: StateFlow<Boolean> = MutableStateFlow(false)

interface StreamSession {
    val request: StreamRequest
    val state: StateFlow<StreamState>
    val stats: StateFlow<StreamStats?>

    /** Starts the session (auth, provisioning, signaling, WebRTC). Idempotent. */
    suspend fun start()

    /** Ends the session and releases WebRTC resources. Safe to call twice. */
    fun stop()

    fun attachVideo(sink: VideoSink)
    fun detachVideo(sink: VideoSink)

    fun sendGamepad(frame: GamepadFrame)
    fun sendKey(input: KeyInput) = Unit
    fun sendPointer(input: PointerInput) = Unit

    /** A Windows virtual-key packet with its modifier mask (GFN on-screen keyboard). Default: ignored. */
    fun sendVirtualKey(vk: Int, modifiers: Int, down: Boolean) = Unit

    /** Raw finger events over the video (absolute touch). Default: ignored. */
    fun sendTouch(events: List<TouchPointerEvent>) = Unit

    /** True once the service offered a microphone line (the menu shows the mic button only then). */
    val micAvailable: StateFlow<Boolean> get() = NO_MIC

    /** Rumble from the service, as (strongMotor, weakMotor) 0..1 per pad index. */
    val rumble: StateFlow<Map<Int, Pair<Float, Float>>>

    /** [rumble] with the impulse-trigger motors too; sessions without trigger rumble leave this as is. */
    val rumbleMotors: Flow<Map<Int, RumbleMotors>>
        get() = rumble.map { pads -> pads.mapValues { (_, v) -> RumbleMotors(v.first, v.second) } }

    /** Prompts the service asks the stream screen to show (xCloud system UI). */
    val prompts: Flow<StreamPrompt> get() = emptyFlow()

    /** Remote game audio volume, 0..1 (0 while backgrounded). */
    fun setAudioVolume(volume: Float) = Unit

    /** Turns the voice-chat mic on or off; false when it could not start. */
    suspend fun setMicEnabled(enabled: Boolean): Boolean = false

    /** Asks the service for a fresh video keyframe (e.g. after the video view was recreated). */
    fun requestKeyframe() = Unit
}

/**
 * Something the service asks the player to show mid-stream. Answer every
 * prompt that carries a callback exactly once, also when the screen closes.
 */
sealed class StreamPrompt {
    /**
     * A dialog with up to three buttons (ShowMessageDialog). Call [respond]
     * with the chosen button's [Button.result], or with [cancelIndex] when
     * dismissed. The RN screen also left the stream ~500 ms after a button
     * whose label contains "QUIT".
     */
    data class MessageDialog(
        val title: String,
        val content: String,
        val buttons: List<Button>,
        val defaultIndex: Int,
        val cancelIndex: Int,
        val respond: (Int) -> Unit,
    ) : StreamPrompt() {
        data class Button(val label: String, val result: Int)
    }

    /** The game wants text (ShowVirtualKeyboard). [submit] the text, or null to cancel. */
    data class TextInput(
        val title: String,
        val description: String,
        val defaultText: String,
        val maxLength: Int?,
        val inputScope: Int,
        val submit: (String?) -> Unit,
    ) : StreamPrompt()

    /** Cloud gaming time left this month (ShowGameTimeNotification); [active] while the clock runs. */
    data class GameTime(val secondsLeft: Long, val active: Boolean) : StreamPrompt()

    /**
     * A warning that this session is about to end ([kind]), with the seconds left when the
     * service said (GeForce NOW's timerNotification). Shown as a banner; the HUD clock counts
     * down from [secondsLeft].
     */
    data class SessionTimer(val kind: SessionTimerKind, val secondsLeft: Long?, val banner: Boolean = true) : StreamPrompt()

    /**
     * The game asked to open an external HTTP/HTTPS URL (e.g. gacha/wish history web pages).
     * Call [respond] with true when the user accepts opening it, or false when cancelled/dismissed.
     */
    data class ExternalUrl(
        val url: String,
        val title: String = "",
        val respond: (Boolean) -> Unit = {},
    ) : StreamPrompt()
}

/** What a [StreamPrompt.SessionTimer] warns about. */
enum class SessionTimerKind {
    /** The session time limit (the plan's per-session cap) is near. */
    LIMIT,

    /** The session ends for lack of input. */
    IDLE,

    /** The maximum session time is near. */
    MAX,
}

fun interface StreamSessionFactory {
    fun create(request: StreamRequest): StreamSession
}
