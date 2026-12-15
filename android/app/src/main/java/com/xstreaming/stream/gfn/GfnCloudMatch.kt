package com.xstreaming.stream.gfn

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xstreaming.core.data.CoreHttp
import com.xstreaming.core.data.KeyValueStore
import com.xstreaming.core.diag.Diagnostics
import com.xstreaming.gfn.GfnIceServerInfo
import com.xstreaming.gfn.GfnSessionInfo
import com.xstreaming.gfn.GfnStreamSettingsInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * GeForce NOW CloudMatch session layer -- port of
 * features/gfn-session/api/session.ts. Requests a game session from NVIDIA's
 * CloudMatch service, polls it until a GPU seat is ready, and resolves the
 * WebRTC signaling endpoint + ICE servers [com.xstreaming.gfn.GfnWebRtcClient]
 * connects to. Only the WebRTC (usage=14) signaling path is handled.
 *
 * The pure parts (request body, response parsing, region and error text) are
 * in [GfnCloudMatchCodec] so they can be unit-tested without a network.
 */

data class GfnStreamSettings(
    /** e.g. "1920x1080" */
    val resolution: String = "1920x1080",
    val fps: Int = 60,
    val maxBitrateMbps: Double = 30.0,
    /** Wire codec: "H264" | "H265" | "AV1". */
    val codec: String = "H264",
) {
    fun toInfo(): GfnStreamSettingsInfo = GfnStreamSettingsInfo(resolution, fps, maxBitrateMbps, codec)
}

data class GfnIceServer(val urls: List<String>, val username: String? = null, val credential: String? = null)

/** The resolved session, ready for the signaling/WebRTC stage. */
data class GfnCloudMatchSession(
    val sessionId: String,
    /** CloudMatch status: 1=setup/queue, 2=ready, 3=streaming, >3 terminal (except 6=cleanup). */
    val status: Int,
    val queuePosition: Int? = null,
    val seatSetupStep: Int? = null,
    val serverIp: String = "",
    /** wss://host:443/nvst/ */
    val signalingUrl: String = "",
    /** connectionInfo[] summary + the entry chosen for signaling (diagnostics). */
    val signalingDiag: String = "",
    /** How the server understood the request (diagnostics). */
    val transportSummary: String = "",
    /** What else the server's session object says (diagnostics). */
    val sessionDiag: String = "",
    val iceServers: List<GfnIceServer> = emptyList(),
    val streamingBaseUrl: String = "",
    val clientId: String = "",
    val deviceId: String = "",
    val gpuType: String? = null,
    /** The settings this session was requested with; the nvstSdp must match them. */
    val settings: GfnStreamSettings = GfnStreamSettings(),
) {
    val isReady: Boolean get() = status == 2 || status == 3

    /** Terminal states other than setup(1)/ready(2)/streaming(3)/cleanup(6). */
    val isFailed: Boolean get() = status > 3 && status != 6

    fun toWebRtcSession(): GfnSessionInfo = GfnSessionInfo(
        sessionId = sessionId,
        signalingUrl = signalingUrl,
        iceServers = iceServers.map { GfnIceServerInfo(it.urls, it.username, it.credential) },
        settings = settings.toInfo(),
    )
}

data class GfnLaunchProgress(val status: Int, val queuePosition: Int?, val seatSetupStep: Int?)

class GfnCloudMatchException(
    message: String,
    val errorCode: Long? = null,
    /** The HTTP status of the failed call; null when the failure was not an HTTP answer. */
    val httpStatus: Int? = null,
    /** The raw error body of the failed call (for the app log only; never shown to the user). */
    val responseBody: String = "",
) : IOException(message)

object GfnCloudMatchCodec {
    const val DEFAULT_BASE_URL = "https://prod.cloudmatchbeta.nvidiagrid.net"
    const val GFN_USER_AGENT = "GFN-PC/30.0 (Windows NT 10.0) BifrostClientSDK/4.9 (38495286)"
    const val GFN_CLIENT_VERSION = "2.0.87.131"
    const val GFN_CLIENT_ID = "ec7e38d4-03af-4b58-b131-cfb0495903ab"
    private const val GFN_PLAY_ORIGIN = "https://play.geforcenow.com"
    private const val GFN_PLAY_REFERER = "https://play.geforcenow.com/"

    fun headers(token: String, clientId: String, deviceId: String, includeOrigin: Boolean): Map<String, String> {
        val headers = linkedMapOf(
            "User-Agent" to GFN_USER_AGENT,
            "Authorization" to "GFNJWT $token",
            "Content-Type" to "text/plain",
            "nv-client-id" to clientId,
            // The server only starts a WebRTC streamer (and offers it on the
            // /nvst/ signaling socket) for a browser identity.
            "nv-client-streamer" to "WEBRTC",
            "nv-client-type" to "BROWSER",
            "nv-client-version" to GFN_CLIENT_VERSION,
            "x-device-id" to deviceId,
            "nv-device-os" to "WINDOWS",
            "nv-device-type" to "DESKTOP",
            "nv-device-make" to "UNKNOWN",
            "nv-device-model" to "UNKNOWN",
            "x-nv-client-identity" to GFN_USER_AGENT,
        )
        if (includeOrigin) {
            headers["Origin"] = GFN_PLAY_ORIGIN
            headers["Referer"] = GFN_PLAY_REFERER
        }
        return headers
    }

