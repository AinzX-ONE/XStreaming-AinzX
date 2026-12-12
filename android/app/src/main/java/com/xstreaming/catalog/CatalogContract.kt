package com.xstreaming.catalog

import kotlinx.coroutines.flow.StateFlow

/**
 * Contract owned by S2 (catalog). S3 (library) and S4 (chart) depend only on
 * this file and can start against a fake implementation.
 *
 * Mirrors src/entities/catalog-title/model/unifiedCatalog.ts's CatalogTitle:
 * xCloud's title list and GFN's game list merged by normalized name.
 * S2 may add fields with default values; renaming or removing one needs every
 * caller updated in the same PR.
 */
data class CatalogTitle(
    /** Normalized title: identity for grouping and per-game preferences. */
    val key: String,
    val title: String,
    val imageUrl: String? = null,
    val genres: List<String> = emptyList(),
    val xcloud: XcloudEntry? = null,
    val gfn: GfnEntry? = null,
)

data class XcloudEntry(
    val productId: String,
    /** The id xCloud's session API starts a stream with; null if not streamable. */
    val streamingId: String?,
    val hasEntitlement: Boolean,
    /** Playable without Game Pass, with ads (xCloud program "FERDINAND"). */
    val playableWithAds: Boolean = false,
    /**
     * The hydrated catalog item as xCloud returned it (Gson's untyped parse:
     * Map/List/String/Double/Boolean), the same object the RN app passes to
     * its TitleDetail screen as `xcloud.raw`. Read-only; for fields this
     * contract doesn't type yet (description, images, XboxTitleId, ...).
     */
    val raw: Map<String, Any?> = emptyMap(),
)

data class GfnEntry(
    /** One per linked store (Steam, Epic, Xbox, ...), each launchable on its own. */
    val variants: List<GfnVariant>,
) {
    /** How the title starts (one value per app, the same on every variant); null when unknown. */
    val playType: GfnPlayType? get() = variants.firstNotNullOfOrNull { it.playType }

    /** The lowest plan that plays it: the highest requirement any variant reports; null when unknown. */
    val minTier: GfnTier? get() = variants.mapNotNull { it.minTier }.maxByOrNull { it.rank }
}

data class GfnVariant(
    /** Per-store CloudMatch launch id (GfnGame.id in the RN app). */
    val appId: String,
    val store: String,
    val title: String,
    val owned: Boolean = false,
    /** Steam app id for a Steam listing (store prices, charts). */
    val steamAppId: String? = null,
    /** Set when listed only through a subscription, e.g. "XBOX_GAME_PASS". */
    val subscription: String? = null,
    /** GFN's app-level uuid (GfnGame.appId), needed for its details query. */
    val gfnAppId: String? = null,
    val imageUrl: String? = null,
    val publisher: String? = null,
    /** Install to Play / Ready to Play; null when the catalog did not say. */
    val playType: GfnPlayType? = null,
    /** The lowest plan that plays it; null when the catalog did not say, [GfnTier.FREE] for no paid plan. */
    val minTier: GfnTier? = null,
)

sealed class CatalogState {
    object Loading : CatalogState()
    data class Ready(val titles: List<CatalogTitle>, val refreshing: Boolean = false) : CatalogState()
    data class Failed(val message: String, val stale: List<CatalogTitle> = emptyList()) : CatalogState()
}

/**
 * Playable right now on at least one service: Game Pass/bought entitlement on
 * xCloud or an owned store listing on GFN (unifiedCatalog.ts's
 * isCatalogTitleOwned), as opposed to merely listed in a catalog.
 */
val CatalogTitle.isOwned: Boolean
    get() = xcloud?.hasEntitlement == true || gfn?.variants?.any { it.owned } == true

interface CatalogRepository {
    val state: StateFlow<CatalogState>

    /** Reload from the services; serves the cache first unless [force]. */
    suspend fun refresh(force: Boolean = false)

    /** A title from the current state by [CatalogTitle.key], for detail screens. */
    fun find(key: String): CatalogTitle?
}
