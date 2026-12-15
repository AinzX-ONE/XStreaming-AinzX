package com.xstreaming.stream.ui.video

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.ViewGroup
import com.tencent.mmkv.MMKV
import com.xstreaming.settings.DisplayOptions
import com.xstreaming.settings.defaultSettings
import com.xstreaming.stream.ui.ScreenPosition
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.RendererCommon
import org.webrtc.RendererCommon.ScalingType
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * Native replacement for RTCFsrVideoView / RTCFsrVideoViewManager: hosts WebRTC's
 * [SurfaceViewRenderer] inside a [ViewGroup] that positions the picture inside the play
 * surface, swaps in [FsrDrawer] when FSR is enabled, and drives frame-rate requests and
 * render-time/first-frame callbacks directly in Kotlin.
 */
class StreamVideoView(
    context: Context,
    private val eglContext: EglBase.Context,
    private val onFirstFrame: () -> Unit,
    private val onFrameRendered: (renderNanos: Long) -> Unit,
    private val onFrameSize: (width: Int, height: Int) -> Unit,
) : ViewGroup(context), VideoSink {

    private var position: ScreenPosition = if (isDefault21x9Enabled()) {
        ScreenPosition.RATIO_21_9
    } else {
        ScreenPosition.CENTER
    }
    private var lastControllerPosition: ScreenPosition? = null
    private var fsrEnabled = false
    private var fsrOptions: DisplayOptions = defaultSettings.fsrDisplayOptions
    private var preferredFps = 0f

    private var frameWidth = 0
    private var frameHeight = 0
    private var frameRotation = 0
    private val layoutLock = Any()

    private var initialized = false
    private var rendererIndex = 0
    private var firstFrameReported = false
    private var appliedFrameRate = -1f
    private var lastFrameAtMs = 0L

    private var renderer: SurfaceViewRenderer = buildRenderer()

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(renderer)
    }

    private fun buildRenderer(): SurfaceViewRenderer {
        val next = SurfaceViewRenderer(context)
        next.setEnableHardwareScaler(false)
        next.setScalingType(ScalingType.SCALE_ASPECT_FIT)
        next.setZOrderMediaOverlay(false)
        next.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                appliedFrameRate = -1f
                applyPreferredFrameRate()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                applyPreferredFrameRate()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                appliedFrameRate = -1f
            }
        })
        return next
    }

    private fun ensureInitialized() {
        if (initialized) return
        initialized = true
        val drawer = if (fsrEnabled) FsrDrawer(fsrOptions) else GlRectDrawer()
        renderer.init(
            eglContext,
            object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() {
                    if (!firstFrameReported) {
                        firstFrameReported = true
                        post { onFirstFrame() }
                    }
                }

                override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
                    val changed = synchronized(layoutLock) {
                        val same = videoWidth == frameWidth && videoHeight == frameHeight && rotation == frameRotation
                        frameWidth = videoWidth
                        frameHeight = videoHeight
                        frameRotation = rotation
                        !same
                    }
                    if (changed) {
                        post {
                            requestLayout()
                            val (w, h) = displayedFrameSize()
                            if (w > 0 && h > 0) onFrameSize(w, h)
                        }
                    }
                }
            },
            EglBase.CONFIG_PLAIN,
            drawer,
        )
    }

    fun displayedFrameSize(): Pair<Int, Int> = synchronized(layoutLock) {
        if (frameRotation % 180 == 0) frameWidth to frameHeight else frameHeight to frameWidth
    }

    override fun onFrame(frame: VideoFrame) {
        if (!initialized) return
        val nowMs = SystemClock.elapsedRealtime()
        if (lastFrameAtMs != 0L) {
            val deltaNanos = ((nowMs - lastFrameAtMs).coerceIn(1L, 100L)) * 1_000_000L
            onFrameRendered(deltaNanos)
        }
        lastFrameAtMs = nowMs
        renderer.onFrame(frame)
    }

    fun setScreenPosition(value: ScreenPosition) {
        val changed = synchronized(layoutLock) {
            if (lastControllerPosition == null) {
                lastControllerPosition = value
                val target = if (value == ScreenPosition.CENTER && isDefault21x9Enabled()) {
                    ScreenPosition.RATIO_21_9
                } else {
                    value
                }
                if (position == target) false else {
                    position = target
                    true
                }
            } else if (value != lastControllerPosition) {
                lastControllerPosition = value
                if (position == value) false else {
                    position = value
                    true
                }
            } else {
                false
            }
        }
        if (changed) requestLayout()
    }

    fun setPreferredFps(fps: Int) {
        val target = if (fps > 0) fps.toFloat() else 0f
        if (preferredFps == target) return
        preferredFps = target
        applyPreferredFrameRate()
    }

    fun setFsr(enabled: Boolean, options: DisplayOptions) {
        val changed = fsrEnabled != enabled || (enabled && fsrOptions != options)
        fsrEnabled = enabled
        fsrOptions = options
        if (!initialized) return
        if (changed) {
            recreateRenderer()
        }
    }

    private fun recreateRenderer() {
        val old = renderer
        rendererIndex += 1
        old.release()
        removeView(old)
        initialized = false
        appliedFrameRate = -1f
        lastFrameAtMs = 0L
        renderer = buildRenderer()
        addView(renderer)
        ensureInitialized()
        requestLayout()
    }

    private fun applyPreferredFrameRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val surface = renderer.holder.surface
        if (surface == null || !surface.isValid) return
        val target = if (preferredFps > 0f) preferredFps else 0f
        if (appliedFrameRate == target) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(
                    target,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS,
                )
            } else {
                surface.setFrameRate(target, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
            appliedFrameRate = target
            Log.i(TAG, "Surface frame rate set to ${target}Hz")
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureInitialized()
    }

    fun release() {
        if (initialized) {
            initialized = false
            renderer.release()
        }
        appliedFrameRate = -1f
        lastFrameAtMs = 0L
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        renderer.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        var left = 0
        var top = 0
        var right = width
        var bottom = height
        val is21x9: Boolean
        synchronized(layoutLock) {
            val fw = frameWidth
            val fh = frameHeight
            val rot = frameRotation
            val pos = position
            is21x9 = pos == ScreenPosition.RATIO_21_9 && fw > 0 && fh > 0
            if (fw > 0 && fh > 0) {
                val frameAspect = if (rot % 180 == 0) fw / fh.toFloat() else fh / fw.toFloat()
                val targetAspect = if (pos == ScreenPosition.RATIO_21_9) ASPECT_21_9 else frameAspect
                val size = RendererCommon.getDisplaySize(ScalingType.SCALE_ASPECT_FIT, targetAspect, width, height)
                val verticalSpace = height - size.y
                left = (width - size.x) / 2
                top = when (pos) {
                    ScreenPosition.TOP -> 0
                    ScreenPosition.BOTTOM -> verticalSpace
                    ScreenPosition.CENTER, ScreenPosition.RATIO_21_9 -> verticalSpace / 2
                }
                right = left + size.x
                bottom = top + size.y
            }
        }
        renderer.layout(left, top, right, bottom)
        if (is21x9) {
            val (dispW, dispH) = displayedFrameSize()
            applyLayoutAspect(dispW, dispH)
        } else {
            applyLayoutAspect(right - left, bottom - top)
        }
    }

    private fun applyLayoutAspect(layoutWidth: Int, layoutHeight: Int) {
        val aspect = if (layoutWidth > 0 && layoutHeight > 0) layoutWidth / layoutHeight.toFloat() else 0f
        eglRenderer()?.let { runCatching { it.setLayoutAspectRatio(aspect) } }
    }

    private fun eglRenderer(): EglRenderer? = runCatching {
        SurfaceViewRenderer::class.java.getDeclaredField("eglRenderer").apply { isAccessible = true }.get(renderer) as? EglRenderer
    }.getOrNull()

    companion object {
        private const val TAG = "StreamVideoView"
        private const val ASPECT_21_9 = 21f / 9f
        const val KEY_DEFAULT_21_9 = "xbox_default_aspect_21_9"

        fun isDefault21x9Enabled(): Boolean = runCatching {
            MMKV.defaultMMKV().decodeBool(KEY_DEFAULT_21_9, false)
        }.getOrDefault(false)
    }
}
