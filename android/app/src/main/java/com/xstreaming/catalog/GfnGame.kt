package com.xstreaming.catalog

/**
 * One GeForce NOW store listing, as GfnCatalogClient returns it and as the RN
 * app caches it in MMKV (entities/catalog-title/api/gfnPublicGames.ts's
 * GfnGame). Parsed from the untyped map so the cached JSON stays exactly the
 * shape the RN app wrote.
 */
data class GfnGame(
    /** Per-store CloudMatch launch id. */
    val id: String,
    val title: String,
    val store: String,
    val publisher: String? = null,
    val genres: List<String> = emptyList(),
    val steamAppId: String? = null,
    val imageUrl: String? = null,
    val heroUrl: String? = null,
    /** Null when unknown (the key was absent), as in the JS type. */
    val owned: Boolean? = null,
    /** e.g. "XBOX_GAME_PASS" when listed only through a subscription. */
    val subscription: String? = null,
    /** GFN's app-level uuid (for details lookups), when known. */
    val appId: String? = null,
    /** Install to Play or Ready to Play; null when unknown (a catalog cached before this was kept). */
    val playType: GfnPlayType? = null,
    /** The lowest membership that plays it; null when unknown, [GfnTier.FREE] when none is needed. */
    val minTier: GfnTier? = null,
) {
    companion object {
        fun fromMap(map: Map<*, *>): GfnGame? {
            val id = map["id"].asIdString() ?: return null
            val title = map["title"] as? String ?: return null
            return GfnGame(
                id = id,
                title = title,
                store = map["store"] as? String ?: "GFN",
                publisher = map["publisher"] as? String,
                genres = (map["genres"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
                steamAppId = map["steamAppId"].asIdString(),
                imageUrl = map["imageUrl"] as? String,
                heroUrl = map["heroUrl"] as? String,
                owned = map["owned"] as? Boolean,
                subscription = map["subscription"] as? String,
                appId = map["appId"] as? String,
                playType = GfnPlayType.of(map["playType"] as? String),
                minTier = GfnTier.of(map["minTier"] as? String),
            )
        }

        fun fromMaps(list: List<*>?): List<GfnGame> =
            list.orEmpty().mapNotNull { (it as? Map<*, *>)?.let(::fromMap) }
    }
}

/** A numeric id that went through JSON as a double comes back as "123", not "123.0". */
private fun Any?.asIdString(): String? = when (this) {
    is String -> takeIf { it.isNotEmpty() }
    is Number -> {
        val d = toDouble()
        if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()
    }
    else -> null
}

/**
 * Port of gfnCatalog.ts's mergeOwnedGames: marks catalog listings the user
 * owns (matched by launch id, then by store + normalized title) and appends
 * owned listings the catalog fetch itself missed.
 */
fun mergeOwnedGames(catalog: List<GfnGame>, owned: List<GfnGame>): List<GfnGame> {
    if (owned.isEmpty()) return catalog
    // JS `new Map(entries)` keeps the last duplicate; associateBy does too.
    val ownedById = owned.associateBy { it.id }
    val ownedByStoreTitle = owned.associateBy { "${it.store}:${normalizeTitle(it.title)}" }

    val merged = catalog.map { g ->
        val match = ownedById[g.id] ?: ownedByStoreTitle["${g.store}:${normalizeTitle(g.title)}"]
        if (match == null) {
            g
        } else {
            g.copy(
                owned = true,
                appId = g.appId ?: match.appId,
                subscription = match.subscription ?: g.subscription,
                steamAppId = g.steamAppId ?: match.steamAppId,
                playType = g.playType ?: match.playType,
                minTier = g.minTier ?: match.minTier,
            )
        }
    }
    val present = merged.mapTo(HashSet()) { normalizeTitle(it.title) }
    return merged + owned.filter { normalizeTitle(it.title) !in present }
}
