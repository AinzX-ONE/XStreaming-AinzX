package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnEntry
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.catalog.GfnPlayType
import com.xstreaming.catalog.GfnTier
import com.xstreaming.catalog.GfnVariant
import com.xstreaming.catalog.XcloudEntry
import com.xstreaming.library.detail.GfnAccessInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GfnAccessRulesTest {
    private fun gfnTitle(key: String, tier: GfnTier?, playType: GfnPlayType? = null, withXbox: Boolean = false) = CatalogTitle(
        key = key,
        title = key.uppercase(),
        xcloud = if (withXbox) XcloudEntry(productId = key.uppercase(), streamingId = "s-$key", hasEntitlement = false) else null,
        gfn = GfnEntry(listOf(GfnVariant(appId = "g$key", store = "Steam", title = key, playType = playType, minTier = tier))),
    )

    private val both = ProviderScope(xcloud = true, gfn = true)
    private val gfnOnly = ProviderScope(xcloud = false, gfn = true)
    private val xboxOnly = ProviderScope(xcloud = true, gfn = false)

    // ---- the lock badge ----

    @Test
    fun theLockShowsForEveryPaidTierOnTheGeForceNowSideOnly() {
        assertTrue(GfnAccessRules.premiumOnly(gfnTitle("a", GfnTier.PERFORMANCE), both))
        assertTrue(GfnAccessRules.premiumOnly(gfnTitle("b", GfnTier.ULTIMATE), gfnOnly))
        assertFalse(GfnAccessRules.premiumOnly(gfnTitle("c", GfnTier.FREE), both))
        assertFalse(GfnAccessRules.premiumOnly(gfnTitle("d", null), both))
        // GeForce NOW is not looked at: its requirement is not this list's business.
        assertFalse(GfnAccessRules.premiumOnly(gfnTitle("e", GfnTier.PERFORMANCE), xboxOnly))
        assertFalse(GfnAccessRules.premiumOnly(CatalogTitle(key = "x", title = "X"), both))
    }

    @Test
    fun theLockDoesNotDependOnThePlan() {
        // premiumOnly takes no plan at all: the same badge for a Free and an Ultimate account.
        val title = gfnTitle("a", GfnTier.PERFORMANCE)
        assertTrue(GfnAccessRules.premiumOnly(title, both))
    }

    // ---- the paid-members-only filter ----

    private val store = LibraryFilters(mode = LibraryMode.STORE, wishlist = false, sort = SortMode.NAME)

    private fun keys(titles: List<CatalogTitle>, filters: LibraryFilters) =
        LibraryList.build(titles, filters, emptySet(), emptyList(), emptyMap()).map { it.key }

    private val titles = listOf(
        gfnTitle("a", GfnTier.PERFORMANCE),
        gfnTitle("b", GfnTier.FREE),
        gfnTitle("c", null),
        gfnTitle("d", GfnTier.PERFORMANCE, withXbox = true),
        gfnTitle("e", GfnTier.ULTIMATE),
    )

    @Test
    fun theSwitchKeepsOnlyThePaidOnlyTitles() {
        val on = store.copy(premiumOnly = true)
        // GeForce NOW in scope (no provider chip: both are): exactly the titles the list locks.
        assertEquals(listOf("a", "d", "e"), keys(titles, on))
        assertEquals(listOf("a", "d", "e"), keys(titles, on.copy(gfn = true)))
        // Off: everything stays.
        assertEquals(listOf("a", "b", "c", "d", "e"), keys(titles, store))
    }

    @Test
    fun theSwitchIsIndependentOfThePlan() {
        // LibraryFilters carries no plan at all: the same result for any account.
        assertEquals(listOf("a", "d", "e"), keys(titles, store.copy(premiumOnly = true)))
    }

    @Test
    fun withGeForceNowOutOfScopeNothingIsPaidOnly() {
        // Only Xbox Cloud looked at: no title is "paid only" there, so the switch leaves none.
        assertEquals(emptyList<String>(), keys(titles, store.copy(premiumOnly = true, xcloud = true)))
    }

    // ---- the detail ----

    @Test
    fun theDetailHasNothingToSayWithoutAPlayTypeOrAPaidTier() {
        assertNull(GfnAccessInfo.of(CatalogTitle(key = "x", title = "X"), GfnPlan.FREE))
        assertNull(GfnAccessInfo.of(gfnTitle("a", null), GfnPlan.FREE))
        assertNull(GfnAccessInfo.of(gfnTitle("b", GfnTier.FREE), GfnPlan.FREE))
        assertEquals(GfnPlayType.READY_TO_PLAY, GfnAccessInfo.of(gfnTitle("c", GfnTier.FREE, GfnPlayType.READY_TO_PLAY), GfnPlan.FREE)?.playType)
    }

    @Test
    fun theWarningNamesTheTierTheKnownPlanLacks() {
        val title = gfnTitle("a", GfnTier.PERFORMANCE, GfnPlayType.INSTALL_TO_PLAY)
        assertEquals(GfnTier.PERFORMANCE, GfnAccessInfo.of(title, GfnPlan.FREE)?.missing)
        assertNull(GfnAccessInfo.of(title, GfnPlan.PERFORMANCE)?.missing)
        assertNull(GfnAccessInfo.of(title, GfnPlan.UNKNOWN)?.missing)
        val ultimate = gfnTitle("u", GfnTier.ULTIMATE)
        assertEquals(GfnTier.ULTIMATE, GfnAccessInfo.of(ultimate, GfnPlan.PERFORMANCE)?.missing)
        assertEquals(GfnTier.PERFORMANCE, GfnAccessInfo.of(title, GfnPlan.FREE)?.tier)
    }
}
