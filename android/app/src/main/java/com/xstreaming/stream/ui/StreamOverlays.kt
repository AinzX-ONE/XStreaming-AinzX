package com.xstreaming.stream.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.BatteryManager
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.tvFocusRing
import com.xstreaming.stream.StreamPrompt
import com.xstreaming.stream.StreamRequest
import com.xstreaming.stream.StreamState
import com.xstreaming.stream.StreamStats
import kotlinx.coroutines.delay
import java.util.Locale

private data class ProviderMeta(val accent: Color, val badge: String, val label: String)

private fun providerMeta(request: StreamRequest): ProviderMeta = when (request) {
    is StreamRequest.Gfn -> ProviderMeta(Palette.Provider.gfn, "N", "GeForce Now")
    is StreamRequest.XcloudHome -> ProviderMeta(Palette.Provider.xbox, "X", "Xbox Console")
    is StreamRequest.XcloudCloud -> ProviderMeta(Palette.accent, "X", "Xbox Cloud Gaming")
}

/**
 * Port of shared/ui/StreamHandshakeOverlay: the provider chip, the game's
 * title, the phase ladder with a progress rail, and Cancel. The poster
 * backdrop is replaced by the provider-tinted glow the RN screen used when
 * there was no poster (no image loader on the Kotlin side yet).
 */
@Composable
internal fun StreamHandshakeOverlay(
    request: StreamRequest,
    state: StreamState,
    onCancel: () -> Unit,
) {
    val phase = HandshakePhase.of(state) ?: HandshakePhase.LIVE
    val meta = providerMeta(request)
    val progress by animateFloatAsState(phase.percent / 100f)
    val label = stringResource(
        when (phase) {
            HandshakePhase.QUEUE -> R.string.stream_phase_queue
            HandshakePhase.HANDSHAKE -> R.string.stream_phase_handshake
            HandshakePhase.NEGOTIATING -> R.string.stream_phase_negotiating
            HandshakePhase.STARTING -> R.string.stream_phase_starting
            HandshakePhase.RECONNECTING -> R.string.stream_phase_reconnecting
            HandshakePhase.LIVE -> R.string.stream_phase_live
        },
    )
    val position = (state as? StreamState.Queued)?.position
    val etaMinutes = queueEtaMinutes(state)
    val sub = when (phase) {
        HandshakePhase.QUEUE -> when {
            position == null || position <= 0 ->
                if (etaMinutes != null) stringResource(R.string.stream_phase_queue_sub_eta_only, etaMinutes) else ""
            etaMinutes != null -> stringResource(R.string.stream_phase_queue_sub_eta, position, etaMinutes)
            else -> stringResource(R.string.stream_phase_queue_sub, position)
        }
        HandshakePhase.HANDSHAKE -> stringResource(R.string.stream_phase_handshake_sub)
        HandshakePhase.NEGOTIATING -> stringResource(R.string.stream_phase_negotiating_sub)
        HandshakePhase.STARTING -> stringResource(R.string.stream_phase_starting_sub)
        HandshakePhase.RECONNECTING -> stringResource(R.string.stream_phase_reconnecting_sub)
        HandshakePhase.LIVE -> ""
    }

    Box(Modifier.fillMaxSize().background(Palette.black)) {
        GlowBackdrop(meta.accent)
        Row(
            Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.displayCutout).padding(24.dp)
                .background(Palette.surface.copy(alpha = 0.7f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(22.dp).background(meta.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(meta.badge, color = Palette.black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(8.dp))
            Text(meta.label, color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 520.dp).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (request.title.isNotEmpty()) {
                Text(
                    request.title,
                    color = Palette.white,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(20.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = meta.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("${phase.percent}%", color = Palette.textSoft, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = progress,
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = meta.accent,
                trackColor = Palette.surfaceHigh,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                sub,
                color = Palette.textDim,
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(28.dp))
            TextButton(onClick = onCancel, modifier = Modifier.tvFocusRing()) {
                Text(stringResource(R.string.stream_cancel), color = Palette.text)
            }
        }
    }
}

/** Two slow, provider-tinted glows (RN FieldBackdrop). */
@Composable
private fun GlowBackdrop(accent: Color) {
    val transition = rememberInfiniteTransition()
    val driftA by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(9_000), RepeatMode.Reverse))
    val driftB by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(11_000), RepeatMode.Reverse))
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.offset(x = (-60).dp + (61.dp * driftA), y = (-80).dp - (48.dp * driftA))
                .size(340.dp).scale(1f + 0.12f * driftA)
                .background(accent.copy(alpha = 0.16f), CircleShape),
        )
        Box(
            Modifier.align(Alignment.BottomEnd)
                .offset(x = 60.dp + (47.dp * driftB), y = 60.dp - (36.dp * driftB))
                .size(260.dp).scale(1f + 0.12f * driftB)
                .background(accent.copy(alpha = 0.10f), CircleShape),
        )
    }
}

