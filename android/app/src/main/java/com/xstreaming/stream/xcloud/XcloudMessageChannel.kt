package com.xstreaming.stream.xcloud

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.xstreaming.stream.ui.video.StreamVideoView
import java.util.UUID

/** Answers an incoming TransactionStart once: [complete] with content, or [cancel]. */
interface XcloudTransactionCompletion {
    fun complete(content: String)
    fun cancel(reason: String? = null)
    fun setOnRemoteCancellation(callback: () -> Unit)
}

/**
 * A Message or TransactionStart the service sent on the message channel.
 * [payload] is [content] parsed as JSON when it is JSON.
 */
data class XcloudIncomingMessage(
    val id: String,
    val target: String,
    val content: String,
    val payload: JsonElement?,
    val isTransaction: Boolean,
    val completion: XcloudTransactionCompletion?,
)

/**
 * Port of lib/webrtc/Channel/Message.ts: the "message" data channel's
 * messageV1 protocol (handshake, fire-and-forget messages, transactions in
 * both directions, correlation vectors).
 *
 * No WebRTC types here: [send] writes one text frame to the channel and
 * returns false when it is closed. All calls must come from one thread.
 */
class XcloudMessageChannel(
    private val send: (String) -> Boolean,
    private val config: Config,
    private val listener: Listener,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    data class Config(
        val supportedSystemUis: List<Int> = DEFAULT_SUPPORTED_SYSTEM_UIS,
        val touchInputEnabled: Boolean = false,
        val clientInstallId: String = UUID.randomUUID().toString(),
    )

    interface Listener {
        /** The handshake was acked: start the control and input channels. */
        fun onReady()

        /** A target under /streaming/systemUi/messages/; return false when not handled. */
        fun onSystemUi(message: XcloudIncomingMessage): Boolean

        /** Any other target; return false when not handled. */
        fun onMessage(message: XcloudIncomingMessage): Boolean
    }

    /** A transaction this side started; [onResult] gets the reply content or the failure. */
    private class Pending(val target: String, val onResult: (Result<String>) -> Unit)

    private val cvPrefix = newId().replace("-", "")
    private var cvCounter = 0
    private var handshakeReady = false
    private val queue = ArrayList<Pair<String, JsonElement?>>()
    private val openTransactions = LinkedHashMap<String, Pending>()
    private val incomingCancellations = LinkedHashMap<String, (() -> Unit)?>()

    val isReady: Boolean get() = handshakeReady

    fun onOpen() {
        val handshake = JsonObject().apply {
            addProperty("type", "Handshake")
            addProperty("version", HANDSHAKE_VERSION)
            addProperty("id", newId())
            addProperty("cv", nextCv())
        }
        send(handshake.toString())
    }

    fun onClose() = resetRuntimeState()

    fun destroy() = resetRuntimeState()

    fun onMessage(raw: String) {
        val clean = raw.replace("\u0000", "").trim()
        if (clean.isEmpty()) return
        val message = parseJson(clean)?.asObjectOrNull() ?: return
        val id = message.string("id").orEmpty()
        when (message.string("type")) {
            "HandshakeAck" -> onHandshakeAck(message)
            "Message" -> onFireAndForget(id, message)
            "TransactionStart" -> onTransactionStart(id, message)
            "TransactionComplete" -> openTransactions.remove(id)?.onResult?.invoke(
                Result.success(message.string("content").orEmpty()),
            )
            "SenderCancel" -> incomingCancellations.remove(id)?.invoke()
            "ReceiverCancel" -> openTransactions.remove(id)?.onResult?.invoke(
                Result.failure(XcloudTransactionException("Transaction cancelled by receiver", message.string("content"))),
            )
            "Unhandled" -> openTransactions.remove(id)?.onResult?.invoke(
                Result.failure(XcloudTransactionException("No handler found for target: ${message.string("target")}")),
            )
            "Error" -> openTransactions.remove(id)?.onResult?.invoke(
                Result.failure(XcloudTransactionException("Remote side returned an error", message.string("content"))),
            )
            else -> Unit
        }
    }

    /** sendMessage(): queued until the handshake is acked. */
    fun sendMessage(target: String, data: JsonElement?) {
        if (!handshakeReady) {
            queue.add(target to data)
            return
        }
        send(
            JsonObject().apply {
                addProperty("type", "Message")
                addProperty("content", stringifyContent(data))
                addProperty("id", newId())
                addProperty("target", target)
                addProperty("cv", nextCv())
            }.toString(),
        )
    }

    /** sendTransaction(): fails at once before the handshake, like the TS version. */
    fun sendTransaction(target: String, data: JsonElement?, onResult: (Result<String>) -> Unit) {
        if (!handshakeReady) {
            onResult(Result.failure(XcloudTransactionException("message channel not ready to send target: $target")))
            return
        }
        val id = newId()
        openTransactions[id] = Pending(target, onResult)
        val sent = send(
            JsonObject().apply {
                addProperty("type", "TransactionStart")
                addProperty("content", stringifyContent(data))
                addProperty("id", id)
                addProperty("target", target)
                addProperty("cv", nextCv())
            }.toString(),
        )
        if (!sent) {
            openTransactions.remove(id)
            onResult(Result.failure(XcloudTransactionException("message channel closed")))
        }
    }

    private fun onHandshakeAck(message: JsonObject) {
        if (message.string("version") != HANDSHAKE_VERSION || handshakeReady) return
        handshakeReady = true
        listener.onReady()

        sendMessage(
            "/streaming/systemUi/configuration",
            JsonObject().apply {
                add("version", JsonArray().apply { add(0); add(2); add(0) })
                add("systemUis", JsonArray().apply { config.supportedSystemUis.forEach { add(it) } })
            },
        )
        sendMessage(
            "/streaming/properties/clientappinstallidchanged",
            JsonObject().apply { addProperty("clientAppInstallId", config.clientInstallId) },
        )
        sendMessage(
            "/streaming/characteristics/orientationchanged",
            JsonObject().apply { addProperty("orientation", 0) },
        )
        sendMessage(
            "/streaming/characteristics/touchinputenabledchanged",
            JsonObject().apply { addProperty("touchInputEnabled", config.touchInputEnabled) },
        )
        sendMessage("/streaming/characteristics/clientdevicecapabilities", JsonObject())
        val targetWidth = if (StreamVideoView.isDefault20x9Enabled()) 2400 else 1920
        sendMessage(
            "/streaming/characteristics/dimensionschanged",
            JsonObject().apply {
                addProperty("horizontal", targetWidth)
                addProperty("vertical", 1080)
                addProperty("preferredWidth", targetWidth)
                addProperty("preferredHeight", 1080)
                addProperty("safeAreaLeft", 0)
                addProperty("safeAreaTop", 0)
                addProperty("safeAreaRight", targetWidth)
                addProperty("safeAreaBottom", 1080)
                addProperty("supportsCustomResolution", true)
            },
        )

        val pending = ArrayList(queue)
        queue.clear()
        pending.forEach { (target, data) -> sendMessage(target, data) }
    }

    private fun onFireAndForget(id: String, message: JsonObject) {
        val target = message.string("target").orEmpty()
        val handled = dispatch(
            XcloudIncomingMessage(id, target, message.string("content").orEmpty(), null, false, null),
        )
        if (!handled) sendUnhandled(id, target, message.string("cv"))
    }

    private fun onTransactionStart(id: String, message: JsonObject) {
        val target = message.string("target").orEmpty()
        var localCv = incrementCv(message.string("cv"))
        var active = true
        incomingCancellations[id] = null

        val completion = object : XcloudTransactionCompletion {
            override fun cancel(reason: String?) {
                if (!active) return
                active = false
                localCv = incrementCv(localCv)
                send(
                    JsonObject().apply {
                        addProperty("type", "ReceiverCancel")
                        addProperty("id", id)
                        if (reason != null) addProperty("content", reason)
                        addProperty("cv", localCv)
                    }.toString(),
                )
                incomingCancellations.remove(id)
            }

            override fun complete(content: String) {
                if (!active) return
                active = false
                localCv = incrementCv(localCv)
                send(
                    JsonObject().apply {
                        addProperty("type", "TransactionComplete")
                        addProperty("content", content)
                        addProperty("id", id)
                        addProperty("cv", localCv)
                    }.toString(),
                )
                incomingCancellations.remove(id)
            }

            override fun setOnRemoteCancellation(callback: () -> Unit) {
                if (incomingCancellations.containsKey(id)) incomingCancellations[id] = callback
            }
        }

        try {
            val handled = dispatch(
                XcloudIncomingMessage(id, target, message.string("content").orEmpty(), null, true, completion),
            )
            if (!handled) {
                incomingCancellations.remove(id)
                sendUnhandled(id, target, message.string("cv"))
            }
        } catch (e: Exception) {
            incomingCancellations.remove(id)
            send(
                JsonObject().apply {
                    addProperty("type", "Error")
                    addProperty("id", id)
                    addProperty("content", JsonPrimitive(e.message ?: e.toString()).toString())
                    addProperty("cv", localCv)
                }.toString(),
            )
        }
    }

    private fun dispatch(message: XcloudIncomingMessage): Boolean {
        val withPayload = message.copy(payload = parseJson(message.content) ?: JsonPrimitive(message.content))
        return if (message.target.startsWith(SYSTEM_UI_SCOPE)) {
            listener.onSystemUi(withPayload)
        } else {
            listener.onMessage(withPayload)
        }
    }

    private fun sendUnhandled(id: String, target: String, cv: String?) {
        send(
            JsonObject().apply {
                addProperty("type", "Unhandled")
                addProperty("id", id)
                addProperty("target", target)
                addProperty("cv", incrementCv(cv))
            }.toString(),
        )
    }

    private fun resetRuntimeState() {
        handshakeReady = false
        queue.clear()
        val open = LinkedHashMap(openTransactions)
        openTransactions.clear()
        open.forEach { (id, pending) ->
            pending.onResult(Result.failure(XcloudTransactionException("message channel closed")))
            send(
                JsonObject().apply {
                    addProperty("type", "SenderCancel")
                    addProperty("id", id)
                    addProperty("content", "channel closing")
                    addProperty("cv", nextCv())
                }.toString(),
            )
        }
        val incoming = ArrayList(incomingCancellations.keys)
        incomingCancellations.clear()
        incoming.forEach { id ->
            send(
                JsonObject().apply {
                    addProperty("type", "ReceiverCancel")
                    addProperty("id", id)
                    addProperty("content", "channel closing")
                    addProperty("cv", nextCv())
                }.toString(),
            )
        }
    }

    private fun nextCv(): String {
        cvCounter += 1
        return "$cvPrefix.$cvCounter"
    }

    internal fun incrementCv(cv: String?): String {
        if (cv.isNullOrEmpty()) return nextCv()
        val parts = cv.split('.').toMutableList()
        val last = parts.last().toLongOrNull()
        if (last != null) {
            parts[parts.size - 1] = (last + 1).toString()
            return parts.joinToString(".")
        }
        return "$cv.1"
    }

    companion object {
        const val HANDSHAKE_VERSION = "messageV1"
        const val SYSTEM_UI_SCOPE = "/streaming/systemUi/messages/"

        /** Message.ts's default; the RN stream screen sends [10, 19, 42] instead. */
        val DEFAULT_SUPPORTED_SYSTEM_UIS = listOf(10, 19, 31, 27, 32, -44, 40, 41, -43)

        private fun stringifyContent(content: JsonElement?): String = when {
            content == null || content.isJsonNull -> "{}"
            content.isJsonPrimitive && content.asJsonPrimitive.isString -> content.asString
            else -> content.toString()
        }
    }
}

class XcloudTransactionException(message: String, val reason: String? = null) : Exception(message)
