package com.xstreaming.library.detail

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.library.GfnAccessRules
import com.xstreaming.catalog.GfnTier
import com.xstreaming.catalog.GfnPlayType
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.R
import com.xstreaming.catalog.AgeRating
import com.xstreaming.catalog.MediaImage
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.TitleDetails
import com.xstreaming.catalog.TitleTrailer
import com.xstreaming.chart.PriceInfo
import com.xstreaming.chart.RatingInfo
import com.xstreaming.chart.StorePrice
import com.xstreaming.chart.StoreRating
import com.xstreaming.library.CatalogPreference
import com.xstreaming.library.Sale
import com.xstreaming.library.SaleProvider
import com.xstreaming.library.SaleRule
import java.text.DateFormat
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

/**
 * One slide of the hero / viewer. Only stills exist today; a trailer joins
 * as another case when video playback lands, and everything that shows the
 * slides already goes through this type.
 */
sealed interface MediaItem {
    /** Full-size picture (hero, viewer). */
    val url: String

    data class Image(override val url: String) : MediaItem
}

internal object DetailMedia {
    /** The slides for a title: its screenshots, or nothing (the screen then shows its static art). */
    fun items(screenshots: List<MediaImage>): List<MediaItem> =
        screenshots.filter { it.url.isNotBlank() }.map { MediaItem.Image(it.url) }
}

/** What the Play button does. */
internal sealed interface PlayTarget {
    object Xcloud : PlayTarget

    data class Gfn(val store: String, val gfnId: String) : PlayTarget

    /** No usable remembered choice: send the user to the provider list. */
    object ChooseProvider : PlayTarget

    companion object {
        /** The remembered [preference] when [available] (its provider still offers the title), else [ChooseProvider]. */
        fun resolve(preference: CatalogPreference?, available: Boolean): PlayTarget = when {
            preference == null || !available -> ChooseProvider
            preference == CatalogPreference.Xcloud -> Xcloud
            preference is CatalogPreference.Gfn -> Gfn(preference.store, preference.gfnId)
            else -> ChooseProvider
        }
    }
}

/** When the hero's muted trailer plays, and which of a title's trailers it plays. */
internal object TrailerAutoplay {
    /**
     * The URL to play: a progressive file first, then HLS (Steam, Microsoft), then DASH; the hero's
     * Media3 player handles all three.
     */
    fun pick(trailers: List<TitleTrailer>): String? =
        trailers.firstNotNullOfOrNull { it.mp4Url?.takeIf(String::isNotBlank) }
            ?: trailers.firstNotNullOfOrNull { it.hlsUrl?.takeIf(String::isNotBlank) }
            ?: trailers.firstNotNullOfOrNull { it.dashUrl?.takeIf(String::isNotBlank) }

    /** [mode]: "off" | "wifi" | "always" (anything else counts as the default, "wifi"). */
    fun allowed(mode: String, metered: Boolean): Boolean = when (mode) {
        "off" -> false
        "always" -> true
        else -> !metered
    }

    /**
     * Plays only while the screen is in use and in view, and the user has not taken over the hero. The
     * system's animation scale is deliberately not asked: a muted trailer is not an animation, and a
     * device with animations turned off (common with developer options) never played one.
     */
    fun shouldPlay(
        allowed: Boolean,
        hasTrailer: Boolean,
        resumed: Boolean,
        onScreen: Boolean,
        windowFocused: Boolean,
        userTouched: Boolean,
    ): Boolean = allowed && hasTrailer && resumed && onScreen && windowFocused && !userTouched
}

/** The screenshot slideshow's rules, kept out of the composables so they can be tested. */
internal object Slideshow {
    const val SLIDE_MS = 2_000

    /** The slide after [index], wrapping. */
    fun next(index: Int, count: Int): Int = if (count <= 0) 0 else (index + 1) % count

    fun clamp(index: Int, count: Int): Int = if (count <= 0) 0 else index.coerceIn(0, count - 1)

    /**
     * Whether the hero should advance by itself: more than one slide, on screen and resumed, the
     * user has not taken over, and the system has not turned animations off.
     */
    fun autoAdvance(count: Int, resumed: Boolean, onScreen: Boolean, userTouched: Boolean, animationsOn: Boolean): Boolean =
        count > 1 && resumed && onScreen && !userTouched && animationsOn

    /** How full story segment [segment] is while slide [index] is at [progress] (0..1). */
    fun segmentFill(segment: Int, index: Int, progress: Float): Float = when {
        segment < index -> 1f
        segment == index -> progress.coerceIn(0f, 1f)
        else -> 0f
    }
}

