package com.xstreaming.library

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.app.AppContainer
import com.xstreaming.auth.GfnAccountState
import com.xstreaming.catalog.CatalogState
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnVariant
import com.xstreaming.catalog.SteamPriceClient
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.catalog.TitleRefs
import com.xstreaming.catalog.isOwned
import com.xstreaming.chart.StorePrice
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.rememberIsTelevision
import com.xstreaming.core.ui.requestFocusSafely
import com.xstreaming.library.detail.DetailActions
import com.xstreaming.library.detail.DetailMedia
import com.xstreaming.library.detail.DetailModel
import com.xstreaming.library.detail.DetailPhone
import com.xstreaming.library.detail.DetailRatings
import com.xstreaming.library.detail.DetailTexts
import com.xstreaming.library.detail.DetailTv
import com.xstreaming.library.detail.FocusTrace
import com.xstreaming.library.detail.GfnAccessInfo
import com.xstreaming.library.detail.OpenGuard
import com.xstreaming.library.detail.PlayTarget
import com.xstreaming.library.detail.PriceBar
import com.xstreaming.library.detail.ProviderActions
import com.xstreaming.library.detail.ProviderModel
import com.xstreaming.library.detail.ScreenshotViewer
import com.xstreaming.library.detail.TrailerAutoplay
import com.xstreaming.library.detail.TvFocusMap
import com.xstreaming.library.detail.formatMinor
import com.xstreaming.library.detail.isActiveNetworkMetered
import com.xstreaming.library.detail.rememberTitleDetails
import com.xstreaming.library.detail.rememberXboxRating
import com.xstreaming.library.detail.swallowConfirmWhile
import com.xstreaming.platform.PlatformModule
import com.xstreaming.platform.launch.TitleLaunch
import com.xstreaming.platform.launch.TitleShortcuts
import com.xstreaming.settings.SavedXboxProfile
import com.xstreaming.settings.XboxProfileManager
import com.xstreaming.settings.getSettings
import com.xstreaming.settings.getXboxAccountStatus
import com.xstreaming.settings.ui.GfnSignInDialog
import com.xstreaming.stream.StreamRequest
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The title detail screen: a screenshot slideshow, what the stores say about the game (price,
 * ratings, description, features, facts) and, at the bottom, the "Play on" list (Xbox Cloud Gaming,
 * GeForce NOW per store) whose rows launch the stream and remember the choice. Play starts the
 * remembered choice, or leads to that list. A wishlisted title outside every catalog shows the
 * stores it can be bought from instead.
 *
 * This file wires state and actions; the layouts are in [com.xstreaming.library.detail].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TitleDetailScreen(
    container: AppContainer,
    titleKey: String,
    onPlay: (StreamRequest) -> Unit,
    onBack: () -> Unit,
) {
    val library = remember(container) { LibraryModule.get(container) }
    val store = library.store
    val context = LocalContext.current
    val isTv = rememberIsTelevision()
    val scope = rememberCoroutineScope()

    LaunchedEffect(library) { library.refreshOnce() }

    val catalogState by container.catalog.state.collectAsState()
    val revision by library.revision.collectAsState()
    val gfnAccount by container.auth.gfn.collectAsState()
    val gfnPlan by library.gfnPlan.plan.collectAsState()
    LaunchedEffect(gfnAccount) { library.gfnPlan.load(gfnAccount is GfnAccountState.SignedIn) }
    val extras by library.extras.state.collectAsState()

    val catalogTitle: CatalogTitle? = remember(catalogState, titleKey) { container.catalog.find(titleKey) }
    val wishlistEntry = remember(revision, titleKey) { store.wishlist().firstOrNull { it.key == titleKey } }
    val title = catalogTitle ?: wishlistEntry?.let { LibraryList.wishlistStub(it).title }

    if (title == null) {
        Column(Modifier.fillMaxSize().background(Palette.bg)) {
            RoundIconButton(
                Icons.Filled.ArrowBack,
                stringResource(R.string.library_close),
                onBack,
                Modifier.padding(16.dp),
            )
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (catalogState is CatalogState.Loading) {
                    CircularProgressIndicator(color = Palette.accent)
                } else {
                    Text(stringResource(R.string.library_no_results), color = Palette.textSoft)
                }
            }
        }
        return
    }

    val owned = title.isOwned
    val isFavorite = remember(revision, titleKey) { store.isFavorite(titleKey) }
    val isWishlisted = wishlistEntry != null
    val preference = remember(revision, titleKey) { store.preference(titleKey) }
    val storeOnly = catalogTitle == null || (title.xcloud == null && title.gfn == null)
    val refs = wishlistEntry?.refs

    // Steam prices for every GFN store variant on Steam (and the wishlist's own Steam ref).
    val steamIds = remember(title, refs) {
        (title.gfn?.variants.orEmpty().mapNotNull { it.steamAppId } + listOfNotNull(refs?.steam))
            .filter { it.isNotEmpty() }
            .distinct()
    }
    var steamPrices by remember(steamIds) { mutableStateOf<Map<String, SteamPriceInfo>>(emptyMap()) }
    LaunchedEffect(steamIds) {
        if (steamIds.isEmpty()) return@LaunchedEffect
        val cc = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
        steamPrices = SteamPriceClient.fetchPrices(steamIds, cc)
        // The list shows these too, instead of a cache up to a day old.
        library.extras.mergeSteamPrices(steamPrices)
    }

    // A GFN launch waiting on the sign-in dialog.
    var pendingGfn by remember { mutableStateOf<CatalogPreference.Gfn?>(null) }
    // Quick Xbox profile picker when multiple Xbox accounts are saved.
    var showXboxProfilePicker by remember { mutableStateOf(false) }
    var savedXboxProfiles by remember { mutableStateOf<List<SavedXboxProfile>>(emptyList()) }
    var activeXboxProfileId by remember { mutableStateOf<String?>(null) }

    var gfnExpanded by rememberSaveable { mutableStateOf(false) }
    var descriptionExpanded by rememberSaveable { mutableStateOf(false) }
    var heroIndex by rememberSaveable { mutableStateOf(0) }
    var userTouched by rememberSaveable { mutableStateOf(false) }
    var viewerAt by remember { mutableStateOf<Int?>(null) }

    fun play(choice: CatalogPreference) {
        val playable = catalogTitle ?: return
        library.launch(playable, choice)?.let(onPlay)
    }

    fun playXcloudWithProfileChoice() {
        runCatching { getXboxAccountStatus(context) }
        val profiles = runCatching { XboxProfileManager.getSavedProfiles(context) }.getOrDefault(emptyList())
        if (profiles.size > 1) {
            savedXboxProfiles = profiles
            activeXboxProfileId = runCatching { XboxProfileManager.getActiveProfileId(context) }.getOrNull()
            showXboxProfilePicker = true
        } else {
            play(CatalogPreference.Xcloud)
        }
    }

    fun playGfn(variant: GfnVariant) {
        val choice = CatalogPreference.Gfn(store = variant.store, gfnId = variant.appId)
        if (gfnAccount !is GfnAccountState.SignedIn) {
            pendingGfn = choice
            return
        }
        play(choice)
    }

    fun toggleSave() {
        if (owned) {
            store.setFavorite(titleKey, !isFavorite)
        } else if (isWishlisted) {
            store.removeFromWishlist(titleKey)
        } else {
            store.addToWishlist(WishlistLogic.entryFor(title, System.currentTimeMillis()))
        }
        library.changed()
    }

    val shortcutsSupported = remember(isTv) { !isTv && PlatformModule.get(container).shortcuts.isSupported() }
    val shortcutTexts = ShortcutTexts(
        requested = stringResource(R.string.library_shortcut_requested),
        unavailable = stringResource(R.string.library_shortcut_unavailable),
        failed = stringResource(R.string.library_shortcut_failed),
    )
    fun addShortcut(launch: TitleLaunch?) {
        scope.launch {
            val result = launch?.let { PlatformModule.get(container).shortcuts.requestPin(it) }
                ?: TitleShortcuts.Result.MissingId
            val message = when (result) {
                is TitleShortcuts.Result.Requested -> shortcutTexts.requested
                TitleShortcuts.Result.Unsupported -> shortcutTexts.unavailable
                TitleShortcuts.Result.MissingId -> shortcutTexts.failed
                is TitleShortcuts.Result.Failed ->
                    listOfNotNull(shortcutTexts.failed, result.message).joinToString(": ")
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    val linkFailed = stringResource(R.string.library_store_link_failed)
    fun openUrl(url: String) = openExternal(context, url, linkFailed)

    // What the stores say about it.
    val raw = title.xcloud?.raw.orEmpty()
    val xboxProductId = title.xcloud?.productId?.takeIf { it.isNotEmpty() } ?: refs?.xbox?.takeIf { it.isNotEmpty() }
    val steamAppId = title.gfn?.variants?.firstNotNullOfOrNull { it.steamAppId?.takeIf(String::isNotEmpty) }
        ?: refs?.steam?.takeIf { it.isNotEmpty() }
    val details by rememberTitleDetails(container, title, TitleRefs(refs?.xbox, refs?.steam))
    val xboxRating by rememberXboxRating(container, xboxProductId)
    val texts = remember(details, raw) {
        DetailTexts.of(
            details = details,
            rawDescription = rawText(raw, "ProductDescription", "ShortDescription", "Description"),
            rawDeveloper = rawText(raw, "DeveloperName", "developerName"),
            rawPublisher = rawText(raw, "PublisherName", "publisherName")
                ?: title.gfn?.variants?.firstNotNullOfOrNull { it.publisher?.takeIf(String::isNotBlank) },
        )
    }
    val media = remember(details) { DetailMedia.items(details?.screenshots.orEmpty()) }
    val trailerUrl = remember(details) {
        val s = getSettings(context)
        TrailerAutoplay.pick(details?.trailers.orEmpty())
            ?.takeIf { TrailerAutoplay.allowed(s.trailerAutoplay, isActiveNetworkMetered(context)) }
    }
    val priceBar = remember(extras, steamPrices, xboxProductId, steamAppId) {
        PriceBar.of(
            xbox = StorePrice.lookup(extras.xboxPrices, xboxProductId),
            steam = steamAppId?.let { steamPrices[it] ?: extras.steamPrices[it] },
            gamePass = xboxProductId?.let { it.uppercase(Locale.ROOT) in extras.gamePass } == true,
            format = ::formatMinor,
        )
    }
    val chips = remember(xboxRating, details) {
        DetailRatings.chips(xboxRating, details?.steamRating, details?.ageRating)
    }
    LaunchedEffect(media.size) { if (heroIndex >= media.size) heroIndex = 0 }

    val providerAnchor = remember { BringIntoViewRequester() }
    val focus = remember { TvFocusMap() }
    val trace = remember(isTv) { if (isTv) FocusTrace() else null }
    val openGuard = remember { OpenGuard() }

    // The provider list is where Play leads when there is no remembered choice, and Other ways always.
    fun showProviders() {
        scope.launch {
            runCatching { providerAnchor.bringIntoView() }
            if (isTv) focus.firstProvider.requestFocusSafely("detail-provider")
        }
    }

    fun playRemembered() {
        val available = preference != null && TitleLauncher.isPreferenceAvailable(title, preference)
        when (val target = PlayTarget.resolve(preference, available)) {
            PlayTarget.Xcloud -> playXcloudWithProfileChoice()
            is PlayTarget.Gfn -> {
                val variant = title.gfn?.variants?.firstOrNull { it.store == target.store && it.appId == target.gfnId }
                if (variant != null) playGfn(variant) else showProviders()
            }
            PlayTarget.ChooseProvider -> showProviders()
        }
    }

    if (isTv) {
        // Focus starts on Play (on the favourite button when there is nothing to play).
        LaunchedEffect(Unit) {
            androidx.compose.runtime.withFrameNanos { }
            (if (storeOnly) focus.save else focus.play).requestFocusSafely("detail-initial")
        }
    }

    val model = DetailModel(
        title = title,
        isTv = isTv,
        storeOnly = storeOnly,
        owned = owned,
        saveOn = if (owned) isFavorite else isWishlisted,
        media = media,
        trailerUrl = trailerUrl,
        artUrl = TitleLauncher.artUrl(raw, "Image_Hero") ?: TitleLauncher.artUrl(raw, "Image_BoxArt") ?: title.imageUrl,
        genresLine = title.genres.take(3).joinToString(" · ").takeIf { it.isNotEmpty() },
        priceBar = priceBar,
        chips = chips,
        gfnAccess = GfnAccessInfo.of(title, gfnPlan),
        texts = texts,
        features = details?.capabilities.orEmpty(),
        providers = ProviderModel(
            title = title,
            storeOnly = storeOnly,
            preference = preference,
            steamPrices = steamPrices,
            xcloudPrice = StorePrice.lookup(extras.xboxPrices, xboxProductId),
            gfnExpanded = gfnExpanded,
            shortcutsSupported = shortcutsSupported,
            xboxProductId = refs?.xbox,
            steamAppId = refs?.steam,
            snapshot = wishlistEntry?.snapshot,
        ),
        heroIndex = heroIndex,
        userTouched = userTouched,
        descriptionExpanded = descriptionExpanded,
    )
    val actions = DetailActions(
        onBack = onBack,
        onSave = ::toggleSave,
        onPlay = ::playRemembered,
        onOtherWays = ::showProviders,
        onHeroIndex = { heroIndex = it },
        onUserTouch = { userTouched = true },
        onOpenViewer = { if (media.isNotEmpty()) viewerAt = it },
        onToggleDescription = { descriptionExpanded = !descriptionExpanded },
        providers = ProviderActions(
            onPlayXcloud = { playXcloudWithProfileChoice() },
            onPlayGfn = ::playGfn,
            onToggleGfn = { gfnExpanded = !gfnExpanded },
            onOpenUrl = ::openUrl,
            onXcloudShortcut = {
                val xcloud = title.xcloud ?: return@ProviderActions
                // Keep the raw item so the shortcut still resolves after the catalog drops it.
                library.scope.launch {
                    TitleLauncher.saveShortcutSnapshot(container.keyValueStore, xcloud.raw)
                }
                addShortcut(TitleLauncher.plan(title, CatalogPreference.Xcloud)?.recent)
            },
            onGfnShortcut = { addShortcut(TitleLauncher.gfnShortcut(title, it)) },
        ),
    )

    if (isTv) {
        Box(Modifier.fillMaxSize().swallowConfirmWhile(openGuard)) {
            DetailTv(model, actions, focus, trace, providerAnchor)
        }
    } else {
        DetailPhone(model, actions, providerAnchor)
    }

    viewerAt?.let { start ->
        ScreenshotViewer(
            items = media,
            startIndex = start,
            onPage = { heroIndex = it; userTouched = true },
            onClose = { viewerAt = null },
        )
    }

    if (showXboxProfilePicker) {
        val xboxGreen = Palette.Provider.xbox
        AlertDialog(
            onDismissRequest = { showXboxProfilePicker = false },
            containerColor = Palette.surface,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Pilih Profil Xbox",
                        color = Palette.text,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Pilih akun untuk memainkan ${title.title}",
                        color = Palette.textSoft,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    savedXboxProfiles.forEach { profile ->
                        val isCurrent = profile.id == activeXboxProfileId
                        val cardShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(if (isCurrent) xboxGreen.copy(alpha = 0.14f) else Palette.surfaceHigh)
                                .border(
                                    width = if (isCurrent) 1.5.dp else 1.dp,
                                    color = if (isCurrent) xboxGreen else Palette.text.copy(alpha = 0.08f),
                                    shape = cardShape,
                                )
                                .clickable(role = Role.Button) {
                                    showXboxProfilePicker = false
                                    if (!isCurrent) {
                                        val switched = XboxProfileManager.switchToProfile(context, profile.id)
                                        if (switched) {
                                            runCatching { container.auth.reload() }
                                            Toast.makeText(
                                                context,
                                                "Profil aktif: ${profile.gamertag}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                    play(CatalogPreference.Xcloud)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (isCurrent) xboxGreen.copy(alpha = 0.24f) else Palette.surface),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = if (isCurrent) xboxGreen else Palette.textSoft,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.gamertag,
                                    color = Palette.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when {
                                        isCurrent && !profile.planTitle.isNullOrEmpty() -> "Profil aktif · ${profile.planTitle}"
                                        isCurrent -> "Profil aktif saat ini"
                                        !profile.planTitle.isNullOrEmpty() -> "Beralih & main · ${profile.planTitle}"
                                        else -> "Ketuk untuk beralih & main"
                                    },
                                    color = if (isCurrent) xboxGreen else Palette.textSoft,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "Aktif",
                                    tint = xboxGreen,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showXboxProfilePicker = false }) {
                    Text("Batal", color = Palette.textSoft)
                }
            },
        )
    }

    pendingGfn?.let { choice ->
        GfnSignInDialog(
            onDismiss = { pendingGfn = null },
            onSignedIn = {
                pendingGfn = null
                container.auth.reload()
                play(choice)
            },
        )
    }
}

private class ShortcutTexts(val requested: String, val unavailable: String, val failed: String)

/** The first non-blank string among [keys] of an xCloud item. */
private fun rawText(raw: Map<String, Any?>, vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key -> (raw[key] as? String)?.trim()?.takeIf { it.isNotEmpty() } }

/** Opens [url] in the browser or the store's app; a toast when nothing can. */
private fun openExternal(context: Context, url: String, failed: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
    }
}
