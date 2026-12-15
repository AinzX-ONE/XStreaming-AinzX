package com.xstreaming.stream.ui

import com.xstreaming.R
import com.xstreaming.stream.StreamPerfSnapshot
import com.xstreaming.stream.StreamPhase
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure data models and helpers for the native stream screen. Kept free of
 * Android/Compose types so unit tests can exercise handshake progress, queue
 * eta math, video rect layout, remaining-time thresholds, Menu long-press,
 * and stat formatting directly.
 */

enum class StreamInputMode(val key: String) {
    OFF("off"),
    GAMEPAD("gamepad"),
    MOUSE("mouse"),
    TOUCH("touch"),
    ;

    companion object {
        fun of(key: String?): StreamInputMode = values().firstOrNull { it.key == key?.trim() } ?: OFF
    }
}

enum class ScreenPosition(val key: String) {
    TOP("top"),
    CENTER("center"),
    BOTTOM("bottom"),
    RATIO_21_9("21:9"),
    ;

    companion object {
        fun of(key: String?): ScreenPosition {
            val normalized = key?.trim()?.lowercase() ?: return CENTER
            if (normalized == "21:9" || normalized == "21_9" || normalized == "ultrawide") {
                return RATIO_21_9
            }
            return values().firstOrNull { it.key == normalized } ?: CENTER
        }
    }
}

/**
 * Where the game picture sits inside the stream surface, in the surface's
 * own coordinates. The picture keeps its own aspect ratio (or 21:9 when selected),
 * fitted inside [width] x [height].
 */
data class VideoRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    val isEmpty: Boolean get() = width <= 0f || height <= 0f
}

fun resolveVideoRect(
    width: Float,
    height: Float,
    position: ScreenPosition,
    streamAspect: Float = 16f / 9f,
): VideoRect {
    if (width <= 0f || height <= 0f) return VideoRect(0f, 0f, 0f, 0f)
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
    return VideoRect(x = (width - fittedWidth) / 2f, y = y, width = fittedWidth, height = fittedHeight)
}

enum class HandshakePhase(val progress: Float, val labelRes: Int) {
    AUTH(0.15f, R.string.stream_stage_auth),
    PROVISIONING(0.32f, R.string.stream_stage_provisioning),
    QUEUE(0.45f, R.string.stream_stage_queue),
    OFFER(0.6f, R.string.stream_stage_offer),
    ICE(0.8f, R.string.stream_stage_ice),
    MEDIA(0.95f, R.string.stream_stage_media),
    ;

    companion object {
        fun of(phase: StreamPhase): HandshakePhase = when (phase) {
            StreamPhase.IDLE, StreamPhase.AUTHENTICATING -> AUTH
            StreamPhase.PROVISIONING -> PROVISIONING
            StreamPhase.QUEUED -> QUEUE
            StreamPhase.NEGOTIATING -> OFFER
            StreamPhase.CONNECTING_ICE -> ICE
            StreamPhase.WAITING_MEDIA, StreamPhase.CONNECTED -> MEDIA
            StreamPhase.RECONNECTING -> ICE
            StreamPhase.FAILED, StreamPhase.ENDED -> AUTH
        }
    }
}

object QueueEta {
    fun smooth(observedMinutes: Int, elapsedSeconds: Int, previousMinutes: Int?): Int {
        val elapsedMinutes = elapsedSeconds / 60.0
        val decayed = if (observedMinutes > 0) {
            max(1, ceil(observedMinutes - elapsedMinutes).toInt())
        } else {
            0
        }
        if (previousMinutes == null || previousMinutes <= 0) return decayed
        if (decayed <= 0) return previousMinutes
        if (decayed < previousMinutes) return decayed
        if (decayed - previousMinutes >= 2) return decayed
        return previousMinutes
    }

    fun formatMinutes(minutes: Int): String = when {
        minutes < 60 -> "${minutes}m"
        else -> {
            val h = minutes / 60
            val m = minutes % 60
            if (m == 0) "${h}h" else "${h}h ${m}m"
        }
    }
}

object GameTimeWarnings {
    private const val FIVE_MIN = 300
    private const val ONE_MIN = 60

    fun check(secondsLeft: Int, fired: Set<Int>): Int? {
        if (secondsLeft <= 0) return null
        if (secondsLeft <= ONE_MIN && ONE_MIN !in fired) return ONE_MIN
        if (secondsLeft <= FIVE_MIN && FIVE_MIN !in fired) return FIVE_MIN
        return null
    }
}

class MenuLongPress(
    private val holdMs: Long = 1000L,
    private val onLongPress: () -> Unit,
    private val onTap: () -> Unit,
) {
    private var downAt = -1L
    private var fired = false

    fun down(nowMs: Long) {
        downAt = nowMs
        fired = false
    }

    fun tick(nowMs: Long) {
        if (downAt < 0L || fired) return
        if (nowMs - downAt >= holdMs) {
            fired = true
            onLongPress()
        }
    }

    fun up(nowMs: Long) {
        if (downAt < 0L) return
        val wasDown = downAt
        downAt = -1L
        if (!fired && nowMs - wasDown >= 0L) onTap()
        fired = false
    }

    fun cancel() {
        downAt = -1L
        fired = false
    }
}

data class PerfRow(val labelRes: Int, val value: String)

object PerfRows {
    private const val BITS_PER_MB = 1_000_000.0
    private const val MS_PER_SECOND = 1000.0
    private const val NANOS_PER_MS = 1_000_000.0

    fun from(s: StreamPerfSnapshot): List<PerfRow> = buildList {
        val resolution = when {
            s.width > 0 && s.height > 0 -> {
                val fps = if (s.fps > 0.0) " ${s.fps.roundToInt()}" else ""
                "${s.width}x${s.height}$fps"
            }
            s.fps > 0.0 -> "${s.fps.roundToInt()} fps"
            else -> "-"
        }
        add(PerfRow(R.string.stream_stat_resolution, resolution))
        val bitrate = if (s.bitrateBps > 0L) {
            String.format(java.util.Locale.ROOT, "%.1f Mbps", s.bitrateBps / BITS_PER_MB)
        } else {
            "-"
        }
        add(PerfRow(R.string.stream_stat_bitrate, bitrate))
        val decode = if (s.framesDecoded > 0L) {
            String.format(java.util.Locale.ROOT, "%.1f ms", (s.totalDecodeTimeSec / s.framesDecoded) * MS_PER_SECOND)
        } else {
            "-"
        }
        add(PerfRow(R.string.stream_stat_decode, decode))
        val render = if (s.renderSamples > 0L) {
            String.format(java.util.Locale.ROOT, "%.1f ms", (s.renderTimeNanos / s.renderSamples) / NANOS_PER_MS)
        } else {
            "-"
        }
        add(PerfRow(R.string.stream_stat_render, render))
        add(PerfRow(R.string.stream_stat_packet_loss, String.format(java.util.Locale.ROOT, "%.2f%%", s.packetLossPercent)))
        val rtt = if (s.rttMs >= 0.0) "${s.rttMs.roundToInt()} ms" else "-"
        add(PerfRow(R.string.stream_stat_rtt, rtt))
        val dropped = s.framesDropped + s.framesLost
        add(PerfRow(R.string.stream_stat_frames_lost, dropped.toString()))
    }
}
