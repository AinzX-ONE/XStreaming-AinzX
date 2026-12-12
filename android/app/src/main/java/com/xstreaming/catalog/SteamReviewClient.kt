package com.xstreaming.catalog

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xstreaming.core.diag.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** Steam's own positive / negative review totals for one app, as its review summary gives them. */
data class SteamReviewSummary(val positive: Long, val negative: Long)

/**
 * What a sweep of review summaries got: the [summaries] answered (an app with no reviews is
 * answered with 0 / 0), and whether the sweep [gaveUp] early because Steam throttled it or kept
 * failing. Ids that failed are simply missing. The rest only feeds the log line.
 */
data class SteamReviewFetch(
    val summaries: Map<String, SteamReviewSummary>,
    val gaveUp: Boolean,
    val requested: Int = 0,
    val failedBatches: Int = 0,
    val fallbackUsed: Boolean = false,
)

/**
 * Steam's public review summaries. The store's own `IStoreBrowseService/GetItems` answers many
 * apps per request (`reviews.summary_filtered`: count and percent positive); the older one-app
 * `/appreviews/<appid>` endpoint is only a fallback, because Steam answers it with a redirect to its
 * home page for some networks. A sweep is small by design (the caller only asks for the titles the
 * Store's rating filter is looking at), runs a couple of requests at a time, and stops at the first
 * sign of throttling.
 */
object SteamReviewClient {
    const val TAG = "steam-reviews"

    private const val ITEMS_URL = "https://api.steampowered.com/IStoreBrowseService/GetItems/v1"
    private const val REVIEWS_URL = "https://store.steampowered.com/appreviews/"
    const val BATCH_SIZE = 50
    private const val CONCURRENCY = 3

    /** Consecutive failed batches (retry and fallback included) after which the sweep stops asking. */
    private const val GIVE_UP_AFTER_BATCHES = 3

    /**
     * Fetches [appIds] (already deduplicated). [onProgress] is called with each answered
     * summary, from IO threads; it must be quick and thread-safe. [get] returns a response body
     * for a url, or null when Steam did not answer with one (throttle, redirect, transport error).
     */
    suspend fun fetch(
        appIds: List<String>,
        onProgress: (id: String, summary: SteamReviewSummary) -> Unit = { _, _ -> },
        get: (HttpUrl) -> String? = ::httpGet,
    ): SteamReviewFetch = withContext(Dispatchers.IO) {
        val ids = appIds.filter { it.isNotEmpty() }.distinct()
        val summaries = ConcurrentHashMap<String, SteamReviewSummary>()
        val streak = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val fallbackDead = AtomicBoolean(false)
        val fallbackUsed = AtomicBoolean(false)
        val semaphore = Semaphore(CONCURRENCY)
        coroutineScope {
            ids.chunked(BATCH_SIZE).forEach { batch ->
                launch {
                    semaphore.acquire()
                    try {
                        if (streak.get() >= GIVE_UP_AFTER_BATCHES) return@launch
                        var answered = fetchBatch(batch, get)
                        if (answered == null) answered = fetchBatch(batch, get)
                        if (answered == null && !fallbackDead.get()) {
                            // The per-app endpoint: probe one app first, so a redirecting network is not hammered.
                            val probe = fetchOne(batch.first(), get)
                            if (probe == null) {
                                fallbackDead.set(true)
                            } else {
                                fallbackUsed.set(true)
                                val one = HashMap<String, SteamReviewSummary>()
                                one[batch.first()] = probe
                                batch.drop(1).forEach { id -> fetchOne(id, get)?.let { one[id] = it } }
                                answered = one
                            }
                        }
                        if (answered == null || answered.isEmpty()) {
                            failed.incrementAndGet()
                            streak.incrementAndGet()
                        } else {
                            streak.set(0)
                            answered.forEach { (id, summary) ->
                                summaries[id] = summary
                                onProgress(id, summary)
                            }
                        }
                    } finally {
                        semaphore.release()
                    }
                }
            }
        }
        val result = SteamReviewFetch(
            summaries = summaries,
            gaveUp = streak.get() >= GIVE_UP_AFTER_BATCHES,
            requested = ids.size,
            failedBatches = failed.get(),
            fallbackUsed = fallbackUsed.get(),
        )
        log(result)
        result
    }

