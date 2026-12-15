package com.xstreaming.library.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.tvFocusRing
import com.xstreaming.library.CatalogPreference
import com.xstreaming.library.TitleLauncher
import com.xstreaming.settings.XboxProfileManager
import com.xstreaming.settings.ui.restartAppDelayed

@Composable
internal fun ProviderSection(
    model: DetailModel,
    actions: DetailActions,
    rowModifier: @Composable (String) -> Modifier,
    focusFirst: @Composable () -> Modifier,
) {
    val title = model.title
    val gfn = title.gfn
    if (title.xcloud == null && gfn == null) return
    val preference = model.preference
    val launchable = TitleLauncher.launchableGfnVariants(gfn)
    val unowned = TitleLauncher.unownedGfnVariants(gfn)
    var showUnowned by rememberSaveable(title.key) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.library_play_on),
            color = Palette.textDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
        )
        title.xcloud?.let { xcloud ->
            val context = LocalContext.current
            val savedProfiles = remember { XboxProfileManager.getSavedProfiles(context) }
            val activeProfileId = remember { XboxProfileManager.getActiveProfileId(context) }
            val activeProfile = savedProfiles.firstOrNull { it.id == activeProfileId }
            val productId = TitleLauncher.productIdOf(xcloud.raw) ?: xcloud.productId
            val baseSub = stringResource(
                if (xcloud.hasEntitlement) R.string.library_included_game_pass else R.string.library_view_details,
            )
            val subWithProfile = if (activeProfile != null) {
                "$baseSub · Akun: ${activeProfile.gamertag}"
            } else {
                baseSub
            }
            ProviderRow(
                modifier = rowModifier("provider-xcloud"),
                letter = "X",
                color = Palette.Provider.xbox,
                lit = xcloud.hasEntitlement,
                name = "Xbox Cloud Gaming",
                sub = subWithProfile,
                remembered = preference == CatalogPreference.Xcloud,
                rowPrice = RowPrice.ofXbox(model.xcloudPrice, xcloud.hasEntitlement),
                storeUrl = productId.takeIf { it.isNotEmpty() }?.let(TitleLauncher::xboxStoreUrl),
                onStore = actions.onOpenUrl,
                onShortcut = if (model.shortcutsSupported) actions.onXcloudShortcut else null,
                trailing = Icons.Filled.KeyboardArrowRight,
                onClick = actions.onPlayXcloud,
            )
            if (savedProfiles.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Profil:",
                        color = Palette.textDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    savedProfiles.forEach { profile ->
                        val selected = profile.id == activeProfileId
                        val pillShape = RoundedCornerShape(999.dp)
                        Row(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(
                                    if (selected) Palette.Provider.xbox.copy(alpha = 0.22f) else Palette.surface,
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) Palette.Provider.xbox else Palette.text.copy(alpha = 0.12f),
                                    shape = pillShape,
                                )
                                .clickable(enabled = !selected, role = Role.Button) {
                                    if (XboxProfileManager.switchToProfile(context, profile.id)) {
                                        restartAppDelayed(context)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Person,
                                contentDescription = null,
                                tint = if (selected) Palette.Provider.xbox else Palette.textSoft,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = profile.gamertag,
                                color = if (selected) Palette.Provider.xbox else Palette.textSoft,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }
        if (gfn != null) {
            if (launchable.isNotEmpty()) {
                launchable.forEach { variant ->
                    val storeName = TitleLauncher.storeLabel(variant.store)
                    val isLastUsed = preference is CatalogPreference.Gfn &&
                        (preference.appId == variant.appId || preference.appId == gfn.appId)
                    ProviderRow(
                        modifier = rowModifier("provider-gfn-${variant.appId}"),
                        letter = "G",
                        color = Palette.Provider.gfn,
                        lit = true,
                        name = if (storeName.isNotEmpty()) "GeForce NOW · $storeName" else "GeForce NOW",
                        sub = stringResource(R.string.library_ready_to_stream),
                        remembered = isLastUsed,
                        onShortcut = if (model.shortcutsSupported) {
                            { actions.onGfnShortcut(variant.appId, storeName) }
                        } else null,
                        trailing = Icons.Filled.KeyboardArrowRight,
                        onClick = { actions.onPlayGfn(variant.appId) },
                    )
                }
            } else if (unowned.isEmpty()) {
                ProviderRow(
                    modifier = rowModifier("provider-gfn"),
                    letter = "G",
                    color = Palette.Provider.gfn,
                    lit = false,
                    name = "GeForce NOW",
                    sub = stringResource(R.string.library_not_in_gfn_library),
                    remembered = false,
                    onShortcut = if (model.shortcutsSupported) {
                        { actions.onGfnShortcut(gfn.appId, "") }
                    } else null,
                    trailing = Icons.Filled.KeyboardArrowRight,
                    onClick = { actions.onPlayGfn(gfn.appId) },
                )
            }
            if (unowned.isNotEmpty()) {
                val expandModifier = if (title.xcloud == null && launchable.isEmpty()) focusFirst() else Modifier
                ProviderRow(
                    modifier = expandModifier,
                    letter = "G",
                    color = Palette.Provider.gfn,
                    lit = false,
                    name = stringResource(R.string.library_also_on_gfn),
                    sub = unowned.joinToString(" · ") { TitleLauncher.storeLabel(it.store).ifEmpty { it.store } },
                    remembered = false,
                    trailing = if (showUnowned) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    onClick = { showUnowned = !showUnowned },
                )
                if (showUnowned) {
                    unowned.forEach { variant ->
                        val storeName = TitleLauncher.storeLabel(variant.store)
                        ProviderRow(
                            modifier = Modifier.padding(start = 16.dp),
                            letter = "G",
                            color = Palette.Provider.gfn,
                            lit = false,
                            name = storeName.ifEmpty { "GeForce NOW" },
                            sub = stringResource(R.string.library_not_in_gfn_library),
                            remembered = false,
                            rowPrice = RowPrice.ofSteam(model.steamPrice, variant.store),
                            storeUrl = TitleLauncher.storeUrl(variant),
                            onStore = actions.onOpenUrl,
                            onShortcut = if (model.shortcutsSupported) {
                                { actions.onGfnShortcut(variant.appId, storeName) }
                            } else null,
                            trailing = Icons.Filled.KeyboardArrowRight,
                            onClick = { actions.onPlayGfn(variant.appId) },
                        )
                    }
                }
            }
        }
    }
}

private val RowShape = RoundedCornerShape(10.dp)
private val StoreButtonShape = RoundedCornerShape(999.dp)

@Composable
internal fun ProviderRow(
    letter: String,
    color: Color,
    lit: Boolean,
    name: String,
    sub: String,
    remembered: Boolean,
    trailing: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    rowPrice: RowPrice? = null,
    storeUrl: String? = null,
    onStore: ((String) -> Unit)? = null,
    onShortcut: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .tvFocusRing(RowShape)
            .clip(RowShape)
            .background(Palette.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (lit) color else Palette.surfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = letter,
                color = if (lit) Palette.onAccent else Palette.textDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    color = Palette.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (remembered) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.library_last_used),
                        color = Palette.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Palette.accent.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = sub,
                color = Palette.textSoft,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val showStore = onStore != null && storeUrl != null
        val priceLabel = rowPrice?.let { priceText(it) }
        if (showStore) {
            Row(
                modifier = Modifier
                    .tvFocusRing(StoreButtonShape)
                    .clip(StoreButtonShape)
                    .background(Palette.surfaceHigh)
                    .clickable(role = Role.Button) { onStore!!.invoke(storeUrl!!) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (priceLabel != null) {
                    if (rowPrice.discountPercent > 0) {
                        Text(
                            text = "-${rowPrice.discountPercent}%",
                            color = Palette.onAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Palette.accent)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    Text(
                        text = priceLabel,
                        color = if (rowPrice.isFree) Palette.accent else Palette.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Text(
                    text = stringResource(R.string.library_store),
                    color = Palette.textSoft,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(4.dp))
        } else if (priceLabel != null) {
            Text(
                text = priceLabel,
                color = if (rowPrice.isFree) Palette.accent else Palette.textSoft,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
        }
        if (onShortcut != null) {
            val shortcutLabel = stringResource(R.string.library_add_to_home_screen)
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .tvFocusRing(CircleShape)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = shortcutLabel, onClick = onShortcut),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.AddToHomeScreen,
                    contentDescription = shortcutLabel,
                    tint = Palette.textSoft,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
        }
        Icon(
            imageVector = trailing,
            contentDescription = null,
            tint = Palette.textDim,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun priceText(price: RowPrice): String = when {
    price.isFree -> stringResource(R.string.library_free)
    else -> price.formatted
}

@Composable
internal fun StoreOnlySection(
    model: DetailModel,
    onOpenUrl: (String) -> Unit,
    rowModifier: @Composable () -> Modifier,
) {
    val title = model.title
    val productId = title.xcloud?.let { TitleLauncher.productIdOf(it.raw) ?: it.productId }
        ?.takeIf { it.isNotEmpty() }
    val storeUrl = productId?.let(TitleLauncher::xboxStoreUrl)
    val price = model.xcloudPrice
    if (price == null && storeUrl == null) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.library_get_it_on),
            color = Palette.textDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
        )
        Row(
            modifier = rowModifier()
                .fillMaxWidth()
                .tvFocusRing(RowShape)
                .clip(RowShape)
                .background(Palette.surface)
                .then(
                    if (storeUrl != null) {
                        Modifier.clickable(role = Role.Button) { onOpenUrl(storeUrl) }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Palette.Provider.xbox),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "X",
                    color = Palette.onAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Xbox Store",
                    color = Palette.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = when {
                    price == null -> stringResource(R.string.library_view_details)
                    price.isFree -> stringResource(R.string.library_free)
                    else -> price.formatted
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = sub,
                        color = if (price?.isFree == true) Palette.accent else Palette.textSoft,
                        fontSize = 12.sp,
                        fontWeight = if (price != null) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (price != null && price.discountPercent > 0 && price.listFormatted.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = price.listFormatted,
                            color = Palette.textDim,
                            fontSize = 11.sp,
                            textDecoration = TextDecoration.LineThrough,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "-${price.discountPercent}%",
                            color = Palette.onAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Palette.accent)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            if (storeUrl != null) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Palette.textDim,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