    fun parseResolution(input: String): Pair<Int, Int> {
        val parts = input.split("x")
        val width = parts.getOrNull(0)?.trim()?.toIntOrNull()
        val height = parts.getOrNull(1)?.trim()?.toIntOrNull()
        if (width == null || height == null || width <= 0 || height <= 0) {
            return 1920 to 1080
        }
        return width to height
    }

    fun codecWireValue(codec: String): Int = when (codec) {
        "AV1" -> 3
        "H265" -> 2
        else -> 1
    }

    private fun meta(key: String, value: String) = JsonObject().apply {
        addProperty("key", key)
        addProperty("value", value)
    }

    fun buildSessionRequestBody(
        appId: String,
        settings: GfnStreamSettings,
        deviceHashId: String,
        subSessionId: String = UUID.randomUUID().toString(),
        timezoneOffsetMs: Long = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong(),
    ): JsonObject {
        val (width, height) = parseResolution(settings.resolution)
        val physical = JsonObject().apply {
            addProperty("horizontalPixels", width)
            addProperty("verticalPixels", height)
        }
        val monitor = JsonObject().apply {
            addProperty("monitorId", 0)
            addProperty("positionX", 0)
            addProperty("positionY", 0)
            addProperty("widthInPixels", width)
            addProperty("heightInPixels", height)
            addProperty("framesPerSecond", settings.fps)
            addProperty("sdrHdrMode", 0)
            add("displayData", JsonObject())
            add("hdr10PlusGamingData", null)
            addProperty("dpi", 0)
        }
        val features = JsonObject().apply {
            addProperty("reflex", settings.fps >= 60)
            addProperty("bitDepth", 0)
            addProperty("cloudGsync", false)
            addProperty("enabledL4S", false)
            addProperty("supportedHidDevices", 0)
            addProperty("profile", 0)
            addProperty("fallbackToLogicalResolution", false)
            addProperty("chromaFormat", 0)
            addProperty("prefilterMode", 0)
            addProperty("prefilterSharpness", 0)
            addProperty("prefilterNoiseReduction", 0)
            addProperty("hudStreamingMode", 0)
            addProperty("maxBitrateKbps", Math.round(settings.maxBitrateMbps * 1000))
            addProperty("codec", codecWireValue(settings.codec))
            addProperty("vsync", false)
            addProperty("dynamicStreamingMode", 3)
            addProperty("audioChannelCount", 2)
        }
        val data = JsonObject().apply {
            addProperty("appId", appId)
            add("internalTitle", null)
            add("availableSupportedControllers", JsonArray().apply { add(2) })
            addProperty("preferredController", 2)
            add("networkTestSessionId", null)
            add("parentSessionId", null)
            addProperty("clientIdentification", "GFN-PC")
            addProperty("deviceHashId", deviceHashId)
            addProperty("clientVersion", "30.0")
            addProperty("sdkVersion", "1.0")
            addProperty("streamerVersion", 1)
            addProperty("clientPlatformName", "windows")
            add("clientRequestMonitorSettings", JsonArray().apply { add(monitor) })
            addProperty("useOps", true)
            addProperty("audioMode", 2)
            add(
                "metaData",
                JsonArray().apply {
                    add(meta("SubSessionId", subSessionId))
                    add(meta("wssignaling", "1"))
                    add(meta("GSStreamerType", "WebRTC"))
                    add(meta("networkType", "Unknown"))
                    add(meta("ClientImeSupport", "0"))
                    add(meta("clientPhysicalResolution", physical.toString()))
                    add(meta("surroundAudioInfo", "2"))
                },
            )
            addProperty("sdrHdrMode", 0)
            add("clientDisplayHdrCapabilities", null)
            addProperty("surroundAudioInfo", 0)
            addProperty("remoteControllersBitmap", 1)
            addProperty("clientTimezoneOffset", timezoneOffsetMs)
            addProperty("enhancedStreamMode", 1)
            // gamepadFriendly (2): ask NVIDIA to launch big-picture/console style.
            addProperty("appLaunchMode", 2)
            addProperty("secureRTSPSupported", false)
            addProperty("partnerCustomData", "")
            addProperty("accountLinked", true)
            addProperty("enablePersistingInGameSettings", false)
            addProperty("userAge", 26)
            add("requestedStreamingFeatures", features)
        }
        return JsonObject().apply { add("sessionRequestData", data) }
    }

    // ---- response parsing ----

    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.int(key: String): Int? {
        val e = get(key) ?: return null
        if (!e.isJsonPrimitive) return null
        val p = e.asJsonPrimitive
        return when {
            p.isNumber -> p.asDouble.takeIf { it.isFinite() }?.toInt()
            p.isString -> p.asString.toIntOrNull()
            else -> null
        }
    }

    private fun JsonObject.str(key: String): String? {
        val e = get(key) ?: return null
        return if (e.isJsonPrimitive) e.asString else null
    }

