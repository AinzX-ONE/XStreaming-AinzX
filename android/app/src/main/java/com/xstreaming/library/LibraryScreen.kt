package com.xstreaming.library

import android.view.KeyEvent as NativeKeyEvent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.auth.GfnAccountState
import com.xstreaming.app.AppContainer
import com.xstreaming.catalog.CatalogState
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.isOwned
import com.xstreaming.core.ui.FilterPill
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.PillGroupDivider
import com.xstreaming.core.ui.PullRefreshBox
import com.xstreaming.core.ui.TabHeader
import com.xstreaming.core.ui.rememberIsTelevision
import com.xstreaming.core.ui.tvFocusBold
import com.xstreaming.core.ui.rememberTvGridFocus
import com.xstreaming.core.ui.requestFocusSafely
import com.xstreaming.core.ui.tvFocusRing
import com.xstreaming.stream.StreamRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Port of src/pages/library: xCloud and GeForce NOW titles merged by name
 * into one grid, in two halves (Library: owned / Store: not owned), one
 * per tab. A tap
 * launches on the remembered provider or opens the detail; a long press (or
 * a held OK on TV) always opens the detail.
 */
@Composable
internal fun LibraryScreen(
    container: AppContainer,
    onOpenTitle: (key: String) -> Unit,
    onPlay: (StreamRequest) -> Unit,
    mode: LibraryMode = LibraryMode.OWNED,
) {
    val library = remember(container) { LibraryModule.get(container) }
    val store = library.store
    val context = LocalContext.current
    val isTv = rememberIsTelevision()
    val scope = rememberCoroutineScope()

    val catalogState by container.catalog.state.collectAsState()
    // The GeForce NOW plan (read once per sign-in) for the "playable with my plan" filter.
    val gfnAccount by container.auth.gfn.collectAsState()
    val gfnPlan by library.gfnPlan.plan.collectAsState()
    LaunchedEffect(gfnAccount) { library.gfnPlan.load(gfnAccount is GfnAccountState.SignedIn) }
    val revision by library.revision.collectAsState()

    // The repository paints its caches on its own; fetch what is stale once per process.
    LaunchedEffect(library) { library.refreshOnce(container) }

    var keyword by rememberSaveable { mutableStateOf("") }
    var filterXcloud by rememberSaveable { mutableStateOf(false) }
    var filterGfn by rememberSaveable { mutableStateOf(false) }
    var filterFavorite by rememberSaveable { mutableStateOf(true) }
    var filterWishlist by rememberSaveable { mutableStateOf(true) }
    var filterCatalog by rememberSaveable { mutableStateOf(false) }
    // Store side: the price slider's position (the last one = no limit) and the rating floor's.
    var priceStep by rememberSaveable { mutableStateOf(PriceScale.NO_LIMIT) }
    var ratingStep by rememberSaveable { mutableStateOf(0) }
    var filterPlayable by rememberSaveable { mutableStateOf(false) }
    var filterSheetOpen by rememberSaveable { mutableStateOf(false) }
    // Each mode keeps the order picked there.
    var sortOwned by rememberSaveable { mutableStateOf(defaultSort(LibraryMode.OWNED).name) }
    var sortStore by rememberSaveable { mutableStateOf(defaultSort(LibraryMode.STORE).name) }
    val sort = runCatching { SortMode.valueOf(if (mode == LibraryMode.OWNED) sortOwned else sortStore) }
        .getOrDefault(defaultSort(mode))
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { com.xstreaming.app.SearchKeys.events.collect { searchOpen = true } }
    var sortMenuOpen by remember { mutableStateOf(false) }

    val titles: List<CatalogTitle> = when (val s = catalogState) {
        is CatalogState.Ready -> s.titles
        is CatalogState.Failed -> s.stale
        CatalogState.Loading -> emptyList()
    }
    val refreshing = (catalogState as? CatalogState.Ready)?.refreshing == true

    // Prices, Game Pass ids and rank orders: loaded for the titles in the
    // catalog, and the rank orders only once a sort that uses them is picked.
    val extras by library.extras.state.collectAsState()
    LaunchedEffect(titles) { if (titles.isNotEmpty()) library.extras.onCatalog(titles) }
    LaunchedEffect(sort) { library.extras.onSort(sort) }
    val providerScope = ProviderScope.of(filterXcloud, filterGfn)

    val favoriteKeys = remember(revision) { store.favoriteKeys().toSet() }
    val wishlist = remember(revision) { store.wishlist() }
    val wishlistKeys = remember(wishlist) { wishlist.mapTo(HashSet()) { it.key } }
    val playHistory = remember(revision) { store.playHistory() }

    // Ownership is only known once the catalogs load: copy unowned favorites
    // onto the wishlist once, and drop wishlisted titles that became owned.
    val acquiredFormat = stringResource(R.string.library_wishlist_acquired)
    LaunchedEffect(titles) {
        if (titles.isEmpty()) return@LaunchedEffect
        val byKey = titles.associateBy { it.key }
        val (before, acquired, after) = withContext(Dispatchers.IO) {
            val before = store.wishlist()
            val acquired = WishlistLogic.reconcile(store, byKey)
            Triple(before, acquired, store.wishlist())
        }
        if (acquired.isNotEmpty()) {
            Toast.makeText(
                context,
                String.format(acquiredFormat, acquired.joinToString(", ") { it.title }),
                Toast.LENGTH_LONG,
            ).show()
        }
        if (before != after) library.changed()
    }

    // Keep the prices of the wishlisted titles outside the catalogs current
    // (the catalogs price the rest). Re-runs when that set of titles or their
    // ids change, not on every snapshot write.
    val wishlistOutside = remember(titles, wishlist) {
        if (titles.isEmpty()) {
            emptyList()
        } else {
            val inCatalog = titles.mapTo(HashSet()) { it.key }
            wishlist.filter { it.key !in inCatalog && it.refs?.isEmpty == false }.distinctBy { it.key }
        }
    }
    val wishlistOutsideSig = wishlistOutside.joinToString("|") { "${it.key}:${it.refs?.xbox}:${it.refs?.steam}" }
    LaunchedEffect(wishlistOutsideSig) {
        if (wishlistOutside.isEmpty()) return@LaunchedEffect
        val snapshots = library.extras.wishlistSnapshots(wishlistOutside)
        if (snapshots.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            store.saveWishlist(store.wishlist().map { e -> snapshots[e.key]?.let { e.copy(snapshot = it) } ?: e })
        }
        library.changed()
    }

    val storeMode = mode == LibraryMode.STORE
    // The slider speaks the currency the prices came in (the Store's, then Steam's, then the device's).
    val priceScale = remember(extras.xboxPrices, extras.steamPrices) {
        PriceScale.of(
            PriceScale.currencyFor(
                xbox = extras.xboxPrices.values.firstOrNull()?.currencyCode,
                steam = extras.steamPrices.values.firstOrNull()?.currencyCode,
                device = runCatching { java.util.Currency.getInstance(java.util.Locale.getDefault()).currencyCode }.getOrNull(),
            ),
        )
    }
    val filters = LibraryFilters(
        mode = mode,
        keyword = keyword,
        xcloud = filterXcloud,
        gfn = filterGfn,
        favorite = filterFavorite,
        wishlist = filterWishlist,
        catalog = filterCatalog,
        priceLimit = if (storeMode) priceScale.limit(priceStep) else null,
        priceCurrency = priceScale.currency,
        ratingStep = if (storeMode) ratingStep else 0,
        playableOnly = storeMode && filterPlayable,
        gfnPlan = gfnPlan,
        sort = sort,
    )
    val items = remember(titles, filters, favoriteKeys, wishlist, playHistory, extras) {
        LibraryList.build(titles, filters, favoriteKeys, wishlist, playHistory, extras)
    }
    // The rating filter needs Steam's review totals: ask for the titles it is looking at, in list order.
    val reviewIds = remember(titles, ratingStep, filters.copy(ratingStep = 0), favoriteKeys, wishlist, playHistory, extras.steamPrices, extras.xboxPrices, extras.gamePass) {
        if (storeMode && ratingStep > 0 && providerScope.gfn) {
            LibraryList.build(titles, filters.copy(ratingStep = 0), favoriteKeys, wishlist, playHistory, extras)
                .flatMap { it.title.gfn?.variants.orEmpty().mapNotNull { v -> v.steamAppId } }
                .filter { it.isNotEmpty() }
                .distinct()
        } else {
            emptyList()
        }
    }
    LaunchedEffect(reviewIds) { if (reviewIds.isNotEmpty()) library.extras.loadSteamReviews(reviewIds) }
    val wishlistSaleCount = remember(titles, wishlist, extras, providerScope) {
        if (mode == LibraryMode.STORE) {
            LibraryList.wishlistSaleCount(titles.associateBy { it.key }, wishlist, extras, providerScope)
        } else {
            0
        }
    }

    fun openDetail(item: LibraryItem) = onOpenTitle(item.key)

    fun open(item: LibraryItem) {
        if (item.wishlistOnly == null) {
            val preference = store.preference(item.key)
            if (preference != null && TitleLauncher.isPreferenceAvailable(item.title, preference)) {
                library.launch(item.title, preference)?.let(onPlay)?.let { return }
            }
        }
        openDetail(item)
    }

    fun toggleSave(item: LibraryItem) {
        if (item.title.isOwned) {
            store.setFavorite(item.key, item.key !in favoriteKeys)
        } else if (item.key in wishlistKeys) {
            store.removeFromWishlist(item.key)
        } else {
            store.addToWishlist(
                item.wishlistOnly ?: WishlistLogic.entryFor(item.title, System.currentTimeMillis()),
            )
        }
        library.changed()
    }

    if (filterSheetOpen) {
        LibraryFilterSheet(
            catalog = filterCatalog && providerScope.catalogAvailable,
            onCatalog = { filterCatalog = it },
            catalogAvailable = providerScope.catalogAvailable,
            priceScale = priceScale,
            pricePosition = priceStep,
            onPrice = { priceStep = it },
            ratingPosition = ratingStep,
            onRating = { ratingStep = it },
            ratingLoading = extras.steamReviewsLoading,
            ratingFailed = extras.steamReviewsFailed,
            playableVisible = providerScope.gfn,
            playableOnly = filterPlayable,
            onPlayableOnly = { filterPlayable = it },
            plan = gfnPlan,
            resultCount = items.size,
            // Favorites and Wishlist are pills of their own: Reset leaves them as they are.
            onReset = {
                filterCatalog = false
                priceStep = PriceScale.NO_LIMIT
                ratingStep = 0
                filterPlayable = false
            },
            onDismiss = { filterSheetOpen = false },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg),
    ) {
        Header(
            mode = mode,
            count = if (titles.isNotEmpty()) "${items.size}/${titles.size}" else null,
            refreshing = refreshing,
            keywordActive = keyword.isNotEmpty(),
            onSearch = { searchOpen = true },
            onRefresh = {
                if (!refreshing) scope.launch { runCatching { container.catalog.refresh(force = true) } }
            },
            isTv = isTv,
        )
        if (searchOpen) {
            SearchRow(
                keyword = keyword,
                onKeyword = { keyword = it },
                onCancel = {
                    keyword = ""
                    searchOpen = false
                },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterPill(stringResource(R.string.library_filter_xcloud), filterXcloud, { filterXcloud = !filterXcloud }, big = isTv)
            FilterPill(stringResource(R.string.library_filter_gfn), filterGfn, { filterGfn = !filterGfn }, big = isTv)
            PillGroupDivider()
            if (mode == LibraryMode.OWNED) {
                FilterPill(
                    label = stringResource(R.string.library_filter_favorite),
                    active = filterFavorite,
                    onClick = { filterFavorite = !filterFavorite },
                    icon = if (filterFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    big = isTv,
                )
            } else {
                FilterPill(
                    label = stringResource(R.string.library_filter_wishlist),
                    active = filterWishlist,
                    onClick = { filterWishlist = !filterWishlist },
                    icon = if (filterWishlist) Icons.Filled.Check else Icons.Filled.Add,
                    big = isTv,
                    badge = wishlistSaleCount,
                )
                // The Library has nothing to filter by price, rating or catalog: the sheet is the Store's.
                val activeFilters = (if (filterCatalog && providerScope.catalogAvailable) 1 else 0) +
                    (if (filters.priceActive) 1 else 0) + (if (filters.ratingActive) 1 else 0) +
                    (if (filters.playableActive && providerScope.gfn) 1 else 0)
                FilterPill(
                    label = stringResource(R.string.library_filter_more),
                    active = activeFilters > 0,
                    onClick = { filterSheetOpen = true },
                    big = isTv,
                    badge = activeFilters,
                )
            }
            val options = sortOptions(mode)
            if (options.size > 1) {
                val setSort: (SortMode) -> Unit = {
                    if (mode == LibraryMode.OWNED) sortOwned = it.name else sortStore = it.name
                }
                Box {
                    FilterPill(
                        label = sortLabel(sort),
                        active = sort != options.first(),
                        // TV: each press moves to the next order (no dropdown with a remote).
                        onClick = {
                            if (isTv) {
                                setSort(options[(options.indexOf(sort) + 1) % options.size])
                            } else {
                                sortMenuOpen = !sortMenuOpen
                            }
                        },
                        icon = Icons.Filled.List,
                        trailingIcon = when {
                            isTv -> null
                            sortMenuOpen -> Icons.Filled.KeyboardArrowUp
                            else -> Icons.Filled.KeyboardArrowDown
                        },
                        big = isTv,
                    )
                    DropdownMenu(
                        expanded = sortMenuOpen,
                        onDismissRequest = { sortMenuOpen = false },
                    ) {
                        options.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(sortLabel(option)) },
                                onClick = {
                                    setSort(option)
                                    sortMenuOpen = false
                                },
                                leadingIcon = {
                                    if (option == sort) {
                                        Icon(Icons.Filled.Check, contentDescription = null, tint = Palette.Provider.gfn)
                                    } else {
                                        Spacer(Modifier.size(24.dp))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        PullRefreshBox(
            refreshing = refreshing,
            onRefresh = { scope.launch { runCatching { container.catalog.refresh(force = true) } } },
            modifier = Modifier.weight(1f),
            enabled = !isTv,
        ) {
            when {
                items.isEmpty() && titles.isEmpty() && catalogState is CatalogState.Failed -> CenterMessage(
                    text = (catalogState as CatalogState.Failed).message,
                    action = stringResource(R.string.library_refresh),
                    onAction = { scope.launch { runCatching { container.catalog.refresh(force = true) } } },
                )
                // Saved wishlist entries still show while the catalog is empty.
                items.isEmpty() && (catalogState is CatalogState.Loading || refreshing) && titles.isEmpty() ->
                    CenterMessage(text = stringResource(R.string.library_loading), loading = true)
                items.isEmpty() -> CenterMessage(
                    text = stringResource(
                        when {
                            storeMode && filterWishlist && !filters.priceActive && !filters.ratingActive -> R.string.library_wishlist_empty
                            // The Library opens on Favorites: say so when that is why nothing shows.
                            !storeMode && filterFavorite && keyword.isEmpty() && !filterXcloud && !filterGfn -> R.string.library_favorite_empty
                            else -> R.string.library_no_results
                        },
                    ),
                )
                else -> TitleGrid(
                    items = items,
                    isTv = isTv,
                    favoriteKeys = favoriteKeys,
                    wishlistKeys = wishlistKeys,
                    extras = extras,
                    providerScope = providerScope,
                    onOpen = ::open,
                    onOpenDetail = ::openDetail,
                    onToggleSave = ::toggleSave,
                )
            }
        }

        if (isTv && titles.isNotEmpty()) TvHintBar()
    }
}

@Composable
private fun sortLabel(sort: SortMode): String = stringResource(
    when (sort) {
        SortMode.RECENT -> R.string.library_sort_recent
        SortMode.DISCOUNT -> R.string.library_sort_discount
        SortMode.POPULAR -> R.string.library_sort_popular
        SortMode.NEWEST -> R.string.library_sort_newest
        SortMode.NAME -> R.string.library_sort_name
    },
)

@Composable
private fun Header(
    mode: LibraryMode,
    count: String?,
    refreshing: Boolean,
    keywordActive: Boolean,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    isTv: Boolean,
) {
    // Library and Store are separate tabs (RN HubTabBar), each its own
    // instance of this screen over the shared catalog.
    TabHeader(
        title = stringResource(if (mode == LibraryMode.OWNED) R.string.library_title else R.string.library_store),
        isTv = isTv,
        count = count,
    ) {
        // A phone shows the pull indicator instead.
        if (refreshing && isTv) CircularProgressIndicator(Modifier.size(12.dp), color = Palette.textSoft, strokeWidth = 2.dp)
        Spacer(Modifier.weight(1f))
        RoundIconButton(
            icon = Icons.Filled.Search,
            contentDescription = stringResource(R.string.library_search),
            onClick = onSearch,
            tint = if (keywordActive) Palette.onAccent else Palette.text,
            background = if (keywordActive) Palette.accent else Palette.surfaceHigh,
        )
        // A phone refreshes by pulling the list; a remote has nothing to pull, so TV keeps the button.
        if (isTv) {
            RoundIconButton(
                icon = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.library_refresh),
                onClick = onRefresh,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier = combinedClickable(onClick = onClick, onLongClick = onLongClick)

@Composable
private fun SearchRow(keyword: String, onKeyword: (String) -> Unit, onCancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocusSafely("library-search") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .tvFocusRing(RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Palette.surfaceHigh)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = Palette.textSoft, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f)) {
                if (keyword.isEmpty()) {
                    Text(stringResource(R.string.library_search), color = Palette.textSoft, fontSize = 15.sp)
                }
                BasicTextField(
                    value = keyword,
                    onValueChange = onKeyword,
                    singleLine = true,
                    textStyle = TextStyle(color = Palette.text, fontSize = 15.sp),
                    cursorBrush = SolidColor(Palette.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                )
            }
            if (keyword.isNotEmpty()) {
                RoundIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.library_close),
                    onClick = { onKeyword("") },
                    background = Color.Transparent,
                    size = 24.dp,
                    tint = Palette.textSoft,
                )
            }
        }
        Text(
            text = stringResource(R.string.library_cancel),
            color = Palette.accent,
            fontSize = 15.sp,
            modifier = Modifier
                .tvFocusRing()
                .clip(RoundedCornerShape(8.dp))
                .combinedClickableCompat(onClick = onCancel)
                .padding(horizontal = 6.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun CenterMessage(
    text: String,
    loading: Boolean = false,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(28.dp), color = Palette.accent, strokeWidth = 3.dp)
            Spacer(Modifier.height(12.dp))
        }
        Text(text, color = Palette.textSoft, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            FilterPill(label = action, active = true, onClick = onAction, icon = Icons.Filled.Refresh)
        }
    }
}

@Composable
private fun TitleGrid(
    items: List<LibraryItem>,
    isTv: Boolean,
    favoriteKeys: Set<String>,
    wishlistKeys: Set<String>,
    extras: LibraryExtras,
    providerScope: ProviderScope,
    onOpen: (LibraryItem) -> Unit,
    onOpenDetail: (LibraryItem) -> Unit,
    onToggleSave: (LibraryItem) -> Unit,
) {
    val configuration = LocalConfiguration.current
    // Once per list build, and only logs when a key repeats (a Lazy list crashes on that).
    // Checked during composition, before the grid measures: a duplicate key crashes it in
    // that same frame, so a LaunchedEffect would run too late. The write itself is queued.
    remember(items) {
        val keys = items.map { it.key }
        if (keys.size != keys.toSet().size) {
            // Wishlist entries are user data: counts only for them.
            val catalogKeys = items.filter { it.wishlistOnly == null }.map { it.key }
            com.xstreaming.core.diag.Diagnostics.reportDuplicateKeys("library", keys, includeNames = catalogKeys.size == keys.size)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = LibraryList.columns(
            widthDp = maxWidth.value,
            heightDp = configuration.screenHeightDp.toFloat(),
            isTv = isTv,
        )
        val gridState = rememberLazyGridState()
        // A remote's Down/Up has to scroll the grid and carry focus to the next row.
        val gridFocus = rememberTvGridFocus(gridState, columns, items.size)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(items, key = { _, item -> item.key }) { index, item ->
                val owned = item.title.isOwned
                TitleCard(
                    focusModifier = if (isTv) gridFocus.item(index) else Modifier,
                    item = item,
                    isTv = isTv,
                    scopeXcloud = providerScope.xcloud,
                    scopeGfn = providerScope.gfn,
                    sale = LibraryRanking.sale(item.title, extras, providerScope, item.wishlistOnly),
                    inGamePass = LibraryRanking.inGamePass(item.title, extras, providerScope),
                    premiumOnly = GfnAccessRules.premiumOnly(item.title, providerScope),
                    saved = if (owned) item.key in favoriteKeys else item.key in wishlistKeys,
                    onOpen = { onOpen(item) },
                    onOpenDetail = { onOpenDetail(item) },
                    onToggleSave = { onToggleSave(item) },
                )
            }
        }
    }
}

@Composable
private fun TitleCard(
    focusModifier: Modifier,
    item: LibraryItem,
    isTv: Boolean,
    scopeXcloud: Boolean,
    scopeGfn: Boolean,
    sale: Sale,
    inGamePass: Boolean,
    premiumOnly: Boolean,
    saved: Boolean,
    onOpen: () -> Unit,
    onOpenDetail: () -> Unit,
    onToggleSave: () -> Unit,
) {
    val title = item.title
    val owned = title.isOwned
    val shape = RoundedCornerShape(if (isTv) 10.dp else 12.dp)
    // TV: a short OK press launches, a held OK opens the details.
    var heldOk by remember { mutableStateOf(false) }
    Box(Modifier.padding(if (isTv) 8.dp else 4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .then(focusModifier)
                .onPreviewKeyEvent { event ->
                    val code = event.nativeKeyEvent.keyCode
                    if (code != NativeKeyEvent.KEYCODE_DPAD_CENTER && code != NativeKeyEvent.KEYCODE_ENTER) {
                        return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            if (event.nativeKeyEvent.repeatCount == 1) {
                                heldOk = true
                                onOpenDetail()
                            }
                            heldOk
                        }
                        KeyEventType.KeyUp -> {
                            val consumed = heldOk
                            heldOk = false
                            consumed
                        }
                        else -> false
                    }
                }
                .tvFocusBold(shape)
                .clip(shape)
                .background(Palette.surfaceHigh)
                .combinedClickableCompat(onClick = onOpen, onLongClick = onOpenDetail),
        ) {
            RemoteImage(
                url = title.imageUrl,
                modifier = Modifier.fillMaxSize(),
                maxPx = if (isTv) 384 else 512,
                placeholder = {
                    Text(
                        text = title.title,
                        color = Palette.textSoft,
                        fontSize = 14.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(10.dp),
                    )
                },
            )
            // Greyed out when not playable on any listed service today.
            if (!owned) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Palette.scrim.copy(alpha = 0.55f)),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.scrim.copy(alpha = 0.85f)))),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val badge = if (isTv) 22.dp else 18.dp
                if (title.xcloud != null && scopeXcloud) {
                    ProviderBadge("X", Palette.Provider.xbox, title.xcloud.hasEntitlement, badge)
                }
                if (inGamePass) {
                    GamePassMark(stringResource(R.string.library_included_game_pass), badge)
                }
                if (title.gfn != null && scopeGfn) {
                    ProviderBadge("N", Palette.Provider.gfn, title.gfn.variants.any { it.owned }, badge)
                }
                if (premiumOnly) PremiumLockBadge(badge)
            }
            if (sale.percent > 0) {
                SaleBadge(
                    sale = sale,
                    big = isTv,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isTv) 8.dp else 5.dp),
                )
            }
            Text(
                text = title.title,
                color = Palette.white,
                fontSize = if (isTv) 15.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 8.dp, bottom = 8.dp, end = if (isTv) 8.dp else 40.dp),
            )
        }
        // Phone only: the heart for an owned title, the wishlist toggle otherwise.
        // A sibling of the card, so a tap on it never also opens the title.
        if (!isTv) {
            val label = stringResource(
                when {
                    owned && saved -> R.string.library_favorite_remove
                    owned -> R.string.library_favorite_add
                    saved -> R.string.library_wishlist_remove
                    else -> R.string.library_wishlist_add
                },
            )
            RoundIconButton(
                icon = when {
                    owned && saved -> Icons.Filled.Favorite
                    owned -> Icons.Filled.FavoriteBorder
                    saved -> Icons.Filled.Check
                    else -> Icons.Filled.Add
                },
                contentDescription = label,
                onClick = onToggleSave,
                tint = when {
                    !saved -> Palette.white
                    owned -> Palette.sale
                    else -> Palette.accent
                },
                background = Palette.scrim.copy(alpha = 0.5f),
                size = 30.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun TvHintBar() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Palette.surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        HintText(stringResource(R.string.library_tv_hint_ok), stringResource(R.string.library_tv_hint_launch))
        HintText(stringResource(R.string.library_tv_hint_ok_hold), stringResource(R.string.library_tv_hint_detail))
    }
}

@Composable
private fun HintText(key: String, action: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(key, color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(action, color = Palette.textSoft, fontSize = 13.sp)
    }
}