/** Port of PerfPanel: one line of stream stats across the top. */
@Composable
internal fun StreamPerfPanel(
    request: StreamRequest,
    stats: StreamStats?,
    fsr: Boolean,
    hq: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var battery by remember { mutableStateOf(readBattery(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(BATTERY_POLL_MS)
            battery = readBattery(context)
        }
    }
    val region = stats?.regionLabel?.takeIf { request is StreamRequest.Gfn && it.isNotEmpty() }
    val rttLabel = stringResource(R.string.stream_rtt) + (region?.let { "($it)" } ?: "")
    val parts = buildList {
        add(if (stats != null) formatResolution(stats.widthPx, stats.heightPx, fsr, hq) else "-1")
        add("$rttLabel: ${stats?.let { formatStat(it.rttMs, suffix = "ms") } ?: "-1"}")
        add("${stringResource(R.string.stream_fps)}: ${stats?.let { formatStat(it.fps) } ?: "-1"}")
        add(
            "${stringResource(R.string.stream_packet_loss)}: " +
                (stats?.let { String.format(Locale.ROOT, "%.1f%%", it.packetLossPercent) } ?: "-1"),
        )
        add(
            "${stringResource(R.string.stream_bitrate)}: " +
                (stats?.let { formatStat(it.bitrateKbps / 1000.0, decimals = 1, suffix = " Mbps") } ?: "-1"),
        )
        add("${stringResource(R.string.stream_decode_time)}: ${stats?.let { formatStat(it.decodeMs, decimals = 1, suffix = "ms") } ?: "-1"}")
        if (battery >= 0) add(if (battery < 20) "🪫: $battery%" else "🔋: $battery%")
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Text(
            parts.joinToString(" | "),
            color = Palette.white,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .background(Palette.black.copy(alpha = 0.5f), RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

private const val BATTERY_POLL_MS = 120_000L

private fun readBattery(context: Context): Int = try {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: -1
} catch (_: Exception) {
    -1
}

/** Port of GameTimeBanner: "About N min of session time left". */
@Composable
internal fun GameTimeBanner(minutes: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.stream_game_time_warning, minutes),
        color = Palette.white,
        fontSize = 14.sp,
        modifier = modifier
            .background(Palette.black.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
            .border(1.dp, Palette.warning.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** The game's ShowMessageDialog: one button per choice, dismiss = cancel. */
@Composable
internal fun MessagePromptDialog(
    prompt: StreamPrompt.MessageDialog,
    onAnswer: (StreamPrompt.MessageDialog.Button?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onAnswer(null) },
        title = if (prompt.title.isNotEmpty()) ({ Text(prompt.title) }) else null,
        text = if (prompt.content.isNotEmpty()) ({ Text(prompt.content) }) else null,
        confirmButton = {
            Row(horizontalArrangement = Arrangement.End) {
                if (prompt.buttons.isEmpty()) {
                    TextButton(onClick = { onAnswer(null) }, modifier = Modifier.tvFocusRing()) {
                        Text(stringResource(R.string.stream_confirm))
                    }
                } else {
                    prompt.buttons.forEach { button ->
                        TextButton(onClick = { onAnswer(button) }, modifier = Modifier.tvFocusRing()) {
                            Text(button.label)
                        }
                    }
                }
            }
        },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/** The game's ShowVirtualKeyboard: a text field; Confirm submits, Cancel/dismiss sends null. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TextPromptDialog(
    prompt: StreamPrompt.TextInput,
    onAnswer: (String?) -> Unit,
) {
    var text by rememberSaveable(prompt) { mutableStateOf(prompt.defaultText) }
    AlertDialog(
        onDismissRequest = { onAnswer(null) },
        title = { Text(prompt.title.ifEmpty { stringResource(R.string.stream_text_hint) }) },
        text = {
            Column {
                if (prompt.description.isNotEmpty()) {
                    Text(prompt.description, color = Palette.textSoft, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        val max = prompt.maxLength
                        text = if (max != null && max > 0) value.take(max) else value
                    },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(text) }, modifier = Modifier.tvFocusRing()) {
                Text(stringResource(R.string.stream_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(null) }, modifier = Modifier.tvFocusRing()) {
                Text(stringResource(R.string.stream_cancel))
            }
        },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/** Failure, mic and battery notices (RN Alert.alert). */
@Composable
internal fun StreamNoticeDialog(
    notice: StreamNotice,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onAcceptBattery: () -> Unit,
) {
    when (notice) {
        is StreamNotice.ConnectFailed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(notice.title) },
            text = { Text(notice.message) },
            confirmButton = {
                TextButton(onClick = onDismiss, modifier = Modifier.tvFocusRing()) {
                    Text(stringResource(R.string.stream_confirm))
                }
            },
            dismissButton = if (notice.retryable) {
                {
                    TextButton(onClick = onRetry, modifier = Modifier.tvFocusRing()) {
                        Text(stringResource(R.string.stream_retry))
                    }
                }
            } else {
                null
            },
            properties = DialogProperties(dismissOnClickOutside = false),
        )
        is StreamNotice.Info -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(notice.title) },
            text = { Text(notice.message) },
            confirmButton = {
                TextButton(onClick = onDismiss, modifier = Modifier.tvFocusRing()) {
                    Text(stringResource(R.string.stream_confirm))
                }
            },
        )
        StreamNotice.BatteryOptimization -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.stream_warning)) },
            text = { Text(stringResource(R.string.stream_battery_prompt)) },
            confirmButton = {
                TextButton(onClick = onAcceptBattery, modifier = Modifier.tvFocusRing()) {
                    Text(stringResource(R.string.stream_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss, modifier = Modifier.tvFocusRing()) {
                    Text(stringResource(R.string.stream_cancel))
                }
            },
        )
    }
}

/**
 * Confirmation dialog when the game requests opening an external web link
 * (e.g. Genshin Impact wish history or Wuthering Waves convene history).
 */
@Composable
internal fun ExternalUrlPromptDialog(
    prompt: StreamPrompt.ExternalUrl,
    onAnswer: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val host = remember(prompt.url) { runCatching { Uri.parse(prompt.url).host.orEmpty() }.getOrDefault("") }
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        containerColor = Palette.surface,
        title = {
            Text(
                text = "Buka tautan eksternal",
                color = Palette.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Game ingin membuka tautan web. Sesi streaming kamu tidak akan terputus.",
                    color = Palette.textSoft,
                    fontSize = 13.sp,
                )
                if (host.isNotEmpty() || prompt.title.isNotEmpty()) {
                    Text(
                        text = prompt.title.ifEmpty { host },
                        color = Palette.white,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = prompt.url,
                    color = Palette.textDim,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.surfaceHigh)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        },
        confirmButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { copyExternalUrl(context, prompt.url) },
                    modifier = Modifier.tvFocusRing(),
                ) {
                    Text("Salin URL", color = Palette.textSoft)
                }
                TextButton(
                    onClick = { onAnswer(false) },
                    modifier = Modifier
                        .tvFocusRing()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.surfaceHigh)
                        .padding(horizontal = 6.dp),
                ) {
                    Text("Batal", color = Palette.text)
                }
                TextButton(
                    onClick = { onAnswer(true) },
                    modifier = Modifier
                        .tvFocusRing()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.Provider.xbox)
                        .padding(horizontal = 8.dp),
                ) {
                    Text("Lanjutkan", color = Palette.white, fontWeight = FontWeight.Bold)
                }
            }
        },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/**
 * In-app WebView overlay so the player can inspect gacha/wish history and copy
 * tracker URLs without leaving or disconnecting the active cloud stream.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ExternalUrlWebOverlay(
    url: String,
    initialTitle: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var currentUrl by remember(url) { mutableStateOf(url) }
    var pageTitle by remember(url) { mutableStateOf(initialTitle) }
    var loadProgress by remember(url) { mutableStateOf(0) }
    var canGoBack by remember(url) { mutableStateOf(false) }
    var webViewRef by remember(url) { mutableStateOf<WebView?>(null) }

    DisposableEffect(url) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    val host = remember(currentUrl) { runCatching { Uri.parse(currentUrl).host.orEmpty() }.getOrDefault("") }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .pointerInput(Unit) {},
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Palette.surface)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = {
                    val wv = webViewRef
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        onClose()
                    }
                },
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowBack,
                    contentDescription = if (canGoBack) "Sebelumnya" else "Tutup",
                    tint = Palette.white,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = pageTitle.ifBlank { host.ifBlank { "Tautan Eksternal" } },
                    color = Palette.white,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = currentUrl,
                    color = Palette.textSoft,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = { webViewRef?.reload() },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Muat ulang",
                    tint = Palette.textSoft,
                    modifier = Modifier.size(19.dp),
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Palette.surfaceHigh)
                    .clickable(role = Role.Button) { copyExternalUrl(context, currentUrl) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Salin", color = Palette.white, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Palette.surfaceHigh)
                    .clickable(role = Role.Button) { openExternalInBrowser(context, currentUrl) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Browser", color = Palette.white, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Tutup",
                    tint = Palette.white,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = loadProgress / 100f,
                modifier = Modifier.fillMaxWidth().height(2.5.dp),
                color = Palette.Provider.xbox,
                trackColor = Palette.surfaceHigh,
            )
        } else {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.text.copy(alpha = 0.08f)))
        }

        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    runCatching {
                        val cookies = CookieManager.getInstance()
                        cookies.setAcceptCookie(true)
                        cookies.setAcceptThirdPartyCookies(this, true)
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                            if (!startedUrl.isNullOrBlank()) currentUrl = startedUrl
                            canGoBack = view?.canGoBack() == true
                        }

                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            if (!finishedUrl.isNullOrBlank()) currentUrl = finishedUrl
                            canGoBack = view?.canGoBack() == true
                            loadProgress = 100
                        }

                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val target = request?.url ?: return false
                            val scheme = target.scheme?.lowercase(Locale.ROOT).orEmpty()
                            if (scheme == "https" || scheme == "http") return false
                            if (scheme == "javascript" || scheme == "file" || scheme == "content" || scheme == "data") {
                                return true
                            }
                            runCatching {
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                            return true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank()) pageTitle = title
                        }
                    }
                    loadUrl(url)
                    webViewRef = this
                }
            },
        )
    }
}

private fun copyExternalUrl(context: Context, url: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("External URL", url))
        Toast.makeText(context, "URL disalin ke clipboard", Toast.LENGTH_SHORT).show()
    }
}

private fun openExternalInBrowser(context: Context, url: String) {
    val scheme = runCatching { Uri.parse(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
    if (scheme != "http" && scheme != "https") return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure {
        Toast.makeText(context, "Tidak ada browser untuk membuka tautan", Toast.LENGTH_SHORT).show()
    }
}
