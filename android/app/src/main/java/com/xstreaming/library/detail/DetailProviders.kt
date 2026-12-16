package com.xstreaming.library.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnVariant
import com.xstreaming.catalog.SteamPriceInfo
import com.xstreaming.chart.PriceInfo
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.tvFocusRing
import com.xstreaming.core.ui.tvFocusRow
import com.xstreaming.library.CatalogPreference
import com.xstreaming.library.DimBadgeBg
import com.xstreaming.library.TitleLauncher
import com.xstreaming.library.WishlistSnapshot
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Everything the provider list shows; the screen builds it, the layouts hand it on. */
internal class ProviderModel(
    val title: CatalogTitle,
    val storeOnly: Boolean,
    val preference: CatalogPreference?,
    val steamPrices: Map<String, SteamPriceInfo>,
    /** The Microsoft Store price of the title's Xbox product, for the Xbox Cloud row. */
    val xcloudPrice: PriceInfo? = null,
    val gfnExpanded: Boolean,
    val shortcutsSupported: Boolean,
    /** Store ids of a wishlisted title outside every catalog. */
    val xboxProductId: String?,
    val steamAppId: String?,
    val snapshot: WishlistSnapshot?,
)

internal class ProviderActions(
    val onPlayXcloud: () -> Unit,
    val onPlayGfn: (GfnVariant) -> Unit,
    val onToggleGfn: () -> Unit,
    val onOpenUrl: (String) -> Unit,
    val onXcloudShortcut: () -> Unit,
    val onGfnShortcut: (GfnVariant) -> Unit,
)

/**
 * "Play on" (Xbox Cloud Gaming, GeForce NOW and its store variants), or the stores to buy from for
 * a title no catalog streams. [firstRow] goes on the first row only (the TV focus entry point);
 * [rowTrace] names a row for the focus trace.
 */
