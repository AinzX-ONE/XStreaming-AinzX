package com.xstreaming.stream.gfn

/** Whether the CloudMatch session this client streams still belongs to this device. */
enum class GfnOwnership {
    /** The listing says this device owns it. */
    OURS,

    /** The listing says another device owns it now (a resume claim moved it). */
    TAKEN_OVER,

    /** Not decided: the listing failed, did not list the session, or does not say who owns it. */
    UNKNOWN,
}

/**
 * What this client may do to a GFN session it was streaming when its connection drops. A resume
 * claim from another device ends this device's stream while the session lives on for that
 * device: reconnecting to it would fight for the seat and deleting it would end the other
 * device's game, so both are only done when this device is not known to have lost it.
 */
object GfnTakeover {
    /**
     * Ownership of [sessionId] from a listing ([active] null = the listing failed). Only a
     * listed session that names its owner decides anything; "not listed" is not proof (the
     * listing is per region base) so it stays [GfnOwnership.UNKNOWN].
     */
    fun ownership(active: List<GfnActiveSession>?, sessionId: String, deviceId: String): GfnOwnership {
        val session = active?.firstOrNull { it.sessionId == sessionId } ?: return GfnOwnership.UNKNOWN
        val owner = session.ownerDeviceId ?: return GfnOwnership.UNKNOWN
        return if (owner == deviceId) GfnOwnership.OURS else GfnOwnership.TAKEN_OVER
    }

    /** A dropped stream is only re-signalled when the session is not known to be another device's. */
    fun mayReconnect(ownership: GfnOwnership): Boolean = ownership != GfnOwnership.TAKEN_OVER

    /**
     * Whether leaving the stream deletes the session. [connectionLost]: the peer connection was
     * down (dropped, reconnecting or ended after a drop) when the stream was left. Unknown
     * ownership deletes only for a healthy stream the user is plainly leaving; after a drop it
     * could be the other device's game, and an abandoned session just times out on its own.
     */
    fun shouldDelete(ownership: GfnOwnership, connectionLost: Boolean): Boolean = when (ownership) {
        GfnOwnership.OURS -> true
        GfnOwnership.TAKEN_OVER -> false
        GfnOwnership.UNKNOWN -> !connectionLost
    }
}

/** What a CloudMatch session lookup says about whether the session is still there. */
enum class GfnLiveness {
    /** The server still has the session in a state a stream can run in. */
    LIVE,

    /** The server says the session is gone (404/410) or in an end state. */
    GONE,

    /** Not decided: the lookup failed, timed out or said something else. */
    UNKNOWN,
}

/** What a stream whose peer connection just dropped does next, from what the server says. */
enum class GfnDropAction {
    /** Nothing decided: wait out the short grace, then reconnect (a transient network drop). */
    WAIT,

    /** Another device owns the session now: end at once, no reconnect, no delete. */
    END_TAKEN_OVER,

    /** The session no longer exists on the server: end at once, no reconnect, no delete. */
    END_SESSION_GONE,
}

/**
 * Decides how long a dropped GFN stream keeps trying. A transient drop (a path change, a radio
 * idling) heals within seconds, so those wait and reconnect; a drop whose cause is on the server
 * side (the session was taken over or ended) never heals, and waiting out the grace and every
 * reconnect attempt only keeps the player on a frozen screen.
 */
object GfnDropPolicy {
    // "Expected HTTP 101 response but was '404 Not Found'" (a failed WebSocket upgrade).
    private val UPGRADE_STATUS = Regex("""was '(\d{3})\b""")

    /** The HTTP status named by a signaling failure message, if it names one. */
    fun httpCodeOf(detail: String?): Int? =
        detail?.let { UPGRADE_STATUS.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** 404/410: the server does not know the session (or its signaling route) any more. */
    fun goneByHttp(httpCode: Int?): Boolean = httpCode == 404 || httpCode == 410

    /** A signaling failure that says the session is gone: re-signalling can not succeed. */
    fun signalingSaysGone(detail: String?): Boolean = goneByHttp(httpCodeOf(detail))

    /**
     * What a GET of the session said: [httpCode] of the answer (null when there was none) and the
     * CloudMatch [sessionStatus] of a 2xx body (1 setup, 2 ready, 3 streaming, above that an end state
     * or cleanup: no stream can run in it).
     */
    fun liveness(httpCode: Int?, sessionStatus: Int?): GfnLiveness = when {
        goneByHttp(httpCode) -> GfnLiveness.GONE
        httpCode == null || httpCode !in 200..299 -> GfnLiveness.UNKNOWN
        sessionStatus == null -> GfnLiveness.UNKNOWN
        sessionStatus > 3 -> GfnLiveness.GONE
        else -> GfnLiveness.LIVE
    }

    fun afterDrop(ownership: GfnOwnership, liveness: GfnLiveness): GfnDropAction = when {
        ownership == GfnOwnership.TAKEN_OVER -> GfnDropAction.END_TAKEN_OVER
        liveness == GfnLiveness.GONE -> GfnDropAction.END_SESSION_GONE
        else -> GfnDropAction.WAIT
    }
}