    private fun log(result: SteamReviewFetch) {
        val sample = result.summaries.entries.take(3).joinToString(", ") { (id, s) ->
            "$id=${percentLabel(s)}(${s.positive}/${s.negative})"
        }
        runCatching {
            Diagnostics.log(
                TAG,
                "requested=${result.requested} answered=${result.summaries.size} failedBatches=${result.failedBatches} " +
                    "fallback=${result.fallbackUsed} gaveUp=${result.gaveUp} batchSize=$BATCH_SIZE sample=[$sample]",
            )
        }
    }

    /**
     * One GetItems request for [ids]: every id of the batch is answered (an app Steam has nothing
     * for counts as 0 / 0), or null when the request failed.
     */
    private fun fetchBatch(ids: List<String>, get: (HttpUrl) -> String?): Map<String, SteamReviewSummary>? = try {
        val url = ITEMS_URL.toHttpUrl().newBuilder()
            .addQueryParameter("input_json", itemsInput(ids))
            .build()
        get(url)?.let { parseItems(it, ids) }
    } catch (e: RuntimeException) {
        null
    }

    /** The `input_json` of a GetItems request asking for the review summaries of [ids]. */
    fun itemsInput(ids: List<String>): String = JsonObject().apply {
        add(
            "ids",
            JsonArray().apply {
                ids.mapNotNull { it.toLongOrNull() }.forEach { id -> add(JsonObject().apply { addProperty("appid", id) }) }
            },
        )
        add(
            "context",
            JsonObject().apply {
                addProperty("language", "english")
                addProperty("country_code", "US")
            },
        )
        add("data_request", JsonObject().apply { addProperty("include_reviews", true) })
    }.toString()

    /**
     * `{response: {store_items: [{appid, reviews: {summary_filtered: {review_count, percent_positive}}}]}}`.
     * Every id in [requested] gets an answer: one the response says nothing about, or an item without
     * reviews, is 0 / 0. Null when the body is not that shape (Steam redirected to its home page).
     */
    fun parseItems(body: String, requested: List<String>): Map<String, SteamReviewSummary>? = try {
        val response = JsonParser.parseString(body).asJsonObject.getAsJsonObject("response")
        val items = response?.getAsJsonArray("store_items")
        if (items == null) {
            null
        } else {
            val out = LinkedHashMap<String, SteamReviewSummary>()
            requested.forEach { out[it] = SteamReviewSummary(0, 0) }
            items.forEach { element ->
                val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val id = item.get("appid")?.takeIf { it.isJsonPrimitive }?.asLong?.toString() ?: return@forEach
                val summary = item.getAsJsonObject("reviews")?.getAsJsonObject("summary_filtered")
                val count = summary?.get("review_count")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                val percent = summary?.get("percent_positive")?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0
                val positive = (count * percent / 100.0).roundToLong().coerceIn(0L, count)
                out[id] = if (count > 0) SteamReviewSummary(positive, count - positive) else SteamReviewSummary(0, 0)
            }
            out
        }
    } catch (e: RuntimeException) {
        null
    }

    /** The summary of one app from the per-app endpoint, or null when Steam did not answer with one. */
    private fun fetchOne(appId: String, get: (HttpUrl) -> String?): SteamReviewSummary? = try {
        val url = (REVIEWS_URL + appId).toHttpUrl().newBuilder()
            .addQueryParameter("json", "1")
            .addQueryParameter("language", "all")
            .addQueryParameter("purchase_type", "all")
            .addQueryParameter("num_per_page", "0")
            .build()
        get(url)?.let(::parse)
    } catch (e: RuntimeException) {
        null
    }

    /** `{success: 1, query_summary: {total_positive, total_negative, ...}}`; null for anything else. */
    fun parse(body: String): SteamReviewSummary? = try {
        val root = JsonParser.parseString(body).asJsonObject
        if (root.get("success")?.asInt != 1) {
            null
        } else {
            val summary = root.getAsJsonObject("query_summary")
            SteamReviewSummary(
                positive = summary.get("total_positive")?.asLong ?: 0L,
                negative = summary.get("total_negative")?.asLong ?: 0L,
            )
        }
    } catch (e: RuntimeException) {
        // Not JSON (Steam redirected to its home page) or an unexpected shape.
        null
    }

    private fun httpGet(url: HttpUrl): String? = try {
        CatalogHttpClient.instance.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    } catch (e: IOException) {
        null
    }
}

/** A short, log-only form of a summary: the share positive, or "none" without reviews. */
private fun percentLabel(s: SteamReviewSummary): String {
    val total = s.positive + s.negative
    return if (total <= 0) "none" else "${s.positive * 100 / total}%"
}
