package com.xstreaming.stream.ui

import com.xstreaming.stream.ConnectPhase
import com.xstreaming.stream.StreamState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure pieces of the stream screen (port of pages/native-stream and
 * shared/ui/StreamHandshakeOverlay). No Android types here so they can be
 * unit-tested on the JVM.
 */

/** The handshake overlay's progress ladder (shared/lib/loadingPhase.ts). */
enum class HandshakePhase(val percent: Int) {
    QUEUE(15),
    HANDSHAKE(30),
    NEGOTIATING(60),
    STARTING(85),
    RECONNECTING(60),
    LIVE(100),
    ;

    companion object {
        /** Which rung a session state sits on; null when the overlay should not show. */
        fun of(state: StreamState): HandshakePhase? = when (state) {
            StreamState.Idle -> HANDSHAKE
            is StreamState.Queued -> QUEUE
            is StreamState.Connecting -> when (state.phase) {
                ConnectPhase.AUTHENTICATING, ConnectPhase.PROVISIONING -> HANDSHAKE
                ConnectPhase.SIGNALING, ConnectPhase.ICE -> NEGOTIATING
                ConnectPhase.WAITING_FOR_VIDEO -> STARTING
                ConnectPhase.RECONNECTING -> RECONNECTING
            }
            StreamState.Streaming, is StreamState.Ended, is StreamState.Failed -> null
        }
    }
}

/**
 * The queue wait shown on the waiting screen. The session already carries the
 * estimate it puts in its keep-alive notification ([StreamState.Queued.etaSeconds],
 * from GfnQueue.estimateEtaMinutes), so this only rounds it up to whole minutes;
 * null (hide it) when the provider has no estimate (xCloud) or it is not positive.
 */
fun queueEtaMinutes(state: StreamState): Int? {
    val seconds = (state as? StreamState.Queued)?.etaSeconds ?: return null
    return if (seconds > 0) (seconds + 59) / 60 else null
}

/** The control rail's input choices (StreamControlRail's StreamInputMode). */
enum class StreamInputMode { OFF, GAMEPAD, MOUSE, TOUCH }

enum class ScreenPosition(val key: String) {
    CENTER("center"),
    TOP("top"),
    BOTTOM("bottom"),
    RATIO_21_9("21:9");

    companion object {
        fun of(key: String?): ScreenPosition = values().firstOrNull { it.key == key?.trim() } ?: CENTER
    }
}


data class VideoRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    fun contains(px: Float, py: Float): Boolean = px >= x && px <= x + width && py >= y && py <= y + height
}

/**
 * Where the picture sits inside a [width] x [height] box, the way the video
 * view lays it out (NativeTouchOverlay.resolveVideoRect). The picture always
 * keeps the stream's own aspect; [streamAspect] is the decoded frame's aspect
 * when known; RN always assumed 16:9.
 */
fun resolveVideoRect(
    width: Float,
    height: Float,
    position: ScreenPosition,
    streamAspect: Float = 16f / 9f,
): VideoRect {
    if (width <= 0f || height <= 0f) return VideoRect(0f, 0f, 1f, 1f)
        val aspect = when {
        position == ScreenPosition.RATIO_21_9 -> 21f / 9f
        streamAspect > 0f -> streamAspect
        else -> 16f / 9f
    }
    val containerAspect = width / height
    val fittedWidth = if (containerAspect > aspect) height * aspect else width
    val fittedHeight = if (containerAspect > aspect) height else width / aspect
    val verticalSpace = height - fittedHeight
    val y = when (position) {
        ScreenPosition.TOP -> 0f
        ScreenPosition.BOTTOM -> verticalSpace
        ScreenPosition.CENTER, ScreenPosition.RATIO_21_9 -> verticalSpace / 2f
    }

    return VideoRect((width - fittedWidth) / 2f, y, fittedWidth, fittedHeight)
}

