package com.xstreaming.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GfnCatalogFieldDiagTest {
    private fun app(
        title: String,
        store: String = "Steam",
        playType: String? = null,
        tier: String? = null,
        tag: String? = null,
        installed: Boolean? = null,
    ): Map<String, Any?> {
        val gfn = linkedMapOf<String, Any?>("playabilityState" to "PLAYABLE")
        if (playType != null) gfn["playType"] = playType
        if (tier != null) gfn["minimumMembershipTierLabel"] = tier
        if (tag != null) gfn["catalogSkuStrings"] = mapOf("SKU_BASED_TAG" to tag, "SKU_BASED_PLAYABILITY_TEXT" to null)
        val library = linkedMapOf<String, Any?>("status" to "NOT_OWNED")
        if (installed != null) library["installed"] = installed
        return mapOf(
            "title" to title,
            "gfn" to gfn,
            "variants" to listOf(mapOf("appStore" to store, "gfn" to mapOf("status" to "AVAILABLE", "library" to library))),
        )
    }

    private val ok = mapOf<String, Any?>("data" to mapOf("apps" to mapOf("items" to emptyList<Any>())))

    // ---- needsFallback ----

    @Test
    fun `a transport failure needs the fallback`() {
        assertTrue(GfnCatalogFieldDiag.needsFallback(null))
    }

    @Test
    fun `graphql errors without app data need the fallback`() {
        val payload = mapOf<String, Any?>("errors" to listOf(mapOf("message" to "Cannot query field")))
        assertTrue(GfnCatalogFieldDiag.needsFallback(payload))
        assertTrue(GfnCatalogFieldDiag.needsFallback(mapOf("data" to null, "errors" to listOf("x"))))
    }

    @Test
    fun `a page with apps is kept even when it also carries errors`() {
        val partial = mapOf<String, Any?>(
            "data" to mapOf("apps" to mapOf("items" to listOf<Any>())),
            "errors" to listOf(mapOf("message" to "one field failed")),
        )
        assertFalse(GfnCatalogFieldDiag.needsFallback(partial))
        assertFalse(GfnCatalogFieldDiag.needsFallback(ok))
    }

    // ---- fetchWithFallback ----

    @Test
    fun `the extended answer is used when it works and the original is never asked`() = runBlocking {
        val gate = GfnCatalogFieldDiag.Gate()
        var originalCalls = 0
        val result = GfnCatalogFieldDiag.fetchWithFallback(
            gate,
            extended = { ok },
            original = { originalCalls++; emptyMap() },
        )
        assertEquals(ok, result)
        assertEquals(0, originalCalls)
        assertFalse(gate.extendedRefused)
    }

    @Test
    fun `a refused extended query falls back once and is not tried again`() = runBlocking {
        val gate = GfnCatalogFieldDiag.Gate()
        var extendedCalls = 0
        val plain = mapOf<String, Any?>("data" to mapOf("apps" to mapOf("items" to listOf<Any>())), "marker" to 1)
        val refused = mapOf<String, Any?>("errors" to listOf("bad field"))
        val first = GfnCatalogFieldDiag.fetchWithFallback(gate, { extendedCalls++; refused }, { plain })
        assertEquals(plain, first)
        assertTrue(gate.extendedRefused)
        val second = GfnCatalogFieldDiag.fetchWithFallback(gate, { extendedCalls++; refused }, { plain })
        assertEquals(plain, second)
        assertEquals(1, extendedCalls)
    }

    @Test
    fun `an extended query that throws or answers null also falls back`() = runBlocking {
        val gate = GfnCatalogFieldDiag.Gate()
        val viaThrow = GfnCatalogFieldDiag.fetchWithFallback(gate, { throw java.io.IOException("boom") }, { ok })
        assertEquals(ok, viaThrow)
        assertTrue(gate.extendedRefused)
        val gate2 = GfnCatalogFieldDiag.Gate()
        val viaNull = GfnCatalogFieldDiag.fetchWithFallback(gate2, { null }, { ok })
        assertEquals(ok, viaNull)
        assertTrue(gate2.extendedRefused)
    }

    @Test
    fun `the original query's failure is not hidden`() {
        val gate = GfnCatalogFieldDiag.Gate()
        var thrown: Throwable? = null
        try {
            runBlocking {
                GfnCatalogFieldDiag.fetchWithFallback(gate, { null }, { throw java.io.IOException("original failed") })
            }
        } catch (e: java.io.IOException) {
            thrown = e
        }
        assertEquals("original failed", thrown?.message)
        assertFalse(gate.extendedRefused)
    }

    // ---- Stats ----

    @Test
    fun `stats count each value and name three example titles at most`() {
        val stats = GfnCatalogFieldDiag.Stats()
        listOf("A", "B", "C", "D").forEach { stats.add(app(it, tier = "Premium", tag = "Install-to-Play", playType = "INSTALL")) }
        stats.add(app("E", store = "Epic", tier = "Free", tag = null, installed = true))
        val lines = stats.lines()
        assertTrue(lines.first().startsWith("apps=5 variants=5"))
        assertTrue(lines.any { it == "minimumMembershipTierLabel: Premium=4; Free=1" })
        assertTrue(lines.any { it == "SKU_BASED_TAG: Install-to-Play=4; (absent)=1" })
        assertTrue(lines.any { it == "tier | skuTag: Premium | Install-to-Play=4; Free | (absent)=1" })
        assertTrue(lines.any { it == "library.installed: (absent)=4; true=1" })
        val examples = lines.first { it.startsWith("examples SKU_BASED_TAG: ") }
        assertTrue(examples.contains("Install-to-Play: A (Steam), B (Steam), C (Steam)"))
        assertFalse(examples.contains("D (Steam)"))
    }

    @Test
    fun `an app without the extended fields reads as absent and does not fail`() {
        val stats = GfnCatalogFieldDiag.Stats()
        stats.add(mapOf("title" to "Plain"))
        val lines = stats.lines()
        assertTrue(lines.first().startsWith("apps=1 variants=0 extendedFieldsSeenOnApps=0"))
        assertTrue(lines.any { it == "minimumMembershipTierLabel: (absent)=1" })
    }

    @Test
    fun `long histograms are split into lines under the cap`() {
        val stats = GfnCatalogFieldDiag.Stats()
        for (i in 0 until 200) stats.add(app("Game $i", tier = "Tier-with-a-long-name-$i", tag = "Tag-$i".repeat(3)))
        val lines = stats.lines()
        assertTrue(lines.size > 10)
        assertTrue(lines.all { it.length <= 1500 })
        assertTrue(lines.any { it.contains("(+") && it.contains("more)") })
    }
}
