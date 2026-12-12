package com.xstreaming.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GfnAccessTest {
    // ---- play type and tier ----

    @Test
    fun playTypeReadsNvidiasTwoValuesAndNothingElse() {
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, GfnPlayType.of("INSTALL_TO_PLAY"))
        assertEquals(GfnPlayType.READY_TO_PLAY, GfnPlayType.of(" ready_to_play "))
        assertNull(GfnPlayType.of("FREE_TO_PLAY"))
        assertNull(GfnPlayType.of(""))
        assertNull(GfnPlayType.of(null))
    }

    @Test
    fun tierLabelsMapToThePlanThatPlaysTheTitle() {
        assertEquals(GfnTier.FREE, GfnTier.ofLabel(null))
        assertEquals(GfnTier.FREE, GfnTier.ofLabel(""))
        assertEquals(GfnTier.FREE, GfnTier.ofLabel("Free"))
        assertEquals(GfnTier.PERFORMANCE, GfnTier.ofLabel("Performance"))
        assertEquals(GfnTier.PERFORMANCE, GfnTier.ofLabel("Priority"))
        assertEquals(GfnTier.ULTIMATE, GfnTier.ofLabel("Ultimate"))
        assertTrue(GfnTier.PERFORMANCE.premium)
        assertFalse(GfnTier.FREE.premium)
    }

    @Test
    fun storedTierNamesRoundTripAndAnythingElseIsUnknown() {
        GfnTier.values().forEach { assertEquals(it, GfnTier.of(it.name)) }
        assertNull(GfnTier.of(null))
        assertNull(GfnTier.of("Performance"))
    }

    // ---- the account's plan ----

    @Test
    fun membershipTierMapsToAPlanAndAMissingOneIsNeverFree() {
        assertEquals(GfnPlan.FREE, GfnPlan.fromMembershipTier("FREE"))
        assertEquals(GfnPlan.PERFORMANCE, GfnPlan.fromMembershipTier("PERFORMANCE"))
        assertEquals(GfnPlan.PERFORMANCE, GfnPlan.fromMembershipTier("PRIORITY"))
        assertEquals(GfnPlan.ULTIMATE, GfnPlan.fromMembershipTier("ULTIMATE"))
        assertEquals(GfnPlan.ULTIMATE, GfnPlan.fromMembershipTier("RTX 3080"))
        assertEquals(GfnPlan.UNKNOWN, GfnPlan.fromMembershipTier(null))
        assertEquals(GfnPlan.UNKNOWN, GfnPlan.fromMembershipTier(""))
        assertEquals(GfnPlan.UNKNOWN, GfnPlan.fromMembershipTier("SOMETHING_NEW"))
    }

    @Test
    fun aPlanCoversItsOwnTierAndBelowAndAnUnknownPlanBlocksNothing() {
        assertTrue(GfnPlan.FREE.covers(GfnTier.FREE))
        assertFalse(GfnPlan.FREE.covers(GfnTier.PERFORMANCE))
        assertTrue(GfnPlan.PERFORMANCE.covers(GfnTier.PERFORMANCE))
        assertFalse(GfnPlan.PERFORMANCE.covers(GfnTier.ULTIMATE))
        assertTrue(GfnPlan.ULTIMATE.covers(GfnTier.PERFORMANCE))
        assertTrue(GfnPlan.UNKNOWN.covers(GfnTier.ULTIMATE))
        assertFalse(GfnPlan.UNKNOWN.known)
    }

    // ---- what the GraphQL answer says ----

    @Test
    fun theTierIsKnownOnlyWhenTheFieldCameBack() {
        val paid = GfnCatalogClient.GameAccess.of(
            mapOf("playType" to "INSTALL_TO_PLAY", "minimumMembershipTierLabel" to "Performance"),
        )
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, paid.playType)
        assertEquals(GfnTier.PERFORMANCE, paid.minTier)

        // The key is there with null: NVIDIA says no paid plan is needed.
        val free = GfnCatalogClient.GameAccess.of(
            mapOf("playType" to "READY_TO_PLAY", "minimumMembershipTierLabel" to null),
        )
        assertEquals(GfnPlayType.READY_TO_PLAY, free.playType)
        assertEquals(GfnTier.FREE, free.minTier)

        // The original selection (the extended one was refused): nothing is known about the tier.
        val original = GfnCatalogClient.GameAccess.of(mapOf("playType" to "READY_TO_PLAY", "playabilityState" to "PLAYABLE"))
        assertEquals(GfnPlayType.READY_TO_PLAY, original.playType)
        assertNull(original.minTier)

        assertEquals(GfnCatalogClient.GameAccess.UNKNOWN, GfnCatalogClient.GameAccess.of(null))
        assertEquals(GfnTier.ULTIMATE, GfnCatalogClient.GameAccess.of(mapOf("minimumMembershipTierLabel" to "Ultimate")).minTier)
    }

    // ---- the catalog cache ----

    @Test
    fun aCacheWrittenBeforeTheFieldsExistedLoadsAsUnknown() {
        val old = GfnGame.fromMap(mapOf("id" to "1", "title" to "Halo", "store" to "STEAM"))!!
        assertNull(old.playType)
        assertNull(old.minTier)

        val fresh = GfnGame.fromMap(
            mapOf("id" to "1", "title" to "Halo", "store" to "STEAM", "playType" to "INSTALL_TO_PLAY", "minTier" to "PERFORMANCE"),
        )!!
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, fresh.playType)
        assertEquals(GfnTier.PERFORMANCE, fresh.minTier)

        val junk = GfnGame.fromMap(mapOf("id" to "1", "title" to "Halo", "playType" to "???", "minTier" to 3.0))!!
        assertNull(junk.playType)
        assertNull(junk.minTier)
    }

    @Test
    fun mergingOwnedGamesKeepsTheCatalogsAnswerAndFillsGapsFromTheOwnedOne() {
        val catalog = listOf(
            GfnGame("1", "Halo", "STEAM", playType = GfnPlayType.INSTALL_TO_PLAY, minTier = GfnTier.PERFORMANCE),
            GfnGame("2", "Doom", "STEAM"),
        )
        val owned = listOf(
            GfnGame("1", "Halo", "STEAM", owned = true, playType = GfnPlayType.READY_TO_PLAY, minTier = GfnTier.FREE),
            GfnGame("2", "Doom", "STEAM", owned = true, playType = GfnPlayType.READY_TO_PLAY, minTier = GfnTier.FREE),
        )
        val merged = mergeOwnedGames(catalog, owned)
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, merged[0].playType)
        assertEquals(GfnTier.PERFORMANCE, merged[0].minTier)
        assertEquals(GfnPlayType.READY_TO_PLAY, merged[1].playType)
        assertEquals(GfnTier.FREE, merged[1].minTier)
    }

    @Test
    fun theUnifiedCatalogCarriesBothToTheVariantsAndTheEntryTakesTheHighestTier() {
        val titles = buildUnifiedCatalog(
            emptyList(),
            listOf(
                GfnGame("1", "Halo", "STEAM", playType = GfnPlayType.INSTALL_TO_PLAY, minTier = GfnTier.PERFORMANCE),
                GfnGame("2", "Halo", "EPIC", minTier = GfnTier.ULTIMATE),
            ),
        )
        val gfn = titles.single().gfn!!
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, gfn.variants[0].playType)
        assertEquals(GfnPlayType.INSTALL_TO_PLAY, gfn.playType)
        assertEquals(GfnTier.ULTIMATE, gfn.minTier)

        val unknown = buildUnifiedCatalog(emptyList(), listOf(GfnGame("3", "Doom", "STEAM"))).single().gfn!!
        assertNull(unknown.playType)
        assertNull(unknown.minTier)
    }
}
