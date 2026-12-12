package com.xstreaming.catalog

import com.xstreaming.library.RatingTier
import com.xstreaming.library.tier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamReviewClientTest {
    /** A real GetItems answer (three apps) plus an app that came back without reviews. */
    private val getItems = """
        {"response":{"store_items":[
          {"item_type":0,"id":1245620,"success":1,"appid":1245620,"name":"ELDEN RING",
           "reviews":{"summary_filtered":{"review_count":843202,"percent_positive":93,"review_score":8,"review_score_label":"非常に好評"},
                      "summary_language_specific":{"review_count":5722,"percent_positive":75,"review_score":6}}},
          {"item_type":0,"id":730,"success":1,"appid":730,"name":"Counter-Strike 2",
           "reviews":{"summary_filtered":{"review_count":10026142,"percent_positive":85,"review_score":8,"review_score_label":"非常に好評"}}},
          {"item_type":0,"id":1358020,"success":1,"appid":1358020,"name":"41 Hours",
           "reviews":{"summary_filtered":{"review_count":16,"percent_positive":37,"review_score":4,"review_score_label":"やや不評"}}},
          {"item_type":0,"id":999,"success":1,"appid":999,"name":"No reviews yet"}
        ]}}
    """.trimIndent()

    @Test
    fun getItemsAnswerBecomesPositiveAndNegativeTotals() {
        val parsed = SteamReviewClient.parseItems(getItems, listOf("1245620", "730", "1358020", "999", "42"))!!
        // 93% of 843,202.
        assertEquals(RatingTier.VERY_POSITIVE, parsed["1245620"]!!.tier)
        assertEquals(RatingTier.VERY_POSITIVE, parsed["730"]!!.tier)
        // 16 reviews, 37% positive: Steam's "mostly negative".
        assertEquals(RatingTier.MOSTLY_NEGATIVE, parsed["1358020"]!!.tier)
        // No reviews, and an id the answer does not mention at all, are answered: 0 / 0, no verdict.
        assertEquals(SteamReviewSummary(0, 0), parsed["999"])
        assertEquals(SteamReviewSummary(0, 0), parsed["42"])
        assertNull(parsed["999"]!!.tier)
        assertEquals(16L, parsed["1358020"]!!.let { it.positive + it.negative })
    }

    @Test
    fun aHomePageInsteadOfJsonIsNotAnAnswer() {
        assertNull(SteamReviewClient.parseItems("<!DOCTYPE html><html></html>", listOf("1")))
        assertNull(SteamReviewClient.parseItems("""{"response":{}}""", listOf("1")))
    }

    @Test
    fun requestAsksForReviewsOfEveryNumericId() {
        val input = SteamReviewClient.itemsInput(listOf("1245620", "730", "oops"))
        assertTrue(input.contains("\"appid\":1245620"))
        assertTrue(input.contains("\"appid\":730"))
        assertFalse(input.contains("oops"))
        assertTrue(input.contains("\"include_reviews\":true"))
    }

    @Test
    fun aSweepAsksManyAppsPerRequest() = runBlocking {
        val urls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val ids = (1..120).map { it.toString() }
        val fetched = SteamReviewClient.fetch(ids, get = { url ->
            urls += url.toString()
            // Echo an item without reviews for the first requested id only; the rest are filled as 0 / 0.
            getItems
        })
        // 120 ids in batches of 50: three requests, not 120.
        assertEquals(3, urls.size)
        assertTrue(urls.all { it.startsWith("https://api.steampowered.com/IStoreBrowseService/GetItems/v1") })
        assertFalse(fetched.gaveUp)
        assertEquals(120 + 4, fetched.summaries.size) // the four ids of the fixture answer beyond the 120
        assertEquals(0, fetched.failedBatches)
    }

    @Test
    fun whenSteamRedirectsEverythingTheSweepGivesUpInsteadOfHammering() = runBlocking {
        var calls = 0
        val ids = (1..400).map { it.toString() }
        // Both endpoints answer with the Steam home page.
        val fetched = SteamReviewClient.fetch(ids, get = { calls++; "<!DOCTYPE html><html></html>" })
        assertTrue(fetched.gaveUp)
        assertTrue(fetched.summaries.isEmpty())
        assertTrue(fetched.failedBatches >= 3)
        assertFalse(fetched.fallbackUsed)
        // Far fewer than one request per app.
        assertTrue("calls=$calls", calls < 60)
    }

    @Test
    fun theOldPerAppEndpointStillWorksAsAFallback() = runBlocking {
        val ok = """{"success":1,"query_summary":{"total_positive":900,"total_negative":100}}"""
        val fetched = SteamReviewClient.fetch(listOf("1", "2"), get = { url ->
            if (url.encodedPath.startsWith("/appreviews/")) ok else "<html></html>"
        })
        assertTrue(fetched.fallbackUsed)
        assertEquals(SteamReviewSummary(900, 100), fetched.summaries["1"])
        assertEquals(SteamReviewSummary(900, 100), fetched.summaries["2"])
        assertNotNull(fetched.summaries["2"])
    }
}