/** Normalised 0..1 position of a point inside [rect], clamped to the rect. */
fun normalizeInRect(rect: VideoRect, px: Float, py: Float): Pair<Float, Float> {
    val x = ((px.coerceIn(rect.x, rect.x + rect.width) - rect.x) / max(1f, rect.width)).coerceIn(0f, 1f)
    val y = ((py.coerceIn(rect.y, rect.y + rect.height) - rect.y) / max(1f, rect.height)).coerceIn(0f, 1f)
    return x to y
}

/** Game volume and trackpad sensitivity keep one decimal, as the RN sliders did. */
fun roundVolume(value: Float): Float = (min(1f, max(0f, value)) * 10f).roundToInt() / 10f

fun roundMouseSensitivity(value: Float): Float = (min(3f, max(0.5f, value)) * 10f).roundToInt() / 10f

/**
 * Port of features/xcloud-session/model/gameTime.ts + useGameTimeWarnings:
 * warns once at 10, 5 and 1 minute(s) left, counting down between reports.
 */
class GameTimeWarnings {
    private var secondsLeft = 0L
    private var active = false
    private var receivedAtMs = 0L
    private var hasReport = false
    private val fired = HashSet<Int>()

    fun onReport(secondsLeft: Long, active: Boolean, nowMs: Long) {
        if (secondsLeft < 0) return
        this.secondsLeft = secondsLeft
        this.active = active
        receivedAtMs = nowMs
        hasReport = true
    }

    fun secondsLeftNow(nowMs: Long): Long =
        if (!active) secondsLeft else max(0L, secondsLeft - (nowMs - receivedAtMs) / 1000L)

    /** The warning (in minutes) that is due now, at most once per threshold; null otherwise. */
    fun check(nowMs: Long): Int? {
        if (!hasReport || !active) return null
        val left = secondsLeftNow(nowMs)
        fired.removeAll { left > it }
        if (left <= 0) return null
        val due = THRESHOLDS_SECONDS.filter { left <= it && it !in fired }
        if (due.isEmpty()) return null
        fired.addAll(due)
        return due.min() / 60
    }

    companion object {
        val THRESHOLDS_SECONDS = listOf(600, 300, 60)
        const val VISIBLE_MS = 8_000L
    }
}

/**
 * Holding Menu/Start for [holdMs] opens the control rail instead of
 * pressing Menu in the game (MainActivity/RN menuLongPressTimer). Feed it the
 * Menu state of every outgoing frame; [onFrame] says whether Menu should be
 * masked out of that frame.
 */
class MenuLongPress(private val holdMs: Long = 2_000L) {
    private var downSinceMs = -1L
    private var triggered = false

    /** Returns true once when the hold completes (open the rail). */
    fun update(menuDown: Boolean, nowMs: Long): Boolean {
        if (!menuDown) {
            downSinceMs = -1L
            triggered = false
            return false
        }
        if (downSinceMs < 0) downSinceMs = nowMs
        if (!triggered && nowMs - downSinceMs >= holdMs) {
            triggered = true
            return true
        }
        return false
    }

    /** True while a completed hold is still down: keep Menu out of the game. */
    val suppressMenu: Boolean get() = triggered

    fun reset() {
        downSinceMs = -1L
        triggered = false
    }
}

/** One line of the perf panel (PerfPanel.tsx), in display order. */
data class PerfItem(val label: String, val value: String)

fun formatResolution(width: Int, height: Int, fsr: Boolean, hq: Boolean): String {
    if (width <= 0 || height <= 0) return "-1"
    val base = "${width}x$height"
    return when {
        hq && fsr -> "$base(HQ + FSR)"
        hq -> "$base(HQ)"
        fsr -> "$base(FSR)"
        else -> base
    }
}

/** Formats a stat with [decimals] places, or "-1" (RN's placeholder) when absent. */
fun formatStat(value: Double, decimals: Int = 0, suffix: String = ""): String {
    if (value <= 0.0 || value.isNaN()) return "-1"
    return if (decimals == 0) "${value.roundToInt()}$suffix" else "%.${decimals}f$suffix".format(java.util.Locale.ROOT, value)
}
