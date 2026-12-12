package com.xstreaming.catalog

import java.text.Collator

/**
 * Port of entities/catalog-title/model/unifiedCatalog.ts's buildUnifiedCatalog:
 * merges xCloud's hydrated title list and GFN's (catalog + owned) game list
 * into one grid's worth of [CatalogTitle]s, grouped by [normalizeTitle].
 *
 * [xboxActive] false (the Game Pass membership lapsed) makes a title's Xbox
 * side read as not owned, except a game bought outside Game Pass (xCloud's
 * ad-supported program), and drops ownership of GFN listings that exist only
 * through Game Pass. Unknown counts as active, as in the JS version.
 */
fun buildUnifiedCatalog(
    xcloudItems: List<Map<String, Any?>>,
    gfnGames: List<GfnGame>,
    xboxActive: Boolean = true,
    collator: Collator = Collator.getInstance(),
): List<CatalogTitle> {
    val byKey = LinkedHashMap<String, Draft>()

    for (item in xcloudItems) {
        val title = (item["ProductTitle"] as? String)?.trim()
        if (title.isNullOrEmpty()) continue
        val key = normalizeTitle(title)
        val draft = byKey.getOrPut(key) { Draft(key, title, xcloudGenres(item)) }
        if (draft.imageUrl == null) draft.imageUrl = xcloudImageUrl(item)
        if (draft.genres.isEmpty()) draft.genres = xcloudGenres(item)
        draft.xcloudItem = item
        draft.xcloud = XcloudEntry(
            productId = stringOf(item["productId"]) ?: "",
            streamingId = stringOf(item["titleId"]) ?: stringOf(item["XCloudTitleId"]),
            hasEntitlement = xcloudEntitled(item, xboxActive),
            playableWithAds = playableWithAds(item),
            raw = item,
        )
    }

    for (game in gfnGames) {
        val title = game.title.trim()
        if (title.isEmpty()) continue
        val key = normalizeTitle(title)
        val draft = byKey.getOrPut(key) { Draft(key, title, game.genres) }
        if (draft.imageUrl == null) draft.imageUrl = game.imageUrl
        if (draft.genres.isEmpty() && game.genres.isNotEmpty()) draft.genres = game.genres
        // GFN labels an Xbox listing XBOX_GAME_PASS even for a game that was
        // bought; xCloud's own list knowing it was bought keeps it owned.
        val boughtOnXbox = draft.xcloudItem?.let(::playableWithAds) == true
        val lapsedGamePassOnly = !xboxActive &&
            game.owned == true &&
            game.subscription == GAME_PASS_SUBSCRIPTION &&
            !boughtOnXbox
        draft.variants.add(game.toVariant(owned = if (lapsedGamePassOnly) false else game.owned == true))
    }

    return byKey.values
        .map { it.build() }
        .sortedWith { a, b -> collator.compare(a.title, b.title) }
}

/**
 * Single-service builders for screens that match one raw entry back to a
 * title (the Store/chart screen), same field construction as above.
 */
fun buildXcloudCatalogTitle(item: Map<String, Any?>): CatalogTitle? =
    buildUnifiedCatalog(listOf(item), emptyList()).firstOrNull()

fun buildGfnCatalogTitle(game: GfnGame): CatalogTitle? =
    buildUnifiedCatalog(emptyList(), listOf(game)).firstOrNull()

/** xCloud's program for playing a bought game without Game Pass, with ads. */
private const val AD_SUPPORTED_PROGRAM = "FERDINAND"
private const val GAME_PASS_SUBSCRIPTION = "XBOX_GAME_PASS"

private class Draft(val key: String, val title: String, var genres: List<String>) {
    var imageUrl: String? = null
    var xcloudItem: Map<String, Any?>? = null
    var xcloud: XcloudEntry? = null
    val variants = mutableListOf<GfnVariant>()

    fun build() = CatalogTitle(
        key = key,
        title = title,
        imageUrl = imageUrl,
        genres = genres,
        xcloud = xcloud,
        gfn = if (variants.isEmpty()) null else GfnEntry(variants.toList()),
    )
}

private fun GfnGame.toVariant(owned: Boolean) = GfnVariant(
    appId = id,
    store = store,
    title = title,
    owned = owned,
    steamAppId = steamAppId,
    subscription = subscription,
    gfnAppId = appId,
    imageUrl = imageUrl,
    publisher = publisher,
    playType = playType,
    minTier = minTier,
)

private fun details(item: Map<String, Any?>): Map<*, *>? = item["details"] as? Map<*, *>

private fun playableWithAds(item: Map<String, Any?>): Boolean =
    (details(item)?.get("userPrograms") as? List<*>)?.contains(AD_SUPPORTED_PROGRAM) == true

private fun xcloudEntitled(item: Map<String, Any?>, xboxActive: Boolean): Boolean =
    details(item)?.get("hasEntitlement") == true && (xboxActive || playableWithAds(item))

private fun xcloudImageUrl(item: Map<String, Any?>): String? {
    // JS: item?.Image_Tile?.URL ?? item?.Image_Poster?.URL, then truthiness.
    val url = (item["Image_Tile"] as? Map<*, *>)?.get("URL")
        ?: (item["Image_Poster"] as? Map<*, *>)?.get("URL")
    return (url as? String)?.takeIf { it.isNotEmpty() }?.let { "https:$it" }
}

private fun xcloudGenres(item: Map<String, Any?>): List<String> {
    // JS: LocalizedCategories ?? Categories, kept only when it is an array.
    val genres = item["LocalizedCategories"] ?: item["Categories"]
    return (genres as? List<*>)?.filterIsInstance<String>() ?: emptyList()
}

/** JS truthiness for an id field: non-empty string or non-zero number. */
private fun stringOf(value: Any?): String? = when (value) {
    is String -> value.takeIf { it.isNotEmpty() }
    is Number -> {
        val d = value.toDouble()
        when {
            d == 0.0 || d.isNaN() -> null
            d == Math.floor(d) && !d.isInfinite() -> d.toLong().toString()
            else -> d.toString()
        }
    }
    else -> null
}
