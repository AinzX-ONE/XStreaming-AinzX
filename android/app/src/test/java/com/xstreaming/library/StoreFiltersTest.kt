package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnEntry
import com.xstreaming.catalog.GfnVariant
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.SteamReviewClient
import com.xstreaming.catalog.SteamReviewSummary
import com.xstreaming.catalog.XcloudEntry
import com.xstreaming.chart.PriceInfo
import com.xstreaming.chart.RatingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreFiltersTest {
    // ---- price slider ----

    @Test
    fun yenSliderIsFiveHundredAStepAndTheEndMeansEverything() {
        val scale = PriceScale.of("JPY")
        assertEquals(0.0, scale.limit(0)!!, 0.0)
        assertEquals(500.0, scale.limit(1)!!, 0.0)
        assertEquals(9_500.0, scale.limit(19)!!, 0.0)
        // 10,000 yen or more is the last position: no ceiling at all.
        assertNull(scale.limit(PriceScale.NO_LIMIT))
        assertEquals(10_000.0, scale.top, 0.0)
    }

    @Test
    fun otherCurrenciesGetTheirOwnScale() {
        assertEquals(5.0, PriceScale.of("USD").step, 0.0)
        assertEquals(100.0, PriceScale.of("eur").top, 0.0)
        assertEquals(5_000.0, PriceScale.of("KRW").step, 0.0)
        assertEquals(100_000.0, PriceScale.of("KRW").top, 0.0)
        // An unknown currency falls back to the two-decimal default.
        assertEquals(5.0, PriceScale.of("XYZ").step, 0.0)
        assertEquals(5.0, PriceScale.of(null).step, 0.0)
    }

    @Test
    fun sliderCurrencyFollowsTheLoadedPrices() {
        assertEquals("JPY", PriceScale.currencyFor("jpy", "USD", "EUR"))
        assertEquals("USD", PriceScale.currencyFor(null, "USD", "EUR"))
        assertEquals("EUR", PriceScale.currencyFor("", null, "EUR"))
        assertEquals("USD", PriceScale.currencyFor(null, null, null))
    }

    // ---- Steam verdicts ----

    @Test
    fun steamVerdictsFollowItsPublishedRules() {
        assertEquals(RatingTier.OVERWHELMINGLY_POSITIVE, RatingTier.of(96.0, 1_200))
        assertEquals(RatingTier.VERY_POSITIVE, RatingTier.of(96.0, 499))
        assertEquals(RatingTier.VERY_POSITIVE, RatingTier.of(85.0, 50))
        assertEquals(RatingTier.POSITIVE, RatingTier.of(85.0, 49))
        assertEquals(RatingTier.MOSTLY_POSITIVE, RatingTier.of(75.0, 300))
        assertEquals(RatingTier.MIXED, RatingTier.of(55.0, 300))
        assertEquals(RatingTier.MOSTLY_NEGATIVE, RatingTier.of(30.0, 300))
        assertEquals(RatingTier.NEGATIVE, RatingTier.of(10.0, 30))
        assertEquals(RatingTier.VERY_NEGATIVE, RatingTier.of(10.0, 80))
        assertEquals(RatingTier.OVERWHELMINGLY_NEGATIVE, RatingTier.of(5.0, 900))
    }

    @Test
    fun fewerThanTenReviewsEarnNoVerdict() {
        assertNull(RatingTier.of(100.0, 9))
        assertNull(RatingTier.ofCounts(positive = 0, negative = 0))
        assertEquals(RatingTier.POSITIVE, RatingTier.ofCounts(positive = 9, negative = 1))
    }

    @Test
    fun anUnknownCountCanReadVeryPositiveButNeverOverwhelming() {
        assertEquals(RatingTier.VERY_POSITIVE, RatingTier.of(99.0, null))
    }

    // ---- Xbox stars on Steam's scale ----

    @Test
    fun xboxStarsMapOntoSteamsPositiveShare() {
        assertEquals(0.0, RatingTier.xboxPercent(1.0), 1e-9)
        assertEquals(40.0, RatingTier.xboxPercent(2.8), 1e-9)
        assertEquals(70.0, RatingTier.xboxPercent(3.5), 1e-9)
        assertEquals(80.0, RatingTier.xboxPercent(4.2), 1e-9)
        assertEquals(95.0, RatingTier.xboxPercent(4.6), 1e-9)
        assertEquals(100.0, RatingTier.xboxPercent(9.0), 1e-9)
        assertEquals(0.0, RatingTier.xboxPercent(0.2), 1e-9)
    }

    @Test
    fun xboxStarsGetSteamsLabels() {
        assertEquals(RatingTier.VERY_POSITIVE, RatingTier.ofXbox(4.5, 120))
        assertEquals(RatingTier.MOSTLY_POSITIVE, RatingTier.ofXbox(4.0, 120))
        assertEquals(RatingTier.OVERWHELMINGLY_POSITIVE, RatingTier.ofXbox(4.7, 600))
        assertEquals(RatingTier.VERY_POSITIVE, RatingTier.ofXbox(4.7, 120))
        assertEquals(RatingTier.MIXED, RatingTier.ofXbox(3.0, 80))
        assertEquals(RatingTier.POSITIVE, RatingTier.ofXbox(4.3, 20))
        // Unrated, or too few ratings.
        assertNull(RatingTier.ofXbox(0.0, 0))
        assertNull(RatingTier.ofXbox(4.9, 3))
    }

    @Test
    fun ratingFloorKeepsEverythingFromTheChosenVerdictUp() {
        assertTrue(RatingFloor.passes(0, null))
        assertFalse(RatingFloor.passes(1, null))
        assertTrue(RatingFloor.passes(1, RatingTier.MIXED))
        assertFalse(RatingFloor.passes(2, RatingTier.MIXED))
        assertTrue(RatingFloor.passes(3, RatingTier.VERY_POSITIVE))
        assertFalse(RatingFloor.passes(RatingFloor.MAX_POSITION, RatingTier.VERY_POSITIVE))
        assertTrue(RatingFloor.passes(RatingFloor.MAX_POSITION, RatingTier.OVERWHELMINGLY_POSITIVE))
    }

    // ---- Steam review summary body ----

    @Test
    fun parsesTheReviewSummaryAndRejectsAnythingElse() {
        val ok = """{"success":1,"query_summary":{"num_reviews":0,"total_positive":900,"total_negative":100,"total_reviews":1000}}"""
        assertEquals(SteamReviewSummary(900, 100), SteamReviewClient.parse(ok))
        assertNull(SteamReviewClient.parse("""{"success":0}"""))
        assertNull(SteamReviewClient.parse("<!DOCTYPE html><html></html>"))
        assertEquals(RatingTier.VERY_POSITIVE, SteamReviewSummary(900, 100).tier)
    }

    // ---- the list ----

    private fun xbox(key: String, name: String) = CatalogTitle(
        key = key,
        title = name,
        xcloud = XcloudEntry(productId = key.uppercase(), streamingId = "s-$key", hasEntitlement = false),
    )

    private fun steam(key: String, name: String) = CatalogTitle(
        key = key,
        title = name,
        gfn = GfnEntry(listOf(GfnVariant(appId = "g$key", store = "Steam", title = name, steamAppId = "9$key"))),
    )

    private fun price(amount: Double, currency: String = "JPY") = PriceInfo(amount, amount, currency, onSale = false)

    private fun build(titles: List<CatalogTitle>, filters: LibraryFilters, extras: LibraryExtras, wishlist: List<WishlistEntry> = emptyList()) =
        LibraryList.build(titles, filters, emptySet(), wishlist, emptyMap(), extras).map { it.key }

    private val store = LibraryFilters(mode = LibraryMode.STORE, wishlist = false, sort = SortMode.NAME)

    @Test
    fun priceCeilingKeepsTitlesAtOrBelowItAndHidesUnpriced() {
        val titles = listOf(xbox("a", "A"), xbox("b", "B"), xbox("c", "C"), xbox("d", "D"), steam("e", "E"))
        val extras = LibraryExtras(
            xboxPrices = mapOf(
                "A" to price(0.0),
                "B" to price(1_500.0),
                "C" to price(1_501.0),
                // Not the slider's currency: cannot be compared, so it is left out.
                "D" to price(10.0, "USD"),
            ),
            steamPrices = mapOf("9e" to SteamPriceInfo("JPY", 200_000, 120_000, 40)),
        )
        val limit = LibraryFilters(mode = LibraryMode.STORE, wishlist = false, sort = SortMode.NAME, priceLimit = 1_500.0, priceCurrency = "JPY")
        assertEquals(listOf("a", "b", "e"), build(titles, limit, extras))
        val free = limit.copy(priceLimit = 0.0)
        assertEquals(listOf("a"), build(titles, free, extras))
        // No ceiling: nothing is hidden for lack of a price.
        assertEquals(listOf("a", "b", "c", "d", "e"), build(titles, store, extras))
    }

    @Test
    fun priceUsesTheCheapestOfTheLookedAtServices() {
        val both = CatalogTitle(
            key = "x",
            title = "X",
            xcloud = XcloudEntry(productId = "X", streamingId = "s", hasEntitlement = false),
            gfn = GfnEntry(listOf(GfnVariant(appId = "gx", store = "Steam", title = "X", steamAppId = "9x"))),
        )
        val extras = LibraryExtras(
            xboxPrices = mapOf("X" to price(3_000.0)),
            steamPrices = mapOf("9x" to SteamPriceInfo("JPY", 500_000, 400_000, 20)),
        )
        val scope = ProviderScope(xcloud = true, gfn = true)
        assertEquals(3_000.0, LibraryRanking.price(both, extras, scope, "JPY")!!, 0.0)
        assertEquals(3_000.0, LibraryRanking.price(both, extras, ProviderScope(xcloud = true, gfn = false), "JPY")!!, 0.0)
        assertEquals(4_000.0, LibraryRanking.price(both, extras, ProviderScope(xcloud = false, gfn = true), "JPY")!!, 0.0)
    }

    @Test
    fun ratingFloorUsesXboxStarsAndSteamReviewsOnOneScale() {
        val titles = listOf(xbox("a", "A"), xbox("b", "B"), steam("c", "C"), steam("d", "D"), xbox("e", "E"))
        val extras = LibraryExtras(
            xboxRatings = mapOf("A" to RatingInfo(4.5, 200), "B" to RatingInfo(3.0, 200), "E" to RatingInfo(4.9, 2)),
            steamReviews = mapOf("9c" to SteamReviewSummary(950, 50), "9d" to SteamReviewSummary(60, 40)),
        )
        val veryPositive = store.copy(ratingStep = 4)
        assertEquals(listOf("a", "c"), build(titles, veryPositive, extras))
        val mixed = store.copy(ratingStep = 1)
        // E has too few ratings for a verdict, so it never passes a floor.
        assertEquals(listOf("a", "b", "c", "d"), build(titles, mixed, extras))
        assertEquals(5, build(titles, store, extras).size)
    }

    @Test
    fun aTitleWaitingForItsSteamVerdictStaysWhileTheFetchRuns() {
        val titles = listOf(steam("c", "C"), steam("d", "D"))
        val extras = LibraryExtras(steamReviews = mapOf("9c" to SteamReviewSummary(10, 90)), steamReviewsLoading = true)
        val filters = store.copy(ratingStep = 3)
        // C answered (bad), D has not: it is shown until its answer is in.
        assertEquals(listOf("d"), build(titles, filters, extras))
        assertEquals(emptyList<String>(), build(titles, filters, extras.copy(steamReviewsLoading = false)))
    }

    @Test
    fun aFailedSteamFetchDoesNotEmptyTheListUnderTheRatingFloor() {
        val titles = listOf(steam("c", "C"), steam("d", "D"), xbox("a", "A"))
        val extras = LibraryExtras(
            xboxRatings = mapOf("A" to RatingInfo(3.0, 200)),
            steamReviewsLoading = false,
            steamReviewsFailed = true,
        )
        val filters = store.copy(ratingStep = 3)
        // Steam never answered: its titles are kept (unknown), only the Xbox one with a known low verdict goes.
        assertEquals(listOf("c", "d"), build(titles, filters, extras))
        // Once the answers are in (not failed any more) a title without a verdict is out again.
        val answered = extras.copy(steamReviewsFailed = false, steamReviews = mapOf("9c" to SteamReviewSummary(0, 0), "9d" to SteamReviewSummary(0, 0)))
        assertEquals(emptyList<String>(), build(titles, filters, answered))
    }

    @Test
    fun wishlistAndFavoriteSwitchesStillFilter() {
        val titles = listOf(xbox("a", "A"), xbox("b", "B"))
        val wish = listOf(WishlistEntry(key = "b", title = "B", addedAt = 1))
        assertEquals(listOf("b"), build(titles, store.copy(wishlist = true), LibraryExtras(), wish))
        assertEquals(listOf("a", "b"), build(titles, store.copy(wishlist = false), LibraryExtras(), wish))
        val owned = listOf(
            CatalogTitle(key = "o", title = "O", xcloud = XcloudEntry(productId = "O", streamingId = "s", hasEntitlement = true)),
            CatalogTitle(key = "p", title = "P", xcloud = XcloudEntry(productId = "P", streamingId = "s", hasEntitlement = true)),
        )
        val fav = LibraryList.build(
            owned,
            LibraryFilters(mode = LibraryMode.OWNED, favorite = true, sort = SortMode.NAME),
            favoriteKeys = setOf("p"),
            wishlist = emptyList(),
            playHistory = emptyMap(),
        ).map { it.key }
        assertEquals(listOf("p"), fav)
    }
}
