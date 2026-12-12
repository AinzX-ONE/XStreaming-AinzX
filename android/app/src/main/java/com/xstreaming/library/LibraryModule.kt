package com.xstreaming.library

import com.xstreaming.app.AppContainer
import com.xstreaming.catalog.CatalogState
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.chart.StorePriceCache
import com.xstreaming.chart.StorePriceClient
import com.xstreaming.chart.StorePriceSweeper
import com.xstreaming.platform.PlatformModule
import com.xstreaming.stream.StreamRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The Library's app-wide services: its MMKV store and the launch action.
 * One per [AppContainer] (kept here, not on AppContainer, which is S0's file).
 */
class Library internal constructor(private val container: AppContainer) {
    val store = LibraryStore(container.keyValueStore)

    /** For writes that must finish even if the screen that started them goes away. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The one price sweep the Library and the Chart share. */
    internal val priceSweeper = StorePriceSweeper(StorePriceClient(), StorePriceCache(container.keyValueStore), scope)

    /** Prices, Game Pass ids and rank orders for the sale badge, Catalog chip and sorts. */
    val extras = LibraryExtrasLoader(
        kv = container.keyValueStore,
        priceSweeper = priceSweeper,
        auth = container.auth,
        scope = scope,
        preferredGameLanguage = { container.settings.settings.value.preferredGameLanguage },
        appLocale = { container.settings.settings.value.locale },
    )

    /** The signed-in GeForce NOW plan (unknown until read); see [GfnPlanLoader]. */
    internal val gfnPlan = GfnPlanLoader(container, scope)

    /**
     * Bumped whenever favorites, wishlist, play history or a remembered
     * provider change, so the Library grid and the detail screen re-read
     * them (the RN screens reloaded on focus for the same reason).
     */
    private val mutableRevision = MutableStateFlow(0)
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    @Volatile
    private var refreshed = false

    /**
     * Loads the catalog the first time the Library opens in this process
     * (the RN Library fetched on mount); later visits reuse it, and the
     * refresh button forces a reload.
     */
    fun refreshOnce(container: AppContainer = this.container) {
        if (refreshed) return
        refreshed = true
        scope.launch { runCatching { container.catalog.refresh() } }
    }

    fun changed() {
        mutableRevision.value = mutableRevision.value + 1
    }

    /**
     * Launches [title] through [preference] (launchWithProvider): remembers
     * the choice, stamps the play history, updates the recent list and the
     * widget, and returns the stream to open. Null when that provider can't
     * stream the title.
     */
    /**
     * [remember] = false for a pinned shortcut or widget tile: like the RN
     * App.tsx, it streams without overwriting the provider the user last
     * picked for the title.
     */
    fun launch(title: CatalogTitle, preference: CatalogPreference, remember: Boolean = true): StreamRequest? {
        if (remember) store.setPreference(title.key, preference)
        val launch = TitleLauncher.plan(title, preference)
        if (launch == null) {
            changed()
            return null
        }
        store.recordPlayed(title.key)
        changed()
        val raw = title.xcloud?.raw
        scope.launch {
            if (preference == CatalogPreference.Xcloud && raw != null) {
                TitleLauncher.saveShortcutSnapshot(container.keyValueStore, raw)
            }
            runCatching { PlatformModule.get(container).recentLaunches.record(launch.recent) }
        }
        return launch.request
    }

    /**
     * The catalog key of the xCloud title with [productId], for a pinned
     * shortcut or widget tile that carries only the product id (see
     * PlatformNavigation.titleLaunchFrom). Null when the catalog doesn't
     * have it (yet).
     */
    fun titleKeyForProductId(productId: String): String? {
        val wanted = productId.trim().uppercase().takeIf { it.isNotEmpty() } ?: return null
        val titles = when (val state = container.catalog.state.value) {
            is CatalogState.Ready -> state.titles
            is CatalogState.Failed -> state.stale
            CatalogState.Loading -> emptyList()
        }
        return titles.firstOrNull { it.xcloud?.productId?.uppercase() == wanted }?.key
    }
}

object LibraryModule {
    @Volatile
    private var instance: Pair<AppContainer, Library>? = null

    fun get(container: AppContainer): Library {
        instance?.let { (owner, library) -> if (owner === container) return library }
        return synchronized(this) {
            instance?.takeIf { it.first === container }?.second
                ?: Library(container).also { instance = container to it }
        }
    }
}
