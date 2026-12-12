package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.catalog.isOwned
import java.text.Collator

/**
 * The Library screen's two halves (RN HubTabBar's Library and Store tabs,
 * one screen with a `mode` param): [OWNED] lists titles playable now,
 * [STORE] everything else (wishlist first).
 */
enum class LibraryMode { OWNED, STORE }

/**
 * Orders offered per mode (useLibraryScreen.ts's sortOptions). [NAME] is the
 * RN app's 'reco': the catalog's own (name) order. The first one is the
 * mode's default: Recently played in the Library, Biggest discount in the Store.
 */
enum class SortMode { RECENT, DISCOUNT, POPULAR, NEWEST, NAME }

fun sortOptions(mode: LibraryMode): List<SortMode> = when (mode) {
    LibraryMode.OWNED -> listOf(SortMode.RECENT, SortMode.POPULAR, SortMode.NEWEST, SortMode.NAME)
    LibraryMode.STORE -> listOf(SortMode.DISCOUNT, SortMode.POPULAR, SortMode.NEWEST, SortMode.NAME)
}

fun defaultSort(mode: LibraryMode): SortMode = sortOptions(mode).first()

/** One cell: a catalog title, or a wishlisted title none of the catalogs contain. */
data class LibraryItem(
    val title: CatalogTitle,
    /** Set only for an out-of-catalog wishlist entry (RN buildWishlistCatalogTitle). */
    val wishlistOnly: WishlistEntry? = null,
) {
    val key: String get() = title.key
}

/** The filter chips and search box (useLibraryScreen.ts's filter state). */
data class LibraryFilters(
    val mode: LibraryMode = LibraryMode.OWNED,
    val keyword: String = "",
    val xcloud: Boolean = false,
    val gfn: Boolean = false,
    /** On by default in the Library: it opens on the user's favorites (the Store ignores it). */
    val favorite: Boolean = true,
    /** On by default: the Store side opens on the user's own wishlist. */
    val wishlist: Boolean = true,
    /** Store side: only titles included with Game Pass (the Catalog chip). */
    val catalog: Boolean = false,
    /** Store side: ceiling on the current price in [priceCurrency] (0 = free only); null = no limit. */
    val priceLimit: Double? = null,
    val priceCurrency: String = "",
    /** Store side: the [RatingFloor] position (0 = any verdict). */
    val ratingStep: Int = 0,
    /** Store side: hide GeForce NOW titles that need a higher plan than [gfnPlan]. */
    val playableOnly: Boolean = false,
    /** The account's GeForce NOW plan for [playableOnly]; unknown hides nothing. */
    val gfnPlan: GfnPlan = GfnPlan.UNKNOWN,
    val sort: SortMode = defaultSort(mode),
) {
    val priceActive: Boolean get() = priceLimit != null
    val ratingActive: Boolean get() = ratingStep > 0

    /** The plan filter does something only once the plan is known. */
    val playableActive: Boolean get() = playableOnly && gfnPlan.known
}

object LibraryList {