    /** `ip` may be a string or a string array. */
    private fun ipList(e: JsonElement?): List<String> = when {
        e == null || e.isJsonNull -> emptyList()
        e.isJsonArray -> e.asJsonArray.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
        e.isJsonPrimitive -> listOf(e.asString)
        else -> emptyList()
    }

    fun parseConnections(session: JsonObject): List<GfnConnectionInfo> =
        session.arr("connectionInfo")?.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val c = el.asJsonObject
            GfnConnectionInfo(
                ip = ipList(c.get("ip")),
                port = c.int("port"),
                usage = c.int("usage"),
                resourcePath = c.str("resourcePath"),
                appLevelProtocol = c.int("appLevelProtocol"),
            )
        } ?: emptyList()

    // Extract the host from an rtsps/rtsp/wss/https URL (OpenNOW's extract_host_from_url).
    private fun extractHostFromUrl(url: String): String? {
        for (prefix in listOf("rtsps://", "rtsp://", "wss://", "https://")) {
            if (url.startsWith(prefix)) {
                val host = url.substring(prefix.length).substringBefore(':').substringBefore('/')
                return host.takeIf { it.isNotEmpty() && !it.startsWith(".") }
            }
        }
        return null
    }

    // OpenNOW's streaming_server_ip priority: connectionInfo[usage=14].ip, the
    // host in its resourcePath, then sessionControlInfo.ip (the zone load
    // balancer -- a last resort, /nvst/ 404s there).
    private fun streamingServerIp(session: JsonObject, connections: List<GfnConnectionInfo>): String? {
        connections.firstOrNull { it.usage == 14 }?.let { sig ->
            sig.ip.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
            sig.resourcePath?.let { path -> extractHostFromUrl(path)?.let { return it } }
        }
        val controlIp = ipList(session.obj("sessionControlInfo")?.get("ip")).firstOrNull()
        return controlIp?.takeIf { it.isNotEmpty() }
    }

    fun buildSignalingUrl(serverIp: String, resourcePath: String?): String {
        val raw = resourcePath ?: "/nvst/"
        if (raw.startsWith("wss://")) return raw
        if (raw.startsWith("rtsps://") || raw.startsWith("rtsp://")) {
            val host = raw.replace(Regex("^rtsps?://"), "").substringBefore(':').substringBefore('/')
            if (host.isNotEmpty() && !host.startsWith(".")) {
                return "wss://$host/nvst/"
            }
            return "wss://$serverIp:443/nvst/"
        }
        if (raw.startsWith("/")) return "wss://$serverIp:443$raw"
        return "wss://$serverIp:443/nvst/"
    }

    fun normalizeIceServers(session: JsonObject): List<GfnIceServer> {
        val raw = session.obj("iceServerConfiguration")?.arr("iceServers")
        val servers = raw?.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val o = el.asJsonObject
            val urls = ipList(o.get("urls"))
            if (urls.isEmpty()) null else GfnIceServer(urls, o.str("username"), o.str("credential"))
        } ?: emptyList()
        if (servers.isNotEmpty()) return servers
        // Fallbacks matching NVIDIA's defaults.
        return listOf(
            GfnIceServer(listOf("stun:s1.stun.gamestream.nvidia.com:19308")),
            GfnIceServer(listOf("stun:stun.l.google.com:19302")),
        )
    }

    // How the server echoed our request back: a WebRTC session keeps
    // secureRTSPSupported=false and GSStreamerType=WebRTC.
    private fun describeTransport(session: JsonObject, connections: List<GfnConnectionInfo>): String {
        val request = session.obj("sessionRequestData")
        val type = request?.arr("metaData")
            ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            ?.firstOrNull { it.str("key") == "GSStreamerType" }
            ?.str("value") ?: "-"
        val usages = connections.joinToString(",") { c ->
            "${c.usage ?: "?"}${c.appLevelProtocol?.let { "/p$it" } ?: ""}"
        }
        val rtsps = request?.get("secureRTSPSupported")?.takeIf { it.isJsonPrimitive }?.asString ?: "-"
        val sv = request?.get("streamerVersion")?.takeIf { it.isJsonPrimitive }?.asString ?: "-"
        return "type=$type rtsps=$rtsps sv=$sv status=${session.int("status") ?: "-"} " +
            "conns=${usages.ifEmpty { "-" }}"
    }

    fun toSession(
        payload: JsonObject,
        streamingBaseUrl: String,
        clientId: String,
        deviceId: String,
        settings: GfnStreamSettings,
    ): GfnCloudMatchSession {
        val requestStatus = payload.obj("requestStatus")
        val session = payload.obj("session")
        val sessionId = session?.str("sessionId")
        if (requestStatus?.int("statusCode") != 1 || session == null || sessionId.isNullOrEmpty()) {
            throw GfnCloudMatchException(
                "CloudMatch error: ${requestStatus?.str("statusDescription") ?: "unknown"} " +
                    "(code ${requestStatus?.int("statusCode")})",
                GfnActiveSessions.errorCode(requestStatus),
            )
        }
        val connections = parseConnections(session)
        val endpoint = GfnSignalingEndpoints.select(connections)
        val sigConn = connections.firstOrNull { it.usage == 14 }
        val serverIp = endpoint?.serverIp ?: streamingServerIp(session, connections) ?: ""
        val seatSetup = session.obj("seatSetupInfo")
        return GfnCloudMatchSession(
            sessionId = sessionId,
            status = session.int("status") ?: 1,
            queuePosition = session.int("queuePosition") ?: seatSetup?.int("queuePosition"),
            seatSetupStep = seatSetup?.int("seatSetupStep"),
            serverIp = serverIp,
            signalingUrl = endpoint?.url
                ?: if (serverIp.isNotEmpty()) buildSignalingUrl(serverIp, sigConn?.resourcePath) else "",
            signalingDiag = GfnSignalingEndpoints.describe(connections, endpoint),
            transportSummary = describeTransport(session, connections),
            sessionDiag = GfnSessionDiag.describe(session),
            iceServers = normalizeIceServers(session),
            streamingBaseUrl = streamingBaseUrl,
            clientId = clientId,
            deviceId = deviceId,
            gpuType = session.str("gpuType"),
            settings = settings,
        )
    }

    /**
     * A human-readable reason out of a CloudMatch error body: the requestStatus
     * fields (statusDescription + unifiedErrorCode) over raw JSON.
     */
    fun describeError(status: Int, text: String): String {
        try {
            val body = JsonParser.parseString(text)
            val rs = if (body.isJsonObject) body.asJsonObject.obj("requestStatus") else null
            if (rs != null) {
                val code = rs.get("unifiedErrorCode")?.takeIf { !it.isJsonNull }?.asString?.let { "code $it" }
                    ?: rs.get("statusCode")?.takeIf { !it.isJsonNull }?.asString?.let { "status $it" }
                val parts = listOfNotNull(rs.str("statusDescription")?.takeIf { it.isNotEmpty() }, code)
                if (parts.isNotEmpty()) {
                    return "GFN error: ${parts.joinToString(" — ")}"
                }
            }
        } catch (e: Exception) {
        }
        return "CloudMatch HTTP $status: ${text.take(200)}"
    }

    /** [GfnActiveSessions.errorCode] of an error response body; null when it is not a CloudMatch body. */
    fun errorCodeOf(text: String): Long? = try {
        val body = JsonParser.parseString(text)
        if (body.isJsonObject) GfnActiveSessions.errorCode(body.asJsonObject.obj("requestStatus")) else null
    } catch (e: Exception) {
        null
    }

    /** The nearest region's base URL out of /v2/serverInfo's metaData, or null. */
    fun regionFromServerInfo(payload: JsonObject): String? {
        val byKey = payload.arr("metaData")
            ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            ?.mapNotNull { e -> e.str("key")?.let { k -> k to (e.str("value") ?: "") } }
            ?.toMap() ?: return null
        val local = byKey["local-region"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = byKey[local] ?: return null
        return if (url.startsWith("http")) url.trimEnd('/') else null
    }

    /**
     * Short region label for the overlay, e.g.
     * "https://jp-01.cloudmatchbeta.nvidiagrid.net" -> "jp-01", or "default"
     * when it's still the global (unresolved-region) endpoint.
     */
    fun regionLabel(base: String?): String {
        if (base.isNullOrEmpty()) return ""
        val host = base.replace(Regex("^https?://"), "").substringBefore('/')
        if (Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$").matches(host)) return host
        val zone = Regex("^([a-z0-9-]+)\\.cloudmatchbeta\\.nvidiagrid\\.net$", RegexOption.IGNORE_CASE)
            .find(host)?.groupValues?.get(1)
        if (zone != null) return if (zone == "prod") "default" else zone
        return host
    }

    fun isNumericAppId(appId: String): Boolean = appId.isNotEmpty() && appId.all { it in '0'..'9' }
}

/**
 * Network side of CloudMatch. [locale] gives the (keyboardLayout,
 * languageCode) pair the game session boots in, e.g. ("ja-JP", "ja_JP").
 */
class GfnCloudMatchApi(
    private val store: KeyValueStore,
    private val locale: () -> Pair<String, String>,
    http: OkHttpClient = CoreHttp.client,
) {
    private val client = http.newBuilder()
        .callTimeout(CLOUDMATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(CLOUDMATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    // The ownership check runs while a stream is ending: one short attempt.
    private val quickClient = http.newBuilder()
        .callTimeout(OWNERSHIP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    /**
     * A device id kept stable across create -> poll -> resume; NVIDIA's resume
     * reliability depends on it. Same MMKV key the RN app uses.
     */
    fun stableDeviceId(): String {
        store.getString(DEVICE_ID_KEY)?.takeIf { it.isNotEmpty() }?.let { return it }
        val id = UUID.randomUUID().toString()
        try {
            store.putString(DEVICE_ID_KEY, id)
        } catch (e: Exception) {
        }
        return id
    }

    private fun Request.Builder.headers(map: Map<String, String>): Request.Builder = apply {
        map.forEach { (k, v) -> header(k, v) }
    }

    // GET requests (region discovery, polling) are retried on a transient
    // failure; a POST (session create) never is.
    private suspend fun call(request: Request): Response {
        val retries = if (request.method == "GET") GET_RETRIES else 0
        var last: Exception? = null
        for (attempt in 0..retries) {
            try {
                val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
                if (attempt < retries && response.code in RETRY_STATUSES) {
                    response.close()
                    delay(RETRY_DELAYS_MS[minOf(attempt, RETRY_DELAYS_MS.size - 1)])
                    continue
                }
                return response
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = e
                if (attempt >= retries) throw e
                delay(RETRY_DELAYS_MS[minOf(attempt, RETRY_DELAYS_MS.size - 1)])
            }
        }
        throw last ?: IOException("CloudMatch request failed")
    }

    private suspend fun readJson(response: Response): JsonObject = response.use {
        val text = withContext(Dispatchers.IO) { it.body?.string() ?: "" }
        if (!it.isSuccessful) {
            throw GfnCloudMatchException(
                GfnCloudMatchCodec.describeError(it.code, text),
                GfnCloudMatchCodec.errorCodeOf(text),
                it.code,
                text,
            )
        }
        val parsed = JsonParser.parseString(text)
        if (!parsed.isJsonObject) throw GfnCloudMatchException("CloudMatch: unexpected response")
        parsed.asJsonObject
    }

    // Resolve the caller into the nearest region base. A user-pinned region
    // (settings.gfn_region) always wins; failures fall back to [base].
    private suspend fun resolveRegionBase(base: String, headers: Map<String, String>, overrideUrl: String?): String {
        if (!overrideUrl.isNullOrBlank()) return overrideUrl.trim().trimEnd('/')
        if (!base.contains("prod.cloudmatchbeta.nvidiagrid.net")) return base
        return try {
            val request = Request.Builder().url("$base/v2/serverInfo").headers(headers).get().build()
            call(request).use { response ->
                if (!response.isSuccessful) return base
                val text = withContext(Dispatchers.IO) { response.body?.string() } ?: return base
                val parsed = JsonParser.parseString(text)
                if (!parsed.isJsonObject) return base
                GfnCloudMatchCodec.regionFromServerInfo(parsed.asJsonObject) ?: base
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            base
        }
    }

    /** Create a session for a numeric CloudMatch appId; usually still queuing. */
    suspend fun create(appId: String, token: String, settings: GfnStreamSettings, regionOverrideUrl: String?): GfnCloudMatchSession {
        val clientId = GfnCloudMatchCodec.GFN_CLIENT_ID
        val deviceId = stableDeviceId()
        val base = resolveBase(token, clientId, deviceId, regionOverrideUrl)
        return createAt(base, clientId, deviceId, appId, token, settings)
    }

    private suspend fun resolveBase(token: String, clientId: String, deviceId: String, regionOverrideUrl: String?): String {
        val plain = GfnCloudMatchCodec.headers(token, clientId, deviceId, includeOrigin = false)
        return resolveRegionBase(GfnCloudMatchCodec.DEFAULT_BASE_URL, plain, regionOverrideUrl)
    }

    private suspend fun createAt(
        base: String,
        clientId: String,
        deviceId: String,
        appId: String,
        token: String,
        settings: GfnStreamSettings,
    ): GfnCloudMatchSession {
        if (!GfnCloudMatchCodec.isNumericAppId(appId)) {
            throw GfnCloudMatchException("Invalid GFN appId '$appId' (must be numeric)")
        }
        val body = GfnCloudMatchCodec.buildSessionRequestBody(appId, settings, deviceId)
        val (keyboardLayout, languageCode) = locale()
        val url = "$base/v2/session?keyboardLayout=${enc(keyboardLayout)}&languageCode=${enc(languageCode)}"
        val request = Request.Builder()
            .url(url)
            .headers(GfnCloudMatchCodec.headers(token, clientId, deviceId, includeOrigin = true))
            .post(body.toString().toRequestBody(TEXT_PLAIN))
            // JsonElement.toString() keeps explicit nulls, as the RN JSON.stringify did.
            .build()
        val payload = readJson(call(request))
        return GfnCloudMatchCodec.toSession(payload, base, clientId, deviceId, settings)
    }

    private fun trace(message: String) = Diagnostics.trace("gfn-cloudmatch", message)

    /**
     * The account's sessions NVIDIA still holds (GET /v2/session). Best effort:
     * any failure is an empty list, never an exception (but cancellation).
     */
    suspend fun listActive(
        base: String,
        token: String,
        clientId: String,
        deviceId: String,
        includeSetup: Boolean = false,
    ): List<GfnActiveSession> {
        return try {
            val request = Request.Builder()
                .url("$base/v2/session")
                .headers(GfnCloudMatchCodec.headers(token, clientId, deviceId, includeOrigin = false))
                .get()
                .build()
            val found = call(request).use { response ->
                val text = withContext(Dispatchers.IO) { response.body?.string() } ?: ""
                if (!response.isSuccessful) {
                    trace("list active: HTTP ${response.code}")
                    return emptyList()
                }
                val parsed = JsonParser.parseString(text)
                if (!parsed.isJsonObject) {
                    trace("list active: unexpected body")
                    return emptyList()
                }
                GfnActiveSessions.parse(parsed.asJsonObject, includeSetup)
            }
            trace("list active: ${GfnActiveSessions.describe(found)}")
            found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("list active failed: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    /**
     * Who the session behind [session] belongs to now (GET /v2/session, one quick attempt, no
     * retries). Never throws: any failure is [GfnOwnership.UNKNOWN].
     */
    suspend fun ownership(session: GfnCloudMatchSession, token: String): GfnOwnership {
        val base = session.streamingBaseUrl.ifEmpty { GfnCloudMatchCodec.DEFAULT_BASE_URL }
        val active = try {
            val request = Request.Builder()
                .url("$base/v2/session")
                .headers(GfnCloudMatchCodec.headers(token, session.clientId, session.deviceId, includeOrigin = false))
                .get()
                .build()
            withContext(Dispatchers.IO) {
                quickClient.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        trace("ownership: HTTP ${response.code}")
                        return@use null
                    }
                    val parsed = JsonParser.parseString(text)
                    if (!parsed.isJsonObject) return@use null
                    val root = parsed.asJsonObject
                    // Key names only: shows in a log whether the listing says who owns a session.
                    root.getAsJsonArray("sessions")
                        ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
                        ?.firstOrNull { it.get("sessionId")?.takeIf { e -> e.isJsonPrimitive }?.asString == session.sessionId }
                        ?.let { trace("ownership: session keys ${GfnActiveSessions.describeSessionKeys(it)}") }
                    GfnActiveSessions.parse(root, includeSetup = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("ownership failed: ${e.javaClass.simpleName}")
            null
        }
        val result = GfnTakeover.ownership(active, session.sessionId, session.deviceId)
        trace("ownership ${session.sessionId.take(8)}: $result (listed=${active?.any { it.sessionId == session.sessionId }})")
        return result
    }

    /**
     * Whether the session behind [session] still exists (GET /v2/session/{id}, one quick attempt, no
     * retries). Never throws: any failure is [GfnLiveness.UNKNOWN].
     */
    suspend fun liveness(session: GfnCloudMatchSession, token: String): GfnLiveness {
        val base = session.streamingBaseUrl.ifEmpty { GfnCloudMatchCodec.DEFAULT_BASE_URL }
        val result = try {
            val request = Request.Builder()
                .url("$base/v2/session/${session.sessionId}")
                .headers(GfnCloudMatchCodec.headers(token, session.clientId, session.deviceId, includeOrigin = false))
                .get()
                .build()
            withContext(Dispatchers.IO) {
                quickClient.newCall(request).execute().use { response ->
                    val code = response.code
                    val text = response.body?.string().orEmpty()
                    val status = if (code in 200..299) {
                        runCatching {
                            JsonParser.parseString(text).asJsonObject.getAsJsonObject("session")?.get("status")?.asInt
                        }.getOrNull()
                    } else {
                        null
                    }
                    GfnDropPolicy.liveness(code, status)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("liveness failed: ${e.javaClass.simpleName}")
            GfnLiveness.UNKNOWN
        }
        trace("liveness ${session.sessionId.take(8)}: $result")
        return result
    }

    /**
     * Resume a running session (PUT on the game server's own address) and
     * return it as the same [GfnCloudMatchSession] a create would give, so the
     * caller can go straight to signaling once it is ready.
     */
    suspend fun claim(
        active: GfnActiveSession,
        token: String,
        settings: GfnStreamSettings,
        clientId: String,
        deviceId: String,
    ): GfnCloudMatchSession {
        // The official clients PUT to the session's own control address when it reports one.
        val host = active.controlIp.ifEmpty { active.serverIp }
        val base = "https://$host"
        val body = GfnActiveSessions.buildClaimRequestBody(active.appId, deviceId, session = active)
        val sent = body.toString()
        val (keyboardLayout, languageCode) = locale()
        var lastError: GfnCloudMatchException? = null
        for (attempt in 0..1) {
            val request = Request.Builder()
                .url("$base/v2/session/${active.sessionId}?keyboardLayout=${enc(keyboardLayout)}&languageCode=${enc(languageCode)}")
                .headers(GfnCloudMatchCodec.headers(token, clientId, deviceId, includeOrigin = true))
                .put(sent.toRequestBody(TEXT_PLAIN))
                .build()
            val response = call(request)
            trace("claim ${active.sessionId.take(8)}: HTTP ${response.code}" + if (attempt > 0) " (retry)" else "")
            try {
                val payload = readJson(response)
                // The session keeps the resolution/fps it was created with; the SDP must agree.
                val effective = settings.copy(
                    resolution = active.resolution ?: settings.resolution,
                    fps = active.fps ?: settings.fps,
                )
                return GfnCloudMatchCodec.toSession(payload, base, clientId, deviceId, effective)
            } catch (e: GfnCloudMatchException) {
                val status = e.httpStatus
                trace("claim failed: ${claimFailureSummary(e)} sent=${GfnActiveSessions.describeBodyKeys(body)}")
                if (status == null || status < 500) throw e
                if (attempt == 1) throw resumeFailed(e)
                lastError = e
                delay(CLAIM_RETRY_MS)
            }
        }
        throw resumeFailed(lastError ?: GfnCloudMatchException("claim failed"))
    }

    private fun claimFailureSummary(e: GfnCloudMatchException): String =
        "http=${e.httpStatus} code=${e.errorCode} body=${e.responseBody.take(CLAIM_LOG_BODY_CHARS)}"

    private fun resumeFailed(e: GfnCloudMatchException) = GfnCloudMatchException(
        "セッションの再開に失敗しました(HTTP ${e.httpStatus})。もう一度試すか、セッションを終了してください。 / " +
            "Could not resume the session (HTTP ${e.httpStatus}). Try again or end the session.\n${e.message}",
        e.errorCode,
        e.httpStatus,
        e.responseBody,
    )

    /** Close one existing session; tries the game server first, then the region. Never throws. */
    suspend fun stopActive(
        active: GfnActiveSession,
        token: String,
        regionBase: String,
        clientId: String,
        deviceId: String,
    ): Boolean {
        val headers = GfnCloudMatchCodec.headers(token, clientId, deviceId, includeOrigin = false)
        val bases = listOfNotNull(active.serverIp.takeIf { it.isNotEmpty() }?.let { "https://$it" }, regionBase).distinct()
        for (b in bases) {
            try {
                val request = Request.Builder()
                    .url("$b/v2/session/${active.sessionId}")
                    .headers(headers)
                    .delete()
                    .build()
                val ok = call(request).use { response ->
                    trace("stop ${active.sessionId.take(8)} via ${if (b == regionBase) "region" else "server"}: HTTP ${response.code}")
                    response.isSuccessful
                }
                if (ok) return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("stop ${active.sessionId.take(8)} failed: ${e.javaClass.simpleName}")
            }
        }
        return false
    }

    /**
     * Poll once. When the seat is ready and a real server IP appears, re-poll
     * it directly so the signaling endpoint is the game server, not the zone
     * load balancer.
     */
    suspend fun poll(session: GfnCloudMatchSession, token: String): GfnCloudMatchSession {
        val headers = GfnCloudMatchCodec.headers(token, session.clientId, session.deviceId, includeOrigin = false)
        val request = Request.Builder()
            .url("${session.streamingBaseUrl}/v2/session/${session.sessionId}")
            .headers(headers)
            .get()
            .build()
        val payload = readJson(call(request))
        val next = GfnCloudMatchCodec.toSession(
            payload,
            session.streamingBaseUrl,
            session.clientId,
            session.deviceId,
            session.settings,
        )
        val baseHost = session.streamingBaseUrl.replace(Regex("^https?://"), "").substringBefore('/')
        if (next.isReady && next.serverIp.isNotEmpty() && next.serverIp != baseHost) {
            try {
                val directBase = "https://${next.serverIp}"
                val direct = Request.Builder()
                    .url("$directBase/v2/session/${session.sessionId}")
                    .headers(headers)
                    .get()
                    .build()
                call(direct).use { response ->
                    if (response.isSuccessful) {
                        val text = withContext(Dispatchers.IO) { response.body?.string() } ?: ""
                        val parsed = JsonParser.parseString(text)
                        if (parsed.isJsonObject) {
                            val rs = parsed.asJsonObject.get("requestStatus")
                            val code = rs?.takeIf { it.isJsonObject }?.asJsonObject?.get("statusCode")
                            if (code != null && code.isJsonPrimitive && code.asInt == 1) {
                                return GfnCloudMatchCodec.toSession(
                                    parsed.asJsonObject,
                                    directBase,
                                    session.clientId,
                                    session.deviceId,
                                    session.settings,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
            }
        }
        return next
    }

    /** Delete/stop a session on the server. Never throws. */
    suspend fun stop(session: GfnCloudMatchSession, token: String) {
        try {
            val headers = GfnCloudMatchCodec.headers(token, session.clientId, session.deviceId, includeOrigin = false)
            val request = Request.Builder()
                .url("${session.streamingBaseUrl}/v2/session/${session.sessionId}")
                .headers(headers)
                .delete()
                .build()
            call(request).close()
        } catch (e: Exception) {
        }
    }

    /**
     * Get a ready seat for [appId]. Sessions NVIDIA still holds are dealt with
     * first, silently: the same title is resumed, other titles are closed. Then
     * create, poll every 2s until a seat is ready (status 2/3 with a signaling
     * URL), a terminal state, or ~30 minutes. [onProgress] gets the queue
     * progress; [onCreated] gets each newer session so the caller can delete it
     * if it is cancelled mid-queue.
     */
    suspend fun launch(
        appId: String,
        token: String,
        settings: GfnStreamSettings,
        regionOverrideUrl: String?,
        onCreated: (GfnCloudMatchSession) -> Unit = {},
        onProgress: (GfnLaunchProgress) -> Unit = {},
        maxAttempts: Int = 900,
        pollIntervalMs: Long = 2000,
    ): GfnCloudMatchSession {
        // Before any session is touched: a bad id must not close the user's running game.
        if (!GfnCloudMatchCodec.isNumericAppId(appId)) {
            throw GfnCloudMatchException("Invalid GFN appId '$appId' (must be numeric)")
        }
        val clientId = GfnCloudMatchCodec.GFN_CLIENT_ID
        val deviceId = stableDeviceId()
        val base = resolveBase(token, clientId, deviceId, regionOverrideUrl)

        val plan =GfnSessionPlanner.plan(listActive(base, token, clientId, deviceId), appId)
        trace("plan: ${GfnActiveSessions.describe(plan)}")
        when (plan) {
            is GfnSessionPlan.Resume -> {
                plan.stopFirst.forEach { stopActive(it, token, base, clientId, deviceId) }
                try {
                    val claimed = claim(plan.target, token, settings, clientId, deviceId)
                    onCreated(claimed)
                    onProgress(GfnLaunchProgress(claimed.status, claimed.queuePosition, claimed.seatSetupStep))
                    val ready = awaitReady(
                        claimed, token, onCreated, onProgress,
                        minOf(maxAttempts, RESUME_MAX_ATTEMPTS), minOf(pollIntervalMs, RESUME_POLL_MS),
                    )
                    trace("resumed ${plan.target.sessionId.take(8)}")
                    return ready
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Only a session the server refuses (or never readies) is closed. A network
                    // error or a 5xx says nothing about the game: fail the launch, keep the session.
                    if (isTransient(e)) {
                        trace("resume failed transiently (${e.javaClass.simpleName}); keeping the session")
                        throw e
                    }
                    val code = (e as? GfnCloudMatchException)?.let { "http=${it.httpStatus} code=${it.errorCode}" } ?: "-"
                    trace("resume failed (${e.javaClass.simpleName} $code); closing it and creating anew")
                    stopActive(plan.target, token, base, clientId, deviceId)
                }
            }
            is GfnSessionPlan.StopThenCreate ->
                plan.stop.forEach { stopActive(it, token, base, clientId, deviceId) }
            GfnSessionPlan.Create -> Unit
        }

        val created = try {
            createAt(base, clientId, deviceId, appId, token, settings)
        } catch (e: GfnCloudMatchException) {
            if (!GfnActiveSessions.isSessionLimit(e.errorCode)) throw e
            // The server still counts a session we did not see (or could not close).
            trace("session limit (code ${e.errorCode}); closing existing sessions and retrying once")
            val stale = listActive(base, token, clientId, deviceId, includeSetup = true)
            if (stale.isEmpty()) throw e
            stale.forEach { stopActive(it, token, base, clientId, deviceId) }
            delay(RETRY_AFTER_STOP_MS)
            createAt(base, clientId, deviceId, appId, token, settings)
        }
        onCreated(created)
        onProgress(GfnLaunchProgress(created.status, created.queuePosition, created.seatSetupStep))
        return awaitReady(created, token, onCreated, onProgress, maxAttempts, pollIntervalMs)
    }

    // A failure that does not prove the running session is unusable.
    private fun isTransient(e: Exception): Boolean = when (e) {
        is GfnCloudMatchException -> e.httpStatus?.let { it >= 500 || it == 408 || it == 425 || it == 429 } ?: false
        is IOException -> true
        else -> false
    }

    private suspend fun awaitReady(
        first: GfnCloudMatchSession,
        token: String,
        onCreated: (GfnCloudMatchSession) -> Unit,
        onProgress: (GfnLaunchProgress) -> Unit,
        maxAttempts: Int,
        pollIntervalMs: Long,
    ): GfnCloudMatchSession {
        var session = first
        repeat(maxAttempts) {
            if (session.isReady && session.signalingUrl.isNotEmpty()) {
                return session
            }
            if (session.isFailed) {
                throw GfnCloudMatchException("GFN session failed (status ${session.status})")
            }
            delay(pollIntervalMs)
            session = poll(session, token)
            onCreated(session)
            onProgress(GfnLaunchProgress(session.status, session.queuePosition, session.seatSetupStep))
        }
        stop(session, token)
        throw GfnCloudMatchException("GFN session did not become ready in time")
    }

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    companion object {
        const val DEVICE_ID_KEY = "gfn.cloudMatchDeviceId"
        private const val CLOUDMATCH_TIMEOUT_MS = 30_000L
        private const val OWNERSHIP_TIMEOUT_MS = 5_000L
        private const val GET_RETRIES = 2
        private const val RESUME_MAX_ATTEMPTS = 60
        private const val CLAIM_RETRY_MS = 1_000L
        private const val CLAIM_LOG_BODY_CHARS = 600
        private const val RESUME_POLL_MS = 1000L
        private const val RETRY_AFTER_STOP_MS = 1500L
        private val RETRY_DELAYS_MS = longArrayOf(250, 750)
        private val RETRY_STATUSES = setOf(408, 425, 429, 500, 502, 503, 504)
        private val TEXT_PLAIN = "text/plain".toMediaType()
    }
}
