package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.SteamReviewSummary
import com.xstreaming.chart.PriceInfo
import com.xstreaming.chart.RatingInfo
import com.xstreaming.chart.StorePrice
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Prices, Game Pass membership and ranking orders the Library and Store
 * sort and badge by (useLibraryScreen.ts's priceMap, gamePassMap,
 * steamPriceMap, popularRank, releaseDates, gfnPopularRank, gfnNewestRank).
 * Every map is empty until its source has loaded.
 */
data class LibraryExtras(
    /** Microsoft Store prices by uppercased store id. */
    val xboxPrices: Map<String, PriceInfo> = emptyMap(),
    /** Uppercased store ids included with Game Pass. */
    val gamePass: Set<String> = emptySet(),
    /** Steam prices by app id, for GFN's Steam-linked variants. */
    val steamPrices: Map<String, SteamPriceInfo> = emptyMap(),
    /** xCloud "Most popular on cloud" position by uppercased product id. */
    val xcloudPopular: Map<String, Int> = emptyMap(),
    /** Release-date position (0 = newest) by product id as xCloud spells it. */
    val xcloudNewest: Map<String, Int> = emptyMap(),
    /** GFN catalog-wide Most Popular position by variant (CloudMatch) id. */
    val gfnPopular: Map<String, Int> = emptyMap(),
    /** GFN catalog-wide Newest (last added) position by variant id. */
    val gfnNewest: Map<String, Int> = emptyMap(),
    /** Microsoft Store star ratings by uppercased store id (kept from the same sweep as the prices). */
    val xboxRatings: Map<String, RatingInfo> = emptyMap(),
    /** Steam review totals by app id, fetched only while the Store's rating filter is on (0 / 0 = no reviews). */
    val steamReviews: Map<String, SteamReviewSummary> = emptyMap(),
    /** A review fetch is running: titles still waiting for a verdict are not hidden by the rating filter. */
    val steamReviewsLoading: Boolean = false,
    /**
     * The last review fetch got nothing from Steam (unreachable, redirected, throttled): the rating
     * filter then keeps titles whose verdict is unknown instead of hiding every GeForce NOW title.
     */
    val steamReviewsFailed: Boolean = false,
)

/** Which providers the list looks at (providerScope.ts): the chips that are on, or both when none is. */
data class ProviderScope(val xcloud: Boolean, val gfn: Boolean) {
    /** Only Game Pass exists as a catalog; with just GeForce NOW looked at the Catalog chip means nothing. */
    val catalogAvailable: Boolean get() = xcloud

    companion object {
        fun of(filterXcloud: Boolean, filterGfn: Boolean): ProviderScope {
            val any = filterXcloud || filterGfn
            return ProviderScope(xcloud = !any || filterXcloud, gfn = !any || filterGfn)
        }
    }
}

enum class SaleProvider { XBOX, GFN }

data class Sale(val percent: Int, val provider: SaleProvider?)

/**
 * Which service's sale a title shows. One tie-break for the list card, the "on sale" count, the
 * discount sort and the detail's price bar: the largest discount among the candidates wins
 * (percent, not price, because Xbox and Steam may quote different currencies). Equal discounts
 * keep the first candidate, which callers list Xbox first. The candidates differ by screen: the
 * list honours the provider filter and every GFN variant; the detail looks at the one Steam id it
 * shows and ignores the filter.
 */
object SaleRule {
    fun best(candidates: List<Sale>): Sale =
        candidates.reduce { best, x -> if (x.percent > best.percent) x else best }
}

/** Port of rankSort.ts and the sale/Game Pass helpers of providerScope.ts. */
object LibraryRanking {
    /** Sorts after every ranked title. */
    const val UNRANKED = Double.MAX_VALUE

    /** A position table: positions are a prefix of a list [total] long (rankSort.ts's RankTable). */
    data class RankTable(val rank: Map<String, Int>, val total: Int) {
        companion object {
            val EMPTY = RankTable(emptyMap(), 0)

            /** makeRankTable without an explicit total: the list is as long as its last position. */
            fun of(rank: Map<String, Int>): RankTable = RankTable(rank, (rank.values.maxOrNull() ?: -1) + 1)
        }
    }