/** The price bar: the store price, its sale state and Game Pass. */
internal data class PriceBar(
    val free: Boolean,
    val current: String?,
    val original: String?,
    val discountPercent: Int?,
    val gamePass: Boolean,
) {
    val isEmpty: Boolean get() = !free && current == null && !gamePass

    companion object {
        /**
         * The service with the bigger sale ([SaleRule]: Xbox on a tie), else the Microsoft Store
         * price when there is one, else Steam's (formatted through [format], which takes minor
         * units). A title at full price on Xbox but discounted on Steam therefore shows Steam's
         * sale here, as it does on the list card. Game Pass adds its chip whatever the price is.
         */
        fun of(
            xbox: PriceInfo?,
            steam: SteamPriceInfo?,
            gamePass: Boolean,
            format: (amountMinor: Long, currency: String) -> String,
        ): PriceBar {
            val xboxPercent = if (xbox != null && StorePrice.isSaleForDisplay(xbox)) StorePrice.discountPercent(xbox) else 0
            val steamPercent = if (steam != null && steam.final > 0L && steam.discountPercent > 0) steam.discountPercent else 0
            val steamWins = steam != null &&
                SaleRule.best(listOf(Sale(xboxPercent, SaleProvider.XBOX), Sale(steamPercent, SaleProvider.GFN))).provider ==
                SaleProvider.GFN && steamPercent > 0
            if (xbox != null && !steamWins) {
                val sale = StorePrice.isSaleForDisplay(xbox)
                if (xbox.listPrice <= 0.0) {
                    return PriceBar(free = true, current = null, original = null, discountPercent = null, gamePass = gamePass)
                }
                return PriceBar(
                    free = false,
                    current = StorePrice.formatPrice(xbox.listPrice, xbox.currencyCode),
                    original = if (sale) StorePrice.formatPrice(xbox.msrp, xbox.currencyCode) else null,
                    discountPercent = if (sale) StorePrice.discountPercent(xbox) else null,
                    gamePass = gamePass,
                )
            }
            if (steam != null) {
                val sale = steam.discountPercent > 0
                if (steam.final <= 0L) {
                    return PriceBar(free = true, current = null, original = null, discountPercent = null, gamePass = gamePass)
                }
                return PriceBar(
                    free = false,
                    current = format(steam.final, steam.currencyCode),
                    original = if (sale) format(steam.initial, steam.currencyCode) else null,
                    discountPercent = if (sale) steam.discountPercent else null,
                    gamePass = gamePass,
                )
            }
            return PriceBar(free = false, current = null, original = null, discountPercent = null, gamePass = gamePass)
        }
    }
}

/**
 * A price under a provider row of the detail's "Play on" list: free, or a price with its sale
 * state. Same look as GeForce NOW's Steam price line.
 */
internal data class RowPrice(
    val free: Boolean,
    val current: String?,
    val original: String?,
    val discountPercent: Int?,
) {
    companion object {
        /**
         * The Microsoft Store price of the Xbox product for the Xbox Cloud row. Like GeForce NOW's
         * row, it is shown only while the account does not hold the title ([entitled]: owned or
         * included with Game Pass, where the row already says so), and nothing shows when the
         * store gave no price.
         */
        fun ofXbox(info: PriceInfo?, entitled: Boolean): RowPrice? {
            if (info == null || entitled) return null
            if (info.listPrice <= 0.0) return RowPrice(free = true, current = null, original = null, discountPercent = null)
            val sale = StorePrice.isSaleForDisplay(info)
            return RowPrice(
                free = false,
                current = StorePrice.formatPrice(info.listPrice, info.currencyCode),
                original = if (sale) StorePrice.formatPrice(info.msrp, info.currencyCode) else null,
                discountPercent = if (sale) StorePrice.discountPercent(info) else null,
            )
        }
    }
}

/** A rating chip's text and tone. */
internal data class RatingChip(val kind: Kind, val text: String, val tone: Tone = Tone.Neutral) {
    enum class Kind { Xbox, Steam, Age }

    enum class Tone { Positive, Mixed, Negative, Neutral }
}

internal object DetailRatings {
    /** 1.2K, 3.4M; plain below a thousand. */
    fun compactCount(count: Long): String = when {
        count >= 999_950 -> trimmed(count / 1_000_000.0) + "M"
        count >= 1_000 -> trimmed(count / 1_000.0) + "K"
        else -> count.toString()
    }

    private fun trimmed(value: Double): String {
        val tenths = Math.round(value * 10) / 10.0
        return if (tenths == Math.floor(tenths)) tenths.toLong().toString() else tenths.toString()
    }

    fun xbox(rating: RatingInfo?): RatingChip? {
        rating ?: return null
        if (rating.average <= 0.0) return null
        val average = String.format(Locale.US, "%.1f", rating.average)
        val count = rating.count.takeIf { it > 0 }?.let { " (${compactCount(it)})" }.orEmpty()
        return RatingChip(RatingChip.Kind.Xbox, "★ $average$count")
    }