@Composable
internal fun ProviderSection(
    model: ProviderModel,
    actions: ProviderActions,
    firstRow: Modifier,
    rowTrace: (String) -> Modifier,
    modifier: Modifier = Modifier,
) {
    val title = model.title
    val preference = model.preference
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (model.storeOnly) {
            StoreOnlySection(model, actions, firstRow, rowTrace)
            return@Column
        }
        SectionLabel(stringResource(R.string.library_play_on))
        var first = true
        fun rowModifier(name: String): Modifier {
            val base = if (first) firstRow else Modifier
            first = false
            return base.then(rowTrace(name))
        }
        title.xcloud?.let { xcloud ->
            val productId = TitleLauncher.productIdOf(xcloud.raw) ?: xcloud.productId
            ProviderRow(
                modifier = rowModifier("provider-xcloud"),
                letter = "X",
                color = Palette.Provider.xbox,
                lit = xcloud.hasEntitlement,
                name = "Xbox Cloud Gaming",
                sub = stringResource(
                    if (xcloud.hasEntitlement) R.string.library_included_game_pass else R.string.library_view_details,
                ),
                remembered = preference == CatalogPreference.Xcloud,
                rowPrice = RowPrice.ofXbox(model.xcloudPrice, xcloud.hasEntitlement),
                storeUrl = productId.takeIf { it.isNotEmpty() }?.let(TitleLauncher::xboxStoreUrl),
                onStore = actions.onOpenUrl,
                onShortcut = if (model.shortcutsSupported) actions.onXcloudShortcut else null,
                trailing = Icons.Filled.KeyboardArrowRight,
                onClick = actions.onPlayXcloud,
            )
        }
        title.gfn?.let { gfn ->
            val variants = gfn.variants
            val sole = variants.singleOrNull()
            val soleSteam = sole?.takeIf { !it.owned }?.steamAppId?.let { model.steamPrices[it] }
            ProviderRow(
                modifier = rowModifier("provider-gfn"),
                letter = "N",
                color = Palette.Provider.gfn,
                lit = variants.any { it.owned },
                name = "GeForce NOW",
                sub = if (sole == null) stringResource(R.string.library_store_count, variants.size) else sole.store,
                price = soleSteam,
                remembered = preference is CatalogPreference.Gfn,
                storeUrl = sole?.steamAppId?.takeIf { it.isNotEmpty() }?.let(TitleLauncher::steamStoreUrl),
                onStore = actions.onOpenUrl,
                onShortcut = if (model.shortcutsSupported && sole != null) {
                    { actions.onGfnShortcut(sole) }
                } else {
                    null
                },
                trailing = when {
                    sole != null -> Icons.Filled.KeyboardArrowRight
                    model.gfnExpanded -> Icons.Filled.KeyboardArrowUp
                    else -> Icons.Filled.KeyboardArrowDown
                },
                onClick = { if (sole != null) actions.onPlayGfn(sole) else actions.onToggleGfn() },
            )
            if (sole == null && model.gfnExpanded) {
                val ownedLabel = stringResource(R.string.library_gfn_owned)
                variants.forEach { variant ->
                    VariantRow(
                        modifier = rowModifier("variant-${variant.store}"),
                        variant = variant,
                        ownedLabel = ownedLabel,
                        price = variant.takeIf { !it.owned }?.steamAppId?.let { model.steamPrices[it] },
                        remembered = (preference as? CatalogPreference.Gfn)?.let {
                            it.store == variant.store && it.gfnId == variant.appId
                        } == true,
                        onOpen = actions.onOpenUrl,
                        onShortcut = if (model.shortcutsSupported) {
                            { actions.onGfnShortcut(variant) }
                        } else {
                            null
                        },
                        onClick = { actions.onPlayGfn(variant) },
                    )
                }
            }
        }
        if (preference != null && TitleLauncher.isPreferenceAvailable(title, preference)) {
            Text(stringResource(R.string.library_remembered_choice), color = Palette.textDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ProviderMark(letter: String, color: Color, lit: Boolean) {
    Box(
        Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (lit) color.copy(alpha = 0.18f) else DimBadgeBg),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, color = if (lit) color else Palette.textSoft, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ProviderRow(
    modifier: Modifier,
    letter: String,
    color: Color,
    lit: Boolean,
    name: String,
    sub: String,
    remembered: Boolean,
    storeUrl: String?,
    onStore: (String) -> Unit,
    onShortcut: (() -> Unit)?,
    trailing: ImageVector,
    onClick: () -> Unit,
    price: SteamPriceInfo? = null,
    rowPrice: RowPrice? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .tvFocusRow(shape)
            .clip(shape)
            .background(Palette.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ProviderMark(letter, color, lit)
        Column(Modifier.weight(1f)) {
            Text(name, color = if (lit) Palette.text else Palette.textSoft, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Palette.textSoft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            price?.let { PriceLine(it) }
            rowPrice?.let { RowPriceLine(it) }
        }
        if (remembered) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        RowActions(storeUrl, onStore, onShortcut)
        Icon(trailing, contentDescription = null, tint = Palette.textSoft, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun VariantRow(
    modifier: Modifier,
    variant: GfnVariant,
    ownedLabel: String,
    price: SteamPriceInfo?,
    remembered: Boolean,
    onOpen: (String) -> Unit,
    onShortcut: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 24.dp)
            .tvFocusRow(shape)
            .clip(shape)
            .background(Palette.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (variant.owned) Palette.Provider.gfn.copy(alpha = 0.18f) else DimBadgeBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                variant.store.take(2).uppercase(),
                color = if (variant.owned) Palette.Provider.gfn else Palette.textSoft,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(variant.store, color = if (variant.owned) Palette.text else Palette.textSoft, fontSize = 14.sp)
            if (variant.owned) {
                Text(ownedLabel, color = Palette.Provider.gfn, fontSize = 12.sp)
            } else {
                price?.let { PriceLine(it) }
            }
        }
        if (remembered) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Palette.Provider.gfn, modifier = Modifier.size(18.dp))
        }
        RowActions(variant.steamAppId?.takeIf { it.isNotEmpty() }?.let(TitleLauncher::steamStoreUrl), onOpen, onShortcut)
    }
}

@Composable
private fun RowActions(storeUrl: String?, onStore: (String) -> Unit, onShortcut: (() -> Unit)?) {
    if (storeUrl != null) {
        SmallAction(Icons.Filled.Share, stringResource(R.string.library_store_prices)) { onStore(storeUrl) }
    }
    if (onShortcut != null) {
        SmallAction(Icons.Filled.Add, stringResource(R.string.library_add_shortcut), onShortcut)
    }
}

@Composable
private fun SmallAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .tvFocusRing(shape)
            .size(32.dp)
            .clip(shape)
            .background(Palette.surfaceHigh)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Palette.textSoft, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun PriceLine(price: SteamPriceInfo) {
    val sale = price.discountPercent > 0
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            formatMinor(price.final, price.currencyCode),
            color = if (sale) Palette.sale else Palette.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (sale) {
            Text(
                formatMinor(price.initial, price.currencyCode),
                color = Palette.textDim,
                fontSize = 12.sp,
                textDecoration = TextDecoration.LineThrough,
            )
            Text("-${price.discountPercent}%", color = Palette.sale, fontSize = 12.sp)
        }
    }
}

/** [PriceLine]'s look for a [RowPrice]: "無料", or the price with its struck-through original and discount. */
@Composable
private fun RowPriceLine(price: RowPrice) {
    val sale = price.discountPercent != null
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (price.free) {
            Text(
                stringResource(R.string.detail_free),
                color = Palette.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        price.current?.let {
            Text(
                it,
                color = if (sale) Palette.sale else Palette.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        price.original?.let {
            Text(it, color = Palette.textDim, fontSize = 12.sp, textDecoration = TextDecoration.LineThrough)
        }
        price.discountPercent?.let { Text("-$it%", color = Palette.sale, fontSize = 12.sp) }
    }
}

@Composable
private fun StoreOnlySection(
    model: ProviderModel,
    actions: ProviderActions,
    firstRow: Modifier,
    rowTrace: (String) -> Modifier,
) {
    val productId = model.xboxProductId
    val steamAppId = model.steamAppId
    val snapshot = model.snapshot
    val steamPrice = steamAppId?.let { model.steamPrices[it] }
    SectionLabel(stringResource(R.string.library_store_prices))
    Text(stringResource(R.string.library_not_streamable), color = Palette.textSoft, fontSize = 13.sp)
    // The saved price only stands in when the title has a single store (as in RN).
    val onlyOne = listOf(productId, steamAppId).count { !it.isNullOrEmpty() } == 1
    var first = true
    fun rowModifier(name: String): Modifier {
        val base = if (first) firstRow else Modifier
        first = false
        return base.then(rowTrace(name))
    }
    if (!productId.isNullOrEmpty()) {
        StoreRow(
            modifier = rowModifier("store-microsoft"),
            letter = "X",
            color = Palette.Provider.xbox,
            name = "Microsoft Store",
            price = snapshot?.takeIf { onlyOne }?.price,
            was = snapshot?.takeIf { onlyOne && (it.discountPercent ?: 0) > 0 }?.originalPrice,
            onClick = { actions.onOpenUrl(TitleLauncher.xboxStoreUrl(productId)) },
        )
    }
    if (!steamAppId.isNullOrEmpty()) {
        val sale = (steamPrice?.discountPercent ?: snapshot?.takeIf { onlyOne }?.discountPercent ?: 0) > 0
        StoreRow(
            modifier = rowModifier("store-steam"),
            letter = "N",
            color = Palette.Provider.gfn,
            name = "Steam",
            price = steamPrice?.let { formatMinor(it.final, it.currencyCode) } ?: snapshot?.takeIf { onlyOne }?.price,
            was = if (!sale) null else steamPrice?.let { formatMinor(it.initial, it.currencyCode) }
                ?: snapshot?.takeIf { onlyOne }?.originalPrice,
            onClick = { actions.onOpenUrl(TitleLauncher.steamStoreUrl(steamAppId)) },
        )
    }
}

@Composable
private fun StoreRow(modifier: Modifier, letter: String, color: Color, name: String, price: String?, was: String?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .tvFocusRow(shape)
            .clip(shape)
            .background(Palette.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ProviderMark(letter, color, lit = true)
        Column(Modifier.weight(1f)) {
            Text(name, color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (price != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(price, color = if (was != null) Palette.sale else Palette.text, fontSize = 13.sp)
                    if (was != null) {
                        Text(was, color = Palette.textDim, fontSize = 12.sp, textDecoration = TextDecoration.LineThrough)
                    }
                }
            }
        }
        Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = Palette.textSoft, modifier = Modifier.size(20.dp))
    }
}

/**
 * A Steam price (Steam's API gives every currency in hundredths, even yen)
 * in the device's number format (storePrice.ts's formatPrice).
 */
internal fun formatMinor(amount: Long, currencyCode: String): String = try {
    val currency = Currency.getInstance(currencyCode)
    val digits = currency.defaultFractionDigits.coerceAtLeast(0)
    NumberFormat.getCurrencyInstance(Locale.getDefault()).apply {
        this.currency = currency
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }.format(amount / 100.0)
} catch (e: IllegalArgumentException) {
    "${amount / 100.0} $currencyCode"
}
