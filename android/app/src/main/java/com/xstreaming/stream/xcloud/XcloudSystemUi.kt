package com.xstreaming.stream.xcloud

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.xstreaming.stream.StreamPrompt
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The stream screen's handleSystemUiEvent()/handleStreamingMessage() from
 * native-stream/index.tsx, minus the UI: turns message-channel targets into
 * [StreamPrompt]s and answers the ones the screen never needs to see.
 *
 * Also intercepts external HTTP/HTTPS link requests (e.g. gacha/wish history
 * web pages in Genshin Impact and Wuthering Waves) and logs unhandled targets
 * (with URL query strings masked) via [trace] for diagnostics.
 */
internal class XcloudSystemUi(
    private val emit: (StreamPrompt) -> Unit,
    /** True once the user asked to leave: every prompt is then cancelled at once. */
    private val exiting: () -> Boolean = { false },
    /** Optional trace logger (never receives full query strings / authkeys). */
    private val trace: (String) -> Unit = {},
) {
    private val loggedUnknownTargets = HashSet<String>()

    fun onSystemUi(message: XcloudIncomingMessage): Boolean {
        if (message.target.isEmpty()) return false
        if (exiting()) {
            if (message.isTransaction) message.completion?.cancel()
            return true
        }
        val payload = message.payload.asObjectOrNull() ?: JsonObject()
        return when (message.target) {
            SHOW_MESSAGE_DIALOG -> {
                emit(messageDialog(message, payload))
                true
            }
            SHOW_GAME_TIME -> {
                gameTime(payload)?.let(emit)
                if (message.isTransaction) message.completion?.cancel()
                true
            }
            SHOW_VIRTUAL_KEYBOARD -> {
                emit(textInput(message, payload))
                true
            }
            else -> {
                val urlInfo = extractExternalUrl(message, payload, requireUrlTarget = false)
                if (urlInfo != null) {
                    trace("systemUi: external url target=${message.target} tx=${message.isTransaction} url=${sanitizeForTrace(urlInfo.url)}")
                    emit(externalUrl(message, urlInfo))
                    true
                } else {
                    traceUnknown("systemUi", message, payload)
                    false
                }
            }
        }
    }

    /**
     * Touch-control layout requests: xCloud's own touch layouts are not used, so decline them.
     * Also intercepts URL/browser/launch targets arriving outside the systemUi prefix.
     */
    fun onMessage(message: XcloudIncomingMessage): Boolean {
        if (message.target.startsWith(TOUCH_CONTROLS_SCOPE)) {
            if (message.isTransaction) message.completion?.cancel()
            return true
        }
        val payload = message.payload.asObjectOrNull() ?: JsonObject()
        val urlInfo = extractExternalUrl(message, payload, requireUrlTarget = true)
        if (urlInfo != null) {
            if (exiting()) {
                if (message.isTransaction) message.completion?.cancel()
                return true
            }
            trace("message: external url target=${message.target} tx=${message.isTransaction} url=${sanitizeForTrace(urlInfo.url)}")
            emit(externalUrl(message, urlInfo))
            return true
        }
        if (isUrlLikeTarget(message.target)) {
            traceUnknown("message", message, payload)
        }
        return false
    }

    private fun messageDialog(message: XcloudIncomingMessage, payload: JsonObject): StreamPrompt.MessageDialog {
        val buttons = (1..3).mapNotNull { n ->
            payload.string("CommandLabel$n")?.takeIf { it.isNotEmpty() }
                ?.let { StreamPrompt.MessageDialog.Button(it, n - 1) }
        }
        val defaultIndex = payload.int("DefaultIndex") ?: 0
        val responded = AtomicBoolean(false)
        // A dialog the service cancelled (SenderCancel) must not answer later.
        message.completion?.setOnRemoteCancellation { responded.set(true) }
        return StreamPrompt.MessageDialog(
            title = payload.string("TitleText").orEmpty(),
            content = payload.string("ContentText").orEmpty(),
            buttons = buttons,
            defaultIndex = defaultIndex,
            cancelIndex = payload.int("CancelIndex") ?: defaultIndex,
            respond = { result ->
                if (responded.compareAndSet(false, true) && message.isTransaction) {
                    message.completion?.complete(JsonObject().apply { addProperty("Result", result) }.toString())
                }
            },
        )
    }

    private fun textInput(message: XcloudIncomingMessage, payload: JsonObject): StreamPrompt.TextInput {
        val answered = AtomicBoolean(false)
        message.completion?.setOnRemoteCancellation { answered.set(true) }
        return StreamPrompt.TextInput(
            title = payload.string("TitleText").orEmpty(),
            description = payload.string("DescriptionText").orEmpty(),
            defaultText = payload.string("DefaultText").orEmpty(),
            maxLength = payload.int("MaxLength")?.takeIf { it > 0 },
            inputScope = payload.int("InputScope") ?: 0,
            submit = { text ->
                if (answered.compareAndSet(false, true) && message.isTransaction) {
                    if (text != null) {
                        message.completion?.complete(JsonObject().apply { addProperty("Text", text) }.toString())
                    } else {
                        message.completion?.cancel()
                    }
                }
            },
        )
    }

    private fun externalUrl(message: XcloudIncomingMessage, info: ExternalUrlInfo): StreamPrompt.ExternalUrl {
        val responded = AtomicBoolean(false)
        message.completion?.setOnRemoteCancellation { responded.set(true) }
        return StreamPrompt.ExternalUrl(
            url = info.url,
            title = info.title,
            respond = { accepted ->
                if (responded.compareAndSet(false, true) && message.isTransaction) {
                    if (accepted) {
                        message.completion?.complete("{}")
                    } else {
                        message.completion?.cancel()
                    }
                }
            },
        )
    }

    private fun traceUnknown(kind: String, message: XcloudIncomingMessage, payload: JsonObject) {
        val key = "$kind:${message.target}"
        synchronized(loggedUnknownTargets) {
            if (loggedUnknownTargets.size >= MAX_LOGGED_UNKNOWN || !loggedUnknownTargets.add(key)) return
        }
        val keys = payload.entrySet().joinToString(",") { it.key }
        trace("$kind: unhandled target=${message.target} tx=${message.isTransaction} keys=[$keys]")
    }

    private data class ExternalUrlInfo(val url: String, val title: String)

    companion object {
        const val SHOW_MESSAGE_DIALOG = "/streaming/systemUi/messages/ShowMessageDialog"
        const val SHOW_VIRTUAL_KEYBOARD = "/streaming/systemUi/messages/ShowVirtualKeyboard"
        const val SHOW_GAME_TIME = "/streaming/systemUi/messages/ShowGameTimeNotification"
        const val TOUCH_CONTROLS_SCOPE = "/streaming/touchcontrols"

        private const val MAX_URL_SEARCH_DEPTH = 3
        private const val MAX_LOGGED_UNKNOWN = 30

        /**
         * Combine the RN stream screen's UIs (10 dialog, 19 virtual keyboard, 42 game time) with
         * Message.ts's default list so xCloud forwards external link / system UI messages instead of
         * suppressing them server-side.
         */
        val SUPPORTED_SYSTEM_UIS =
            (listOf(10, 19, 42) + XcloudMessageChannel.DEFAULT_SUPPORTED_SYSTEM_UIS).distinct()

        private val URL_KEYS = setOf(
            "uri",
            "url",
            "launchuri",
            "targeturi",
            "weburl",
            "externalurl",
            "destinationuri",
            "appuri",
            "link",
            "href",
            "deeplink",
            "pageurl",
            "redirecturl",
            "address",
        )

        private val URL_TITLE_KEYS = listOf("TitleText", "Title", "title", "DisplayName", "Name")

        private val URL_TARGET_KEYWORDS = listOf(
            "uri",
            "url",
            "browser",
            "webview",
            "link",
            "showapplication",
            "launch",
            "openexternal",
            "redirect",
        )

        /** gameTime.ts parseGameTime(): {"SecondsLeft": 1800, "IsTimerActive": true}. */
        fun gameTime(payload: JsonObject): StreamPrompt.GameTime? {
            val seconds = payload.get("SecondsLeft")?.let { runCatching { it.asDouble }.getOrNull() } ?: return null
            if (!seconds.isFinite() || seconds < 0) return null
            val active = payload.get("IsTimerActive")?.let { runCatching { it.asBoolean }.getOrNull() } == true
            return StreamPrompt.GameTime(seconds.toLong(), active)
        }

        private fun isUrlLikeTarget(target: String): Boolean {
            val lower = target.lowercase(Locale.ROOT)
            return URL_TARGET_KEYWORDS.any { lower.contains(it) }
        }

        private fun extractExternalUrl(
            message: XcloudIncomingMessage,
            payload: JsonObject,
            requireUrlTarget: Boolean,
        ): ExternalUrlInfo? {
            if (requireUrlTarget && !isUrlLikeTarget(message.target)) return null
            val url = findHttpUrl(message.payload, depth = 0, allowAnyKey = !requireUrlTarget)
                ?: if (!requireUrlTarget && message.content.isNotBlank()) {
                    sanitizeHttpUrl(message.content.trim().removeSurrounding("\""))
                } else {
                    null
                }
                ?: return null
            val title = URL_TITLE_KEYS.firstNotNullOfOrNull { key ->
                payload.string(key)?.trim()?.takeIf {
                    it.isNotEmpty() && !it.startsWith("http://", ignoreCase = true) &&
                        !it.startsWith("https://", ignoreCase = true)
                }
            }.orEmpty()
            return ExternalUrlInfo(url = url, title = title)
        }

        private fun findHttpUrl(element: JsonElement?, depth: Int, allowAnyKey: Boolean): String? {
            if (element == null || element.isJsonNull || depth > MAX_URL_SEARCH_DEPTH) return null
            if (element.isJsonPrimitive) {
                val prim = element.asJsonPrimitive
                if (prim.isString) {
                    val text = prim.asString.trim()
                    sanitizeHttpUrl(text)?.let { return it }
                    if (depth < MAX_URL_SEARCH_DEPTH && text.startsWith("{")) {
                        parseJson(text)?.let { nested ->
                            findHttpUrl(nested, depth + 1, allowAnyKey)?.let { return it }
                        }
                    }
                }
                return null
            }
            if (element.isJsonObject) {
                val obj = element.asJsonObject
                for ((key, value) in obj.entrySet()) {
                    if (key.lowercase(Locale.ROOT) in URL_KEYS) {
                        findHttpUrl(value, depth + 1, allowAnyKey = true)?.let { return it }
                    }
                }
                if (allowAnyKey) {
                    for ((_, value) in obj.entrySet()) {
                        if (value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                            sanitizeHttpUrl(value.asString.trim())?.let { return it }
                        }
                    }
                    for ((_, value) in obj.entrySet()) {
                        if (value.isJsonObject || value.isJsonArray) {
                            findHttpUrl(value, depth + 1, allowAnyKey = true)?.let { return it }
                        }
                    }
                }
                return null
            }
            if (element.isJsonArray && allowAnyKey) {
                for (item in element.asJsonArray) {
                    findHttpUrl(item, depth + 1, allowAnyKey = true)?.let { return it }
                }
            }
            return null
        }

        /** Pure JVM HTTP/HTTPS validator; keeps exact query parameters intact. */
        internal fun sanitizeHttpUrl(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            val lower = trimmed.lowercase(Locale.ROOT)
            if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
            if (trimmed.any { it <= ' ' }) return null
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                if ((scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()) trimmed else null
            } catch (_: Exception) {
                null
            }
        }

        /** Masks query strings so authkeys never end up in shared debug logs. */
        internal fun sanitizeForTrace(url: String): String = try {
            val uri = URI(url)
            val host = uri.host.orEmpty()
            val path = uri.rawPath.orEmpty().take(48)
            val queryTag = if (!uri.rawQuery.isNullOrEmpty()) "?<masked>" else ""
            "${uri.scheme}://$host$path$queryTag"
        } catch (_: Exception) {
            "<invalid-url>"
        }

        private fun JsonObject.int(key: String): Int? {
            val v = get(key) ?: return null
            if (!v.isJsonPrimitive || !v.asJsonPrimitive.isNumber) return null
            return v.asInt
        }
    }
}