    fun steam(rating: StoreRating?): RatingChip? = when (rating) {
        null -> null
        is StoreRating.Stars -> xbox(RatingInfo(rating.average, rating.count ?: 0))
            ?.copy(kind = RatingChip.Kind.Steam)
        is StoreRating.Review -> listOfNotNull(rating.label.takeIf { it.isNotBlank() }, rating.percent?.let { "$it%" })
            .joinToString(" ").takeIf { it.isNotEmpty() }?.let { text -> RatingChip(
            RatingChip.Kind.Steam,
            text,
            when (rating.sentiment) {
                StoreRating.Sentiment.POSITIVE -> RatingChip.Tone.Positive
                StoreRating.Sentiment.MIXED -> RatingChip.Tone.Mixed
                StoreRating.Sentiment.NEGATIVE -> RatingChip.Tone.Negative
            },
        ) }
    }

    fun age(age: AgeRating?): RatingChip? =
        age?.takeIf { it.level.isNotBlank() }?.let {
            RatingChip(RatingChip.Kind.Age, listOf(it.system, it.level).filter(String::isNotBlank).joinToString(" "))
        }

    fun chips(xbox: RatingInfo?, steam: StoreRating?, age: AgeRating?): List<RatingChip> =
        listOfNotNull(xbox(xbox), steam(steam), age(age))
}

/** The texts of the facts block, from the merged details with the xCloud catalog text as a fallback. */
internal data class DetailTexts(
    val description: String?,
    val developer: String?,
    val publisher: String?,
    val releaseDate: String?,
) {
    val hasInfo: Boolean get() = developer != null || publisher != null || releaseDate != null

    companion object {
        fun of(
            details: TitleDetails?,
            rawDescription: String?,
            rawDeveloper: String?,
            rawPublisher: String?,
        ): DetailTexts {
            fun clean(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() }
            return DetailTexts(
                description = clean(details?.description) ?: clean(details?.tagline) ?: clean(rawDescription),
                developer = clean(details?.developer) ?: clean(rawDeveloper),
                publisher = clean(details?.publisher) ?: clean(rawPublisher),
                releaseDate = clean(details?.releaseDate),
            )
        }
    }
}

internal object DetailDates {
    /** yyyy-MM-dd (or a full ISO timestamp) in the device's long date style; the input when it cannot be read. */
    fun format(iso: String, locale: Locale = Locale.getDefault()): String {
        val day = iso.trim().take(10)
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
            DateFormat.getDateInstance(DateFormat.LONG, locale).format(parser.parse(day)!!)
        } catch (e: ParseException) {
            iso
        }
    }
}

/** Feature chips: canonical capability ids to their labels. */
internal object DetailFeatures {
    private val LABELS = mapOf(
        "single" to R.string.detail_feat_single,
        "multi" to R.string.detail_feat_multi,
        "coop" to R.string.detail_feat_coop,
        "crossplat" to R.string.detail_feat_crossplat,
        "optimized" to R.string.detail_feat_optimized,
        "4k" to R.string.detail_feat_4k,
        "hdr" to R.string.detail_feat_hdr,
        "dolbyvision" to R.string.detail_feat_dolbyvision,
        "atmos" to R.string.detail_feat_atmos,
        "dtsx" to R.string.detail_feat_dtsx,
        "spatial" to R.string.detail_feat_spatial,
        "achievements" to R.string.detail_feat_achievements,
        "cloudsaves" to R.string.detail_feat_cloudsaves,
    )

    fun labelRes(id: String): Int? = LABELS[id]

    /** Ids this build can label, in the given order, without repeats. */
    fun known(ids: List<String>): List<String> = ids.filter { it in LABELS }.distinct()
}

/** Hero swipe and viewer index arithmetic. */
internal object DetailViewer {
    /** The slide [delta] pages from [index], wrapping at both ends. */
    fun step(index: Int, delta: Int, count: Int): Int =
        if (count <= 0) 0 else ((index + delta) % count + count) % count

    /** Whether a horizontal drag of [dx] px is a page swipe (and not a tap with a wobble). */
    fun isSwipe(dx: Float, thresholdPx: Float): Boolean = abs(dx) >= thresholdPx
}

/**
 * What the detail says about the GeForce NOW side: how it starts ([playType]), the plan it needs
 * ([tier]) and, when the account's plan is known and too low, the tier it lacks ([missing]).
 * Informational only: it never disables Play, because the plan the app read could be wrong.
 */
internal data class GfnAccessInfo(
    val playType: GfnPlayType?,
    val tier: GfnTier?,
    val missing: GfnTier?,
    val plan: GfnPlan,
) {
    companion object {
        /** Null when the title is not on GeForce NOW or the catalog said neither how it starts nor a paid tier. */
        fun of(title: CatalogTitle, plan: GfnPlan): GfnAccessInfo? {
            val gfn = title.gfn ?: return null
            val playType = gfn.playType
            val tier = gfn.minTier
            if (playType == null && tier?.premium != true) return null
            return GfnAccessInfo(playType, tier, GfnAccessRules.missingTier(title, plan), plan)
        }
    }
}
