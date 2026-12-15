package com.xstreaming.stream.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** The Activity behind a Compose context, if any. */
internal fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * While the stream screen is shown: immersive full screen drawn under the cutout, and the screen
 * kept on; and, once the stream is live ([landscape]), landscape (phones/tablets only, as RN's
 * Orientation.lockToLandscape skipped TVs). The waiting screen (queue, connecting) keeps the
 * orientation the player came in with. Everything is put back when the screen leaves.
 */
@Composable
internal fun StreamWindowEffect(isTelevision: Boolean, landscape: Boolean = true) {
    val context = LocalContext.current
    // Once live, the lock stays for the rest of the screen's life (a reconnect must not flip back to portrait).
    DisposableEffect(context, isTelevision, landscape) {
        val activity = context.findActivity()
        if (activity != null && !isTelevision && landscape) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose { }
    }
    DisposableEffect(context, isTelevision) {
        val activity = context.findActivity()
        if (activity == null) {
            onDispose { }
        } else {
            val window = activity.window
            val previousOrientation = activity.requestedOrientation
            val previousCutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode
            } else {
                0
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val attrs = window.attributes
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = attrs
            }
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val insets = WindowCompat.getInsetsController(window, window.decorView)
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())

            onDispose {
                insets.show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(window, true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val attrs = window.attributes
                    attrs.layoutInDisplayCutoutMode = previousCutout
                    window.attributes = attrs
                }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (!isTelevision) activity.requestedOrientation = previousOrientation
            }
        }
    }
}

/**
 * Keeps the Wi-Fi radio out of power save while streaming (the RN app's
 * WifiPerformanceModule): WIFI_MODE_FULL_LOW_LATENCY on Android 10+, else
 * WIFI_MODE_FULL_HIGH_PERF.
 */
internal class StreamWifiLock(context: Context) {
    private val appContext = context.applicationContext
    private var lock: WifiManager.WifiLock? = null

    fun acquire() {
        try {
            val current = lock ?: run {
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifi.createWifiLock(mode, "XStreaming:stream-kt").also {
                    it.setReferenceCounted(false)
                    lock = it
                }
            }
            if (!current.isHeld) current.acquire()
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            lock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }
}
