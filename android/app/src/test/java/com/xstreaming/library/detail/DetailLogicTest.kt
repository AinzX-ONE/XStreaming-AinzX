package com.xstreaming.library.detail

import com.xstreaming.catalog.AgeRating
import com.xstreaming.catalog.MediaImage
import com.xstreaming.catalog.MediaSource
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.TitleDetails
import com.xstreaming.catalog.TitleTrailer
import com.xstreaming.chart.PriceInfo
import com.xstreaming.chart.RatingInfo
import com.xstreaming.chart.StoreRating
import com.xstreaming.library.CatalogPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DetailLogicTest {
    // ---- Play target ----

    @Test fun playTargetFollowsTheRememberedChoiceWhenItIsStillOffered() {
        assertEquals(PlayTarget.Xcloud, PlayTarget.resolve(CatalogPreference.Xcloud, available = true))
        assertEquals(
            PlayTarget.Gfn("Steam", "app-1"),
            PlayTarget.resolve(CatalogPreference.Gfn("Steam", "app-1"), available = true),
        )
    }

    @Test fun playTargetLeadsToTheProvidersWithoutAUsableChoice() {
        assertEquals(PlayTarget.ChooseProvider, PlayTarget.resolve(null, available = false))
        assertEquals(PlayTarget.ChooseProvider, PlayTarget.resolve(null, available = true))
        assertEquals(PlayTarget.ChooseProvider, PlayTarget.resolve(CatalogPreference.Xcloud, available = false))
    }

    // ---- Provider row price ----

    @Test fun xcloudRowShowsTheStorePriceWhileTheTitleIsNotHeld() {
        val price = RowPrice.ofXbox(PriceInfo(3000.0, 3000.0, "JPY", onSale = false), entitled = false)
        assertEquals(RowPrice(free = false, current = "¥3,000", original = null, discountPercent = null), price)
    }

    @Test fun xcloudRowShowsTheSaleWithItsOriginalPriceAndDiscount() {
        val price = RowPrice.ofXbox(PriceInfo(1500.0, 3000.0, "JPY", onSale = true), entitled = false)
        assertEquals(RowPrice(free = false, current = "¥1,500", original = "¥3,000", discountPercent = 50), price)
    }

    @Test fun xcloudRowSaysFreeForAFreeGame() {
        val price = RowPrice.ofXbox(PriceInfo(0.0, 0.0, "JPY", onSale = false), entitled = false)
        assertEquals(RowPrice(free = true, current = null, original = null, discountPercent = null), price)
    }

    @Test fun xcloudRowShowsNoPriceWhenHeldOrUnpriced() {
        assertNull(RowPrice.ofXbox(PriceInfo(3000.0, 3000.0, "JPY", onSale = false), entitled = true))
        assertNull(RowPrice.ofXbox(null, entitled = false))
    }

    // ---- Slideshow ----

    @Test fun slidesWrapAround() {
        assertEquals(1, Slideshow.next(0, 3))
        assertEquals(0, Slideshow.next(2, 3))
        assertEquals(0, Slideshow.next(0, 0))
        assertEquals(2, DetailViewer.step(0, -1, 3))
        assertEquals(0, DetailViewer.step(2, 1, 3))
        assertEquals(1, DetailViewer.step(0, 4, 3))
    }

    @Test fun indexIsClampedIntoTheSlides() {
        assertEquals(0, Slideshow.clamp(5, 0))
        assertEquals(2, Slideshow.clamp(5, 3))
        assertEquals(0, Slideshow.clamp(-1, 3))
    }

    @Test fun autoAdvanceNeedsEveryConditionAndMoreThanOneSlide() {
        assertTrue(Slideshow.autoAdvance(3, resumed = true, onScreen = true, userTouched = false, animationsOn = true))
        assertFalse(Slideshow.autoAdvance(1, resumed = true, onScreen = true, userTouched = false, animationsOn = true))
        assertFalse(Slideshow.autoAdvance(3, resumed = false, onScreen = true, userTouched = false, animationsOn = true))
        assertFalse(Slideshow.autoAdvance(3, resumed = true, onScreen = false, userTouched = false, animationsOn = true))
        assertFalse(Slideshow.autoAdvance(3, resumed = true, onScreen = true, userTouched = true, animationsOn = true))
        assertFalse(Slideshow.autoAdvance(3, resumed = true, onScreen = true, userTouched = false, animationsOn = false))
    }

    @Test fun storySegmentsFillUpToTheCurrentSlide() {
        assertEquals(1f, Slideshow.segmentFill(0, 2, 0.3f), 0f)
        assertEquals(0.3f, Slideshow.segmentFill(2, 2, 0.3f), 0f)
        assertEquals(0f, Slideshow.segmentFill(3, 2, 0.3f), 0f)
        assertEquals(1f, Slideshow.segmentFill(2, 2, 7f), 0f)
    }

    @Test fun swipesNeedAFewPixelsOfTravel() {
        assertTrue(DetailViewer.isSwipe(-60f, 48f))
        assertFalse(DetailViewer.isSwipe(10f, 48f))
    }

    // ---- Media ----

    @Test fun mediaSkipsBlankUrls() {
        val items = DetailMedia.items(
            listOf(
                MediaImage("https://a/1.jpg", "https://a/1-small.jpg", MediaSource.MS_STORE),
                MediaImage("", null, MediaSource.GFN),
                MediaImage("https://a/2.jpg", null, MediaSource.STEAM),
            ),
        )
        assertEquals(2, items.size)
        assertEquals("https://a/1.jpg", items[0].url)
        assertEquals("https://a/2.jpg", items[1].url)
    }

    // ---- Price bar ----

    private fun format(minor: Long, currency: String) = "$currency ${minor / 100}"

    @Test fun priceBarShowsTheXboxSaleWithOriginalAndPercent() {
        val bar = PriceBar.of(
            PriceInfo(listPrice = 15.0, msrp = 20.0, currencyCode = "USD", onSale = true),
            steam = null,
            gamePass = true,
            format = ::format,
        )
        assertEquals("$15.00", bar.current)
        assertEquals("$20.00", bar.original)
        assertEquals(25, bar.discountPercent)
        assertTrue(bar.gamePass)
        assertFalse(bar.isEmpty)
    }

    @Test fun priceBarWithoutASaleHasNoOriginal() {
        val bar = PriceBar.of(PriceInfo(30.0, 30.0, "USD", onSale = false), null, gamePass = false, format = ::format)
        assertEquals("$30.00", bar.current)
        assertNull(bar.original)
        assertNull(bar.discountPercent)
    }

    @Test fun priceBarFallsBackToSteamAndFormatsMinorUnits() {
        val bar = PriceBar.of(null, SteamPriceInfo("USD", initial = 2000, final = 1000, discountPercent = 50), false, ::format)
        assertEquals("USD 10", bar.current)
        assertEquals("USD 20", bar.original)
        assertEquals(50, bar.discountPercent)
    }

    @Test fun priceBarShowsSteamsSaleWhenXboxIsFullPrice() {
        val bar = PriceBar.of(
            PriceInfo(listPrice = 30.0, msrp = 30.0, currencyCode = "USD", onSale = false),
            SteamPriceInfo("USD", initial = 3000, final = 2400, discountPercent = 20),
            gamePass = false,
            format = ::format,
        )
        assertEquals("USD 24", bar.current)
        assertEquals("USD 30", bar.original)
        assertEquals(20, bar.discountPercent)
    }

    @Test fun priceBarKeepsXboxWhenItsSaleIsAsBigOrBigger() {
        val xbox = PriceInfo(listPrice = 15.0, msrp = 20.0, currencyCode = "USD", onSale = true)
        val tie = PriceBar.of(xbox, SteamPriceInfo("USD", 2000, 1500, 25), false, ::format)
        assertEquals("$15.00", tie.current)
        val xboxBigger = PriceBar.of(xbox, SteamPriceInfo("USD", 2000, 1800, 10), false, ::format)
        assertEquals(25, xboxBigger.discountPercent)
        // Steam at full price never replaces the Xbox price.
        val steamFull = PriceBar.of(PriceInfo(30.0, 30.0, "USD", false), SteamPriceInfo("USD", 2500, 2500, 0), false, ::format)
        assertEquals("$30.00", steamFull.current)
    }

    @Test fun freeTitlesAreMarkedFreeNotZero() {
        assertTrue(PriceBar.of(PriceInfo(0.0, 0.0, "USD", false), null, false, ::format).free)
        assertTrue(PriceBar.of(null, SteamPriceInfo("USD", 0, 0, 0), false, ::format).free)
    }

    @Test fun priceBarIsEmptyWithNothingKnown() {
        assertTrue(PriceBar.of(null, null, gamePass = false, format = ::format).isEmpty)
        // Game Pass alone is still worth showing.
        assertFalse(PriceBar.of(null, null, gamePass = true, format = ::format).isEmpty)
    }

    // ---- Ratings ----

    @Test fun xboxStarsReadAsAverageAndCompactCount() {
        assertEquals("★ 4.3 (12.3K)", DetailRatings.xbox(RatingInfo(4.26, 12_300))?.text)
        assertEquals("★ 3.0", DetailRatings.xbox(RatingInfo(3.0, 0))?.text)
        assertNull(DetailRatings.xbox(RatingInfo(0.0, 5)))
        assertNull(DetailRatings.xbox(null))
    }

    @Test fun compactCountsRoundToOneDecimal() {
        assertEquals("999", DetailRatings.compactCount(999))
        assertEquals("1K", DetailRatings.compactCount(1_000))
        assertEquals("1.5K", DetailRatings.compactCount(1_540))
        assertEquals("2.3M", DetailRatings.compactCount(2_300_000))
    }

    @Test fun steamVerdictKeepsItsToneAndPercent() {
        val chip = DetailRatings.steam(StoreRating.Review("Very Positive", StoreRating.Sentiment.POSITIVE, 92, 1000))!!
        assertEquals("Very Positive 92%", chip.text)
        assertEquals(RatingChip.Tone.Positive, chip.tone)
        val mixed = DetailRatings.steam(StoreRating.Review("Mixed", StoreRating.Sentiment.MIXED))!!
        assertEquals(RatingChip.Tone.Mixed, mixed.tone)
        assertEquals("Mixed", mixed.text)
    }

    @Test fun ageRatingChipNeedsALevel() {
        assertEquals("PEGI 18", DetailRatings.age(AgeRating("PEGI", "18"))?.text)
        assertNull(DetailRatings.age(AgeRating("PEGI", " ")))
        assertNull(DetailRatings.age(null))
    }

    @Test fun chipsKeepXboxSteamAgeOrderAndSkipMissingOnes() {
        val chips = DetailRatings.chips(RatingInfo(4.0, 10), null, AgeRating("ESRB", "T"))
        assertEquals(listOf(RatingChip.Kind.Xbox, RatingChip.Kind.Age), chips.map { it.kind })
    }

    // ---- Texts ----

    @Test fun textsPreferTheStoreDetailsOverTheCatalogText() {
        val details = TitleDetails(description = " Long text ", tagline = "Short", developer = "Dev", releaseDate = "2020-01-02")
        val texts = DetailTexts.of(details, rawDescription = "raw", rawDeveloper = "rawDev", rawPublisher = "rawPub")
        assertEquals("Long text", texts.description)
        assertEquals("Dev", texts.developer)
        assertEquals("rawPub", texts.publisher)
        assertEquals("2020-01-02", texts.releaseDate)
        assertTrue(texts.hasInfo)
    }

    @Test fun textsFallBackToTheTaglineThenTheCatalogText() {
        assertEquals("Short", DetailTexts.of(TitleDetails(tagline = "Short"), "raw", null, null).description)
        assertEquals("raw", DetailTexts.of(null, " raw ", null, null).description)
        assertNull(DetailTexts.of(null, "  ", null, null).description)
        assertFalse(DetailTexts.of(null, null, null, null).hasInfo)
    }

    @Test fun releaseDatesUseTheDeviceStyleAndSurviveGarbage() {
        assertEquals("May 4, 2021", DetailDates.format("2021-05-04T00:00:00Z", Locale.US))
        assertEquals("not a date", DetailDates.format("not a date", Locale.US))
    }

    // ---- Features ----

    @Test fun onlyKnownFeaturesAreShownOnceEach() {
        assertEquals(listOf("single", "4k"), DetailFeatures.known(listOf("single", "mystery", "4k", "single")))
        assertTrue(DetailFeatures.labelRes("hdr") != null)
        assertNull(DetailFeatures.labelRes("mystery"))
    }

    @Test fun everyCanonicalCapabilityHasALabel() {
        val canonical = listOf(
            "single", "multi", "coop", "crossplat", "optimized", "4k", "hdr",
            "dolbyvision", "atmos", "dtsx", "spatial", "achievements", "cloudsaves",
        )
        canonical.forEach { assertTrue("$it has no label", DetailFeatures.labelRes(it) != null) }
    }

    // ---- TV helpers ----

    @Test fun focusTraceDropsRepeatsWithinTheWindowButNotChanges() {
        val lines = mutableListOf<String>()
        var time = 0L
        val trace = FocusTrace(sink = { lines += it }, now = { time })
        trace.hit("play")
        trace.hit("play")
        time = 100
        trace.hit("save")
        time = 200
        trace.hit("play")
        time = 5_000
        trace.hit("play")
        assertEquals(listOf("play", "save", "play", "play"), lines)
    }

    @Test fun openGuardBlocksOnlyForItsWindow() {
        var time = 1_000L
        val guard = OpenGuard(openedAt = 1_000, windowMs = 600, now = { time })
        assertTrue(guard.blocking())
        time = 1_599
        assertTrue(guard.blocking())
        time = 1_600
        assertFalse(guard.blocking())
    }

    // ---- Trailer autoplay ----

    @Test fun trailerPrefersAProgressiveFileThenHlsThenDash() {
        val hls = TitleTrailer(hlsUrl = "https://x/a.m3u8", source = MediaSource.STEAM)
        val mp4 = TitleTrailer(mp4Url = "https://x/a.mp4", source = MediaSource.MS_STORE)
        val dash = TitleTrailer(dashUrl = "https://x/a.mpd", source = MediaSource.STEAM)
        assertEquals("https://x/a.mp4", TrailerAutoplay.pick(listOf(hls, mp4)))
        assertEquals("https://x/a.m3u8", TrailerAutoplay.pick(listOf(dash, hls)))
        assertEquals("https://x/a.mpd", TrailerAutoplay.pick(listOf(dash)))
        assertNull(TrailerAutoplay.pick(listOf(TitleTrailer(source = MediaSource.STEAM))))
        assertNull(TrailerAutoplay.pick(emptyList()))
    }

    @Test fun trailerModeFollowsTheMeteredConnection() {
        assertFalse(TrailerAutoplay.allowed("off", metered = false))
        assertTrue(TrailerAutoplay.allowed("always", metered = true))
        assertTrue(TrailerAutoplay.allowed("wifi", metered = false))
        assertFalse(TrailerAutoplay.allowed("wifi", metered = true))
        assertFalse(TrailerAutoplay.allowed("garbage", metered = true))
    }

    @Test fun trailerPlaysOnlyWhileTheScreenIsInUse() {
        fun play(
            resumed: Boolean = true,
            onScreen: Boolean = true,
            focused: Boolean = true,
            touched: Boolean = false,
        ) = TrailerAutoplay.shouldPlay(true, true, resumed, onScreen, focused, touched)
        assertTrue(play())
        assertFalse(play(resumed = false))
        assertFalse(play(onScreen = false))
        assertFalse(play(focused = false))
        assertFalse(play(touched = true))
    }
}
