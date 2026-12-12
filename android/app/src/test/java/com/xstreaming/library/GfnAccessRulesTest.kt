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

    // ---- the plan filter ----

    @Test
    fun aLowerPlanLocksAGeForceNowOnlyTitle() {
        val perf = gfnTitle("a", GfnTier.PERFORMANCE)
        assertTrue(GfnAccessRules.lockedByPlan(perf, GfnPlan.FREE, gfnOnly))
        assertFalse(GfnAccessRules.lockedByPlan(perf, GfnPlan.PERFORMANCE, gfnOnly))
        assertFalse(GfnAccessRules.lockedByPlan(perf, GfnPlan.ULTIMATE, gfnOnly))
        val ultimate = gfnTitle("u", GfnTier.ULTIMATE)
        assertTrue(GfnAccessRules.lockedByPlan(ultimate, GfnPlan.PERFORMANCE, gfnOnly))
        assertFalse(GfnAccessRules.lockedByPlan(gfnTitle("f", GfnTier.FREE), GfnPlan.FREE, gfnOnly))
    }

    @Test
    fun anUnknownPlanOrTierNeverLocksAnything() {
        assertFalse(GfnAccessRules.lockedByPlan(gfnTitle("a", GfnTier.ULTIMATE), GfnPlan.UNKNOWN, gfnOnly))
        assertFalse(GfnAccessRules.lockedByPlan(gfnTitle("b", null), GfnPlan.FREE, gfnOnly))
        assertFalse(GfnAccessRules.lockedByPlan(CatalogTitle(key = "x", title = "X"), GfnPlan.FREE, gfnOnly))
    }

    @Test
    fun aTitleXboxCloudPlaysToStaysWhileThatServiceIsInScope() {
        val shared = gfnTitle("a", GfnTier.PERFORMANCE, withXbox = true)
        assertFalse(GfnAccessRules.lockedByPlan(shared, GfnPlan.FREE, both))
        assertTrue(GfnAccessRules.lockedByPlan(shared, GfnPlan.FREE, gfnOnly))
        // GeForce NOW out of scope: nothing of it counts.
        assertFalse(GfnAccessRules.lockedByPlan(shared, GfnPlan.FREE, xboxOnly))
    }

    private val store = LibraryFilters(mode = LibraryMode.STORE, wishlist = false, sort = SortMode.NAME)

    private fun keys(titles: List<CatalogTitle>, filters: LibraryFilters) =
        LibraryList.build(titles, filters, emptySet(), emptyList(), emptyMap()).map { it.key }

    @Test
    fun theStoreListDropsWhatThePlanCannotPlay() {
        val titles = listOf(
            gfnTitle("a", GfnTier.PERFORMANCE),
            gfnTitle("b", GfnTier.FREE),
            gfnTitle("c", null),
            gfnTitle("d", GfnTier.PERFORMANCE, withXbox = true),
            gfnTitle("e", GfnTier.ULTIMATE),
        )
        val free = store.copy(playableOnly = true, gfnPlan = GfnPlan.FREE)
        assertEquals(listOf("b", "c", "d"), keys(titles, free))
        assertEquals(listOf("b", "c", "d"), keys(titles, free.copy(xcloud = false, gfn = false)))
        // Only GeForce NOW looked at: the title Xbox also has is no longer saved by it.
        assertEquals(listOf("b", "c"), keys(titles, free.copy(gfn = true)))

        val perf = store.copy(playableOnly = true, gfnPlan = GfnPlan.PERFORMANCE)
        assertEquals(listOf("a", "b", "c", "d"), keys(titles, perf))
        assertEquals(listOf("a", "b", "c", "d", "e"), keys(titles, store.copy(playableOnly = true, gfnPlan = GfnPlan.ULTIMATE)))
    }

    @Test
    fun theSwitchDoesNothingUntilThePlanIsKnownOrWhenOff() {
        val titles = listOf(gfnTitle("a", GfnTier.ULTIMATE), gfnTitle("b", GfnTier.FREE))
        assertEquals(listOf("a", "b"), keys(titles, store.copy(playableOnly = true, gfnPlan = GfnPlan.UNKNOWN)))
        assertEquals(listOf("a", "b"), keys(titles, store.copy(playableOnly = false, gfnPlan = GfnPlan.FREE)))
        assertFalse(store.copy(playableOnly = true, gfnPlan = GfnPlan.UNKNOWN).playableActive)
        assertTrue(store.copy(playableOnly = true, gfnPlan = GfnPlan.FREE).playableActive)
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