    /**
     * Port of useLibraryScreen.ts's providerOwnedFiltered + filtered + sorted.
     *
     * [catalog] is expected in the catalog's own (name) order; ties keep it.
     */
    fun build(
        catalog: List<CatalogTitle>,
        filters: LibraryFilters,
        favoriteKeys: Set<String>,
        wishlist: List<WishlistEntry>,
        playHistory: Map<String, Long>,
        extras: LibraryExtras = LibraryExtras(),
    ): List<LibraryItem> {
        val scope = ProviderScope.of(filters.xcloud, filters.gfn)
        val ownedMode = filters.mode == LibraryMode.OWNED
        val wishlistOn = !ownedMode && filters.wishlist
        val wishlistKeys = wishlist.mapTo(HashSet()) { it.key }

        // The catalog is keyed by construction (buildUnifiedCatalog); distinctBy is a cheap guard so a
        // stray repeat can never reach the Lazy grid's keys.
        var list: List<LibraryItem> = catalog.distinctBy { it.key }.map { LibraryItem(it) }
        if (wishlistOn) {
            val inCatalog = catalog.mapTo(HashSet()) { it.key }
            // distinctBy: the stored wishlist can repeat a key, and two cells with one key
            // crash the Lazy grid ("Key ... was already used"). The first entry wins; the
            // stored wishlist itself is left as it is.
            list = list + wishlist.filter { it.key !in inCatalog }.distinctBy { it.key }.map(::wishlistStub)
        }
        val providerFilterActive = filters.xcloud || filters.gfn
        if (providerFilterActive) {
            list = list.filter { (filters.xcloud && it.title.xcloud != null) || (filters.gfn && it.title.gfn != null) }
        }
        if (wishlistOn) {
            list = list.filter { it.key in wishlistKeys }
        }
        if (ownedMode && filters.favorite) {
            list = list.filter { it.key in favoriteKeys && it.title.isOwned }
        }
        // With a provider chip on, "owned" means owned on that service, not
        // merely listed there and owned through the other one.
        fun owned(title: CatalogTitle): Boolean =
            if (providerFilterActive) {
                (filters.xcloud && title.xcloud?.hasEntitlement == true) ||
                    (filters.gfn && title.gfn?.variants?.any { it.owned } == true)
            } else {
                title.isOwned
            }
        list = list.filter { owned(it.title) == ownedMode }
        if (!ownedMode && filters.catalog && scope.catalogAvailable) {
            list = list.filter { LibraryRanking.inGamePass(it.title, extras, scope) }
        }

        if (!ownedMode && filters.playableActive) {
            list = list.filter { !GfnAccessRules.lockedByPlan(it.title, filters.gfnPlan, scope) }
        }

        if (!ownedMode && filters.priceActive) {
            val limit = filters.priceLimit!!
            // A title whose price is not known (yet) stays out while a ceiling is set.
            list = list.filter { item ->
                val price = LibraryRanking.price(item.title, extras, scope, filters.priceCurrency)
                price != null && price <= limit
            }
        }
        if (!ownedMode && filters.ratingActive) {
            // A title still waiting for its Steam verdict stays in the list until the answer is in.
            list = list.filter { item ->
                RatingFloor.passes(filters.ratingStep, LibraryRanking.ratingTier(item.title, extras, scope)) ||
                    LibraryRanking.ratingPending(item.title, extras, scope)
            }
        }

        val query = filters.keyword.trim().lowercase()
        if (query.isNotEmpty()) {
            list = list.filter { it.title.title.lowercase().contains(query) }
        }

        // Scores are computed once per title; sortedBy is stable, so ties keep the name order.
        fun <T : Comparable<T>> byScore(descending: Boolean = false, score: (LibraryItem) -> T): List<LibraryItem> {
            val scored = list.map { it to score(it) }
            val sorted = if (descending) scored.sortedByDescending { it.second } else scored.sortedBy { it.second }
            return sorted.map { it.first }
        }
        return when (filters.sort) {
            // The catalog comes name-sorted already; wishlist stubs are appended, so sort again.
            SortMode.NAME -> {
                val collator = Collator.getInstance()
                list.sortedWith { a, b -> collator.compare(a.title.title, b.title.title) }
            }
            // A title never launched from this device sorts last.
            SortMode.RECENT -> byScore(descending = true) { playHistory[it.key] ?: 0L }
            // Biggest cut first; an undiscounted title (0) sorts after every sale.
            SortMode.DISCOUNT -> byScore(descending = true) {
                LibraryRanking.sale(it.title, extras, scope, it.wishlistOnly).percent
            }
            SortMode.POPULAR -> {
                val tables = LibraryRanking.tables(extras, scope)
                byScore { LibraryRanking.popularityScore(it.title, tables) }
            }
            SortMode.NEWEST -> {
                val tables = LibraryRanking.tables(extras, scope)
                byScore { LibraryRanking.newestScore(it.title, tables) }
            }
        }
    }

    /** The balloon on the Wishlist chip: how many wishlisted titles are on sale now. */
    fun wishlistSaleCount(
        catalog: Map<String, CatalogTitle>,
        wishlist: List<WishlistEntry>,
        extras: LibraryExtras,
        scope: ProviderScope,
    ): Int = wishlist.distinctBy { it.key }.count { entry ->
        val title = catalog[entry.key]
        val sale = if (title != null) {
            LibraryRanking.sale(title, extras, scope)
        } else {
            LibraryRanking.sale(wishlistStub(entry).title, extras, scope, entry)
        }
        sale.percent > 0
    }

    /** buildWishlistCatalogTitle: what a wishlisted title outside every catalog shows as. */
    fun wishlistStub(entry: WishlistEntry): LibraryItem = LibraryItem(
        title = CatalogTitle(key = entry.key, title = entry.title, imageUrl = entry.imageUrl),
        wishlistOnly = entry,
    )

    /**
     * Grid columns (useLibraryScreen.ts's numColumns): roughly 2 on a phone
     * in portrait, 4-5 on a 1080p TV.
     */
    fun columns(widthDp: Float, heightDp: Float, isTv: Boolean): Int {
        val target = when {
            isTv -> 170f
            widthDp > heightDp -> 260f
            else -> 190f
        }
        val max = if (isTv) 5 else 8
        return (widthDp / target).toInt().coerceIn(2, max)
    }
}
