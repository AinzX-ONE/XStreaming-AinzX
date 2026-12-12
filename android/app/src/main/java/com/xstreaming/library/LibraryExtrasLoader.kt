package com.xstreaming.library

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xstreaming.auth.AuthRepository
import com.xstreaming.catalog.CatalogLocale
import com.xstreaming.catalog.CatalogStore
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnCatalogClient
import com.xstreaming.catalog.PopularOrderClient
import com.xstreaming.catalog.SteamPriceClient
import com.xstreaming.catalog.SteamPriceFetch
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.SteamReviewClient
import com.xstreaming.catalog.SteamReviewFetch
import com.xstreaming.catalog.SteamReviewSummary
import com.xstreaming.catalog.XcloudCatalogClient
import com.xstreaming.chart.StorePrice
import com.xstreaming.chart.StorePriceCache
import com.xstreaming.chart.StorePriceClient
import com.xstreaming.chart.StorePriceSweeper
import com.xstreaming.core.data.KeyValueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Loads [LibraryExtras] the way useLibraryScreen.ts did, from and into the
 * RN app's own caches (same keys and JSON shapes, so a user coming from the
 * RN build keeps theirs):
 *
 * - Microsoft Store prices + Game Pass ids: `user.xcloud.prices` (24h, shared with the Store chart)
 * - Steam prices: `user.steam.prices` (24h)
 * - xCloud popularity order: `user.xcloud.popular` (24h, only once Popular is picked)
 * - xCloud release dates: `user.xcloud`'s `releaseDates`
 * - GFN Most Popular / Newest orders: `gfn.rank.popular` / `gfn.rank.newest` (24h, signed in only)
 */