    data class SortTables(
        val xcloudPopular: RankTable = RankTable.EMPTY,
        val xcloudNewest: RankTable = RankTable.EMPTY,
        val gfnPopular: RankTable = RankTable.EMPTY,
        val gfnNewest: RankTable = RankTable.EMPTY,
    )

    /** buildPopularRank: id -> first 0-based position. */
    fun buildRank(order: List<String>): Map<String, Int> {
        val rank = HashMap<String, Int>()
        order.forEachIndexed { index, id -> rank.putIfAbsent(id, index) }
        return rank
    }

    /**
     * xcloudNewestRank: product ids ordered by release date, newest first. A
     * date in the future is bad catalog data and counts as no date.
     */
    fun releaseDateRank(productIds: List<String>, releaseDates: Map<String, String>, now: Long): Map<String, Int> {
        val dated = productIds.mapNotNull { id ->
            val ms = releaseDates[id]?.let(::parseDate) ?: return@mapNotNull null
            if (ms > now) null else id to ms
        }.sortedByDescending { it.second }
        val rank = HashMap<String, Int>()
        dated.forEachIndexed { index, (id, _) -> rank.putIfAbsent(id, index) }
        return rank
    }

    private fun parseDate(value: String): Long? = try {
        Instant.parse(value).toEpochMilli()
    } catch (e: DateTimeParseException) {
        try {
            OffsetDateTime.parse(value).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }

    /** Tables of a service that is not looked at rank nothing (scopeSortTables). */
    fun tables(extras: LibraryExtras, scope: ProviderScope): SortTables = SortTables(
        xcloudPopular = if (scope.xcloud) RankTable.of(extras.xcloudPopular) else RankTable.EMPTY,
        xcloudNewest = if (scope.xcloud) RankTable.of(extras.xcloudNewest) else RankTable.EMPTY,
        gfnPopular = if (scope.gfn) RankTable.of(extras.gfnPopular) else RankTable.EMPTY,
        gfnNewest = if (scope.gfn) RankTable.of(extras.gfnNewest) else RankTable.EMPTY,
    )

    private fun fraction(table: RankTable, key: String): Double? {
        val position = table.rank[key] ?: return null
        if (table.total <= 0) return null
        return position.toDouble() / maxOf(table.total, position + 1)
    }

    private fun xcloudFraction(title: CatalogTitle, table: RankTable, upperKey: Boolean): Double? {
        val id = title.xcloud?.productId?.takeIf { it.isNotEmpty() } ?: return null
        return fraction(table, if (upperKey) id.uppercase(Locale.ROOT) else id)
    }

    private fun gfnFraction(title: CatalogTitle, table: RankTable): Double? =
        title.gfn?.variants.orEmpty().mapNotNull { fraction(table, it.appId) }.minOrNull()

    /** Popular: the best standing the title has on any provider. */
    fun popularityScore(title: CatalogTitle, t: SortTables): Double =
        listOfNotNull(xcloudFraction(title, t.xcloudPopular, true), gfnFraction(title, t.gfnPopular)).minOrNull()
            ?: UNRANKED

    /**
     * Newest: xCloud's list is by release date, GFN's by when the title was
     * added to GFN, so GFN only ranks titles xCloud doesn't.
     */
    fun newestScore(title: CatalogTitle, t: SortTables): Double =
        xcloudFraction(title, t.xcloudNewest, false) ?: gfnFraction(title, t.gfnNewest) ?: UNRANKED

    /** isInGamePass, for a looked-at Xbox side (inScopedCatalog). */
    fun inGamePass(title: CatalogTitle, extras: LibraryExtras, scope: ProviderScope): Boolean {
        if (!scope.xcloud) return false
        val id = title.xcloud?.productId?.takeIf { it.isNotEmpty() } ?: return false
        return id.uppercase(Locale.ROOT) in extras.gamePass
    }

    /**
     * The biggest discount on the looked-at services and which one it comes
     * from (useLibraryScreen.ts's saleInfo + bestSale). Steam's sale belongs
     * to the GFN side. A wishlisted title outside every catalog is priced
     * from the snapshot saved with it; its refs say which service that is.
     */
    fun sale(title: CatalogTitle, extras: LibraryExtras, scope: ProviderScope, wishlistOnly: WishlistEntry? = null): Sale {
        val xboxPrice = title.xcloud?.productId?.let { StorePrice.lookup(extras.xboxPrices, it) }
        val xbox = if (StorePrice.isSaleForDisplay(xboxPrice)) StorePrice.discountPercent(xboxPrice!!) else 0
        val gfn = title.gfn?.variants.orEmpty().maxOfOrNull { v ->
            val steam = v.steamAppId?.let { extras.steamPrices[it] }
            if (steam != null && steam.discountPercent > 0) steam.discountPercent else 0
        } ?: 0
        val refs = wishlistOnly?.refs
        val snapshotProvider = when {
            !refs?.steam.isNullOrEmpty() -> SaleProvider.GFN
            !refs?.xbox.isNullOrEmpty() -> SaleProvider.XBOX
            else -> null
        }
        val snapshotInScope = when (snapshotProvider) {
            null -> true
            SaleProvider.XBOX -> scope.xcloud
            SaleProvider.GFN -> scope.gfn
        }
        val candidates = listOf(
            Sale(if (scope.xcloud) xbox else 0, SaleProvider.XBOX),
            Sale(if (scope.gfn) gfn else 0, SaleProvider.GFN),
            Sale(if (snapshotInScope) wishlistOnly?.snapshot?.discountPercent ?: 0 else 0, snapshotProvider),
        )
        // Equal discounts keep the first (Xbox), as in bestSale.
        return SaleRule.best(candidates)
    }

    /**
     * The cheapest current price (what one would pay now, sale included) the looked-at services
     * quote for [title], in [currency] only: Xbox and Steam may quote different currencies, and
     * an amount in another currency cannot be compared with the slider. Null when no price is known
     * (Steam does not price free-to-play games; a wishlisted title outside every catalog has only
     * the display text saved with it).
     */
    fun price(title: CatalogTitle, extras: LibraryExtras, scope: ProviderScope, currency: String): Double? {
        val candidates = ArrayList<Double>(2)
        if (scope.xcloud) {
            val info = title.xcloud?.productId?.let { StorePrice.lookup(extras.xboxPrices, it) }
            if (info != null && info.currencyCode.equals(currency, ignoreCase = true)) candidates += info.listPrice
        }
        if (scope.gfn) {
            title.gfn?.variants.orEmpty().forEach { v ->
                val steam = v.steamAppId?.let { extras.steamPrices[it] }
                if (steam != null && steam.currencyCode.equals(currency, ignoreCase = true)) candidates += steam.final / 100.0
            }
        }
        return candidates.minOrNull()
    }

    /**
     * The best Steam-style verdict among the looked-at services for [title]: Xbox's stars are mapped
     * onto Steam's scale, Steam's totals count as they are. Null when no service has one.
     */
    fun ratingTier(title: CatalogTitle, extras: LibraryExtras, scope: ProviderScope): RatingTier? {
        val tiers = ArrayList<RatingTier>(2)
        if (scope.xcloud) {
            title.xcloud?.productId?.let { StorePrice.lookup(extras.xboxRatings, it) }
                ?.let { RatingTier.ofXbox(it.average, it.count) }?.let(tiers::add)
        }
        if (scope.gfn) {
            title.gfn?.variants.orEmpty().forEach { v ->
                v.steamAppId?.let { extras.steamReviews[it]?.tier }?.let(tiers::add)
            }
        }
        return tiers.maxOrNull()
    }

    /**
     * Whether a verdict for [title] may still arrive, or never will because Steam did not answer: a
     * looked-at Steam id with no answer yet, while a fetch runs or after one failed.
     */
    fun ratingPending(title: CatalogTitle, extras: LibraryExtras, scope: ProviderScope): Boolean =
        (extras.steamReviewsLoading || extras.steamReviewsFailed) && scope.gfn &&
            title.gfn?.variants.orEmpty().any { v -> v.steamAppId?.let { it !in extras.steamReviews } == true }
}