class LibraryExtrasLoader(
    private val kv: KeyValueStore,
    private val priceSweeper: StorePriceSweeper,
    private val auth: AuthRepository,
    private val scope: CoroutineScope,
    private val preferredGameLanguage: () -> String?,
    private val appLocale: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutableState = MutableStateFlow(LibraryExtras())
    val state: StateFlow<LibraryExtras> = mutableState.asStateFlow()

    private val catalogStore = CatalogStore(kv, now)
    private val priceCache = StorePriceCache(kv, now)
    private val priceClient = StorePriceClient()

    // Signatures of what is already loaded or loading, as the RN refs were.
    @Volatile private var priceSig = ""
    @Volatile private var steamSig = ""
    /** Steam ids the last sweep could not get an answer for, and when they may be asked again. */
    @Volatile private var steamFailed: Set<String> = emptySet()
    @Volatile private var steamRetryAt = 0L
    @Volatile private var steamRetrying = false
    @Volatile private var releaseIds: Set<String> = emptySet()
    @Volatile private var popularMarket = ""
    private val gfnRankLoading = HashSet<String>()

    // Steam review totals: what the rating filter asked for last, one run at a time, with a
    // budget of requests per app run and a pause after Steam throttled.
    private val reviewLock = Any()
    @Volatile private var reviewWanted: List<String> = emptyList()
    @Volatile private var reviewRunning = false
    @Volatile private var reviewCacheRead = false
    @Volatile private var reviewRetryAt = 0L
    @Volatile private var reviewBudget = REVIEW_BUDGET

    private fun region(): StorePrice.MarketLanguage =
        StorePrice.deriveMarketLanguage(preferredGameLanguage(), deviceRegion())

    private fun deviceRegion(): String? =
        Locale.getDefault().country.takeIf { Regex("^[A-Za-z]{2}$").matches(it) }

    /** Prices, Steam prices and release dates for the titles now in the catalog. */
    fun onCatalog(titles: List<CatalogTitle>) {
        val productIds = titles.mapNotNull { it.xcloud?.productId?.takeIf(String::isNotEmpty) }.distinct()
        loadStorePrices(productIds)
        loadReleaseDates(productIds)
        // Owned titles first, so their sale badge doesn't wait behind thousands of others.
        val steamIds = (
            titles.flatMap { t -> t.gfn?.variants.orEmpty().filter { it.owned }.mapNotNull { it.steamAppId } } +
                titles.flatMap { t -> t.gfn?.variants.orEmpty().mapNotNull { it.steamAppId } }
            ).filter { it.isNotEmpty() }.distinct()
        loadSteamPrices(steamIds)
    }

    /**
     * Fresh price snapshots for wishlisted titles the catalogs don't hold
     * (the RN Library's refreshWishlistSnapshots effect): Xbox and Steam by
     * the ids they were wishlisted with. Empty when nothing answered.
     */
    suspend fun wishlistSnapshots(entries: List<WishlistEntry>): Map<String, WishlistSnapshot> {
        val xboxIds = entries.mapNotNull { it.refs?.xbox?.takeIf(String::isNotEmpty) }.distinct()
        val steamIds = entries.mapNotNull { it.refs?.steam?.takeIf(String::isNotEmpty) }.distinct()
        if (xboxIds.isEmpty() && steamIds.isEmpty()) return emptyMap()
        val (market, language) = region()
        val cc = deviceRegion()?.uppercase(Locale.ROOT) ?: "US"
        val xbox = if (xboxIds.isEmpty()) emptyMap() else {
            runCatching { priceClient.fetch(xboxIds, market, language).prices }.getOrDefault(emptyMap())
        }
        val steam = if (steamIds.isEmpty()) emptyMap() else {
            runCatching { SteamPriceClient.fetchPrices(steamIds, cc) }.getOrDefault(emptyMap())
        }
        return WishlistLogic.snapshotsFrom(entries, xbox, steam)
    }

    /** The rank orders the picked sort needs, fetched only once it is picked. */
    fun onSort(sort: SortMode) {
        when (sort) {
            SortMode.POPULAR -> {
                loadXcloudPopular()
                loadGfnRank(GFN_POPULAR)
            }
            SortMode.NEWEST -> loadGfnRank(GFN_NEWEST)
            else -> Unit
        }
    }

    private fun loadStorePrices(productIds: List<String>) {
        if (productIds.isEmpty()) return
        val (market, language) = region()
        val sig = "$market:${productIds.size}"
        if (priceSig == sig) return
        priceSig = sig
        scope.launch {
            val cache = priceCache.fresh(market)
            if (cache != null) {
                mutableState.update {
                    it.copy(
                        xboxPrices = cache.prices,
                        gamePass = cache.gamePass.orEmpty(),
                        xboxRatings = cache.ratings.orEmpty(),
                    )
                }
                if (cache.sig == sig && cache.complete) return@launch
            }
            // One sweep for the Library and the Chart together; after a failure the same ids are
            // not fetched again for a while (the sweeper hands back what that sweep did get).
            val fetched = try {
                priceSweeper.sweep(productIds, market, language, sig)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (fetched != null && (fetched.prices.isNotEmpty() || fetched.gamePass.isNotEmpty())) {
                mutableState.update {
                    it.copy(
                        xboxPrices = it.xboxPrices + fetched.prices,
                        gamePass = it.gamePass + fetched.gamePass,
                        xboxRatings = it.xboxRatings + fetched.ratings,
                    )
                }
            }
            // A failed sweep is asked for again on a later catalog update; the sweeper only
            // fetches once its cooldown is over, so this costs nothing in between.
            if (fetched?.ok != true && priceSig == sig) priceSig = ""
        }
    }

    private fun loadReleaseDates(productIds: List<String>) {
        if (productIds.isEmpty()) return
        val ids = productIds.toSet()
        if (ids == releaseIds) return
        releaseIds = ids
        scope.launch {
            var dates = catalogStore.xcloudReleaseDates()
            publishReleaseDates(productIds, dates)
            val missing = productIds.filter { dates[it] == null }
            if (missing.isEmpty()) return@launch
            val fetched = runCatching { withContext(Dispatchers.IO) { XcloudCatalogClient.getReleaseDates(missing) } }
                .getOrDefault(emptyMap())
            if (fetched.isEmpty()) return@launch
            dates = catalogStore.xcloudReleaseDates() + fetched
            catalogStore.saveXcloudReleaseDates(dates)
            publishReleaseDates(productIds, dates)
        }
    }

    private fun publishReleaseDates(productIds: List<String>, dates: Map<String, String>) {
        val rank = LibraryRanking.releaseDateRank(productIds, dates, now())
        mutableState.update { it.copy(xcloudNewest = rank) }
    }

    private fun loadSteamPrices(appIds: List<String>) {
        if (appIds.isEmpty()) return
        val cc = deviceRegion()?.uppercase(Locale.ROOT) ?: "US"
        val sig = "$cc:${appIds.size}"
        if (steamSig == sig) {
            retryMissingSteamPrices(cc, sig)
            return
        }
        steamSig = sig
        steamFailed = emptySet()
        scope.launch {
            val cache = readSteamCache(cc)
            if (cache != null) {
                // What this session already holds is newer than the cache.
                mutableState.update { it.copy(steamPrices = cache.first + it.steamPrices) }
                if (cache.second == sig) return@launch
            }
            val fetched = runCatching { SteamPriceClient.fetchPricesDetailed(appIds, cc) }
                .getOrDefault(SteamPriceFetch(emptyMap(), appIds.toSet()))
            if (fetched.prices.isEmpty()) {
                steamSig = ""
                return@launch
            }
            mutableState.update { it.copy(steamPrices = it.steamPrices + fetched.prices) }
            noteSteamSweep(fetched, cc, sig)
        }
    }

    /**
     * After a sweep Steam throttled part of, the ids it missed are asked for again on a later
     * catalog update (not the whole catalog, and not before the cooldown), so those titles do not
     * go without their Steam sale until the cache expires.
     */
    private fun retryMissingSteamPrices(cc: String, sig: String) {
        val missing = steamFailed
        if (missing.isEmpty() || steamRetrying || now() < steamRetryAt) return
        steamRetrying = true
        scope.launch {
            try {
                val fetched = runCatching { SteamPriceClient.fetchPricesDetailed(missing.toList(), cc) }
                    .getOrDefault(SteamPriceFetch(emptyMap(), missing))
                if (fetched.prices.isNotEmpty()) mutableState.update { it.copy(steamPrices = it.steamPrices + fetched.prices) }
                noteSteamSweep(fetched, cc, sig)
            } finally {
                steamRetrying = false
            }
        }
    }

    /**
     * Keeps what a sweep got. Only a complete sweep is saved as done for this catalog; a partial
     * one is saved with an empty signature, so the next app start asks again too.
     */
    private fun noteSteamSweep(fetched: SteamPriceFetch, cc: String, sig: String) {
        steamFailed = fetched.failedIds
        steamRetryAt = if (fetched.complete) 0L else now() + STEAM_RETRY_COOLDOWN_MS
        saveSteamCache(mutableState.value.steamPrices, cc, if (fetched.complete) sig else "")
    }

    /**
     * Steam prices fetched elsewhere (the title detail asks Steam afresh each time it opens) so the
     * list shows the same sale the detail does instead of a cache up to a day old.
     */
    fun mergeSteamPrices(prices: Map<String, SteamPriceInfo>) {
        if (prices.isEmpty()) return
        mutableState.update { current ->
            if (prices.all { (id, p) -> current.steamPrices[id] == p }) current
            else current.copy(steamPrices = current.steamPrices + prices)
        }
    }

    /**
     * Steam review totals for [appIds], asked for only while the Store's rating filter is on: one
     * up to [SteamReviewClient.BATCH_SIZE] apps per request, from the front of the list (the order
     * the Store shows), with a budget per run and a stop at the first sign of throttling. What came back is kept
     * for a day. Titles still waiting are shown rather than hidden while this runs
     * ([LibraryExtras.steamReviewsLoading]).
     */
    fun loadSteamReviews(appIds: List<String>) {
        if (appIds.isEmpty()) return
        reviewWanted = appIds.distinct()
        scope.launch {
            if (!reviewCacheRead) {
                reviewCacheRead = true
                readReviewCache()?.let { cached ->
                    mutableState.update { it.copy(steamReviews = cached + it.steamReviews) }
                }
            }
            synchronized(reviewLock) {
                if (reviewRunning || now() < reviewRetryAt) return@launch
                reviewRunning = true
            }
            try {
                while (reviewBudget > 0) {
                    val known = mutableState.value.steamReviews
                    val todo = reviewWanted.filter { it !in known }.take(minOf(reviewBudget, REVIEW_PASS_MAX))
                    if (todo.isEmpty()) break
                    mutableState.update { it.copy(steamReviewsLoading = true) }
                    var gaveUp = false
                    var answeredAny = false
                    for (chunk in todo.chunked(REVIEW_CHUNK)) {
                        val fetched = runCatching { SteamReviewClient.fetch(chunk) }
                            .getOrDefault(SteamReviewFetch(emptyMap(), gaveUp = true))
                        reviewBudget -= chunk.size
                        if (fetched.summaries.isNotEmpty()) {
                            answeredAny = true
                            mutableState.update { it.copy(steamReviews = it.steamReviews + fetched.summaries, steamReviewsFailed = false) }
                            saveReviewCache(mutableState.value.steamReviews)
                        }
                        if (fetched.gaveUp) {
                            gaveUp = true
                            break
                        }
                    }
                    if (gaveUp) {
                        reviewRetryAt = now() + REVIEW_RETRY_COOLDOWN_MS
                        // Nothing came back at all: say so, so the rating filter does not hide every title.
                        if (!answeredAny) mutableState.update { it.copy(steamReviewsFailed = true) }
                        break
                    }
                }
            } finally {
                mutableState.update { it.copy(steamReviewsLoading = false) }
                synchronized(reviewLock) { reviewRunning = false }
            }
        }
    }

    /** `user.steam.reviews`: `{updatedAt, map: {appId: [positive, negative]}}`, younger than 12 hours. */
    private fun readReviewCache(): Map<String, SteamReviewSummary>? {
        val root = readJson(REVIEWS_KEY) ?: return null
        val updatedAt = root.long("updatedAt") ?: return null
        if (now() - updatedAt >= REVIEWS_TTL_MS) return null
        val map = root.get("map")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        return map.entrySet().mapNotNull { (id, value) ->
            val pair = value.takeIf { it.isJsonArray }?.asJsonArray?.takeIf { it.size() == 2 } ?: return@mapNotNull null
            val positive = pair[0].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: return@mapNotNull null
            val negative = pair[1].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: return@mapNotNull null
            id to SteamReviewSummary(positive, negative)
        }.toMap()
    }

    private fun saveReviewCache(reviews: Map<String, SteamReviewSummary>) {
        writeJson(
            REVIEWS_KEY,
            JsonObject().apply {
                addProperty("updatedAt", now())
                add(
                    "map",
                    JsonObject().apply {
                        reviews.forEach { (id, r) ->
                            add(id, JsonArray().apply { add(r.positive); add(r.negative) })
                        }
                    },
                )
            },
        )
    }

    private fun loadXcloudPopular() {
        val (market, language) = region()
        if (popularMarket == market) return
        popularMarket = market
        scope.launch {
            val cached = readOrder(POPULAR_KEY) { it.str("market") == market }
            if (cached != null) {
                mutableState.update { it.copy(xcloudPopular = LibraryRanking.buildRank(cached)) }
                return@launch
            }
            val order = runCatching { withContext(Dispatchers.IO) { PopularOrderClient.fetchOrder(market, language) } }
                .getOrNull()
            if (order == null) {
                popularMarket = ""
                return@launch
            }
            writeJson(
                POPULAR_KEY,
                JsonObject().apply {
                    add("order", order.toJsonArray())
                    addProperty("market", market)
                    addProperty("updatedAt", now())
                },
            )
            mutableState.update { it.copy(xcloudPopular = LibraryRanking.buildRank(order)) }
        }
    }

    private fun loadGfnRank(kind: String) {
        synchronized(gfnRankLoading) { if (!gfnRankLoading.add(kind)) return }
        scope.launch {
            var loaded = false
            try {
                val key = GFN_RANK_PREFIX + kind
                val order = readOrder(key) { true }
                    ?: run {
                        val token = runCatching { auth.gfnJwt() }.getOrNull() ?: return@launch
                        val sort = if (kind == GFN_POPULAR) GFN_SORT_MOST_POPULAR else GFN_SORT_LAST_ADDED
                        val locale = CatalogLocale.gfnGraphqlLocale(appLocale())
                        val fetched = runCatching {
                            withContext(Dispatchers.IO) { GfnCatalogClient.getCatalogOrder(token, locale, sort) }
                        }.getOrDefault(emptyList())
                        if (fetched.isEmpty()) return@launch
                        writeJson(
                            key,
                            JsonObject().apply {
                                add("order", fetched.toJsonArray())
                                addProperty("updatedAt", now())
                            },
                        )
                        fetched
                    }
                val rank = LibraryRanking.buildRank(order)
                mutableState.update { if (kind == GFN_POPULAR) it.copy(gfnPopular = rank) else it.copy(gfnNewest = rank) }
                loaded = true
            } finally {
                // Signed out or failed: try again the next time the sort is picked.
                if (!loaded) synchronized(gfnRankLoading) { gfnRankLoading.remove(kind) }
            }
        }
    }

    // ---- RN cache shapes ----

    private fun readJson(key: String): JsonObject? = try {
        kv.getString(key)?.let { JsonParser.parseString(it) }?.takeIf { it.isJsonObject }?.asJsonObject
    } catch (e: Exception) {
        null
    }

    private fun writeJson(key: String, value: JsonObject) {
        try {
            kv.putString(key, value.toString())
        } catch (e: Exception) {
            // As in JS: a failed write only means a refetch next time.
        }
    }

    private fun JsonObject.str(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.long(name: String): Long? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong

    /** `{order: string[], updatedAt, ...}` younger than a day (getFreshPopularOrder / getFreshGfnRankOrder). */
    private fun readOrder(key: String, accept: (JsonObject) -> Boolean): List<String>? {
        val root = readJson(key) ?: return null
        val order = root.get("order")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val updatedAt = root.long("updatedAt") ?: return null
        if (now() - updatedAt >= TTL_MS || !accept(root)) return null
        return order.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString }
    }

    private fun List<String>.toJsonArray(): JsonArray = JsonArray().also { array -> forEach { array.add(it) } }

    /** steamPriceCache.ts: `{priceMap, cc, sig?, updatedAt}`; prices with the sig they were fetched for. */
    private fun readSteamCache(cc: String): Pair<Map<String, SteamPriceInfo>, String?>? {
        val root = readJson(STEAM_KEY) ?: return null
        val updatedAt = root.long("updatedAt") ?: return null
        if (root.str("cc") != cc || now() - updatedAt >= TTL_MS) return null
        val map = root.get("priceMap")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val prices = map.entrySet().mapNotNull { (id, value) ->
            val p = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val final = p.long("final") ?: return@mapNotNull null
            id to SteamPriceInfo(
                currencyCode = p.str("currencyCode").orEmpty(),
                initial = p.long("initial") ?: final,
                final = final,
                discountPercent = p.long("discountPercent")?.toInt() ?: 0,
            )
        }.toMap()
        return prices to root.str("sig")
    }

    private fun saveSteamCache(prices: Map<String, SteamPriceInfo>, cc: String, sig: String) {
        writeJson(
            STEAM_KEY,
            JsonObject().apply {
                add(
                    "priceMap",
                    JsonObject().apply {
                        prices.forEach { (id, p) ->
                            add(
                                id,
                                JsonObject().apply {
                                    addProperty("currencyCode", p.currencyCode)
                                    addProperty("initial", p.initial)
                                    addProperty("final", p.final)
                                    addProperty("discountPercent", p.discountPercent)
                                },
                            )
                        }
                    },
                )
                addProperty("cc", cc)
                addProperty("sig", sig)
                addProperty("updatedAt", now())
            },
        )
    }

    companion object {
        /** Shared with the RN app; never rename. */
        const val STEAM_KEY = "user.steam.prices"
        const val POPULAR_KEY = "user.xcloud.popular"
        const val GFN_RANK_PREFIX = "gfn.rank."

        /** Additive key: Steam review totals for the Store's rating filter. */
        const val REVIEWS_KEY = "user.steam.reviews"
        private const val REVIEWS_TTL_MS = 12L * 60 * 60 * 1000
        private const val REVIEW_BUDGET = 6000
        private const val REVIEW_PASS_MAX = 1000
        private const val REVIEW_CHUNK = 100
        private const val REVIEW_RETRY_COOLDOWN_MS = 2L * 60 * 1000
        const val GFN_POPULAR = "popular"
        const val GFN_NEWEST = "newest"
        const val TTL_MS = 24L * 60 * 60 * 1000
        private const val STEAM_RETRY_COOLDOWN_MS = 5L * 60 * 1000

        /** gfnCatalog.ts's GFN_SORT_MOST_POPULAR / GFN_SORT_LAST_ADDED. */
        const val GFN_SORT_MOST_POPULAR = "itemMetadata.gfnPopularityRank:ASC,sortName:ASC"
        const val GFN_SORT_LAST_ADDED = "computedValues.libraryAddedDate:DESC,sortName:ASC"
    }
}
