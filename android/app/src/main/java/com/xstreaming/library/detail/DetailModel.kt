package com.xstreaming.library.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.tvFocusBold

/** What the title detail layouts draw. Built by the screen from the catalog, the stores and the saved choices. */
internal class DetailModel(
    val title: CatalogTitle,
    val isTv: Boolean,
    /** No provider streams it: the screen shows the stores to buy from instead of Play. */
    val storeOnly: Boolean,
    val owned: Boolean,
    val saveOn: Boolean,
    val media: List<MediaItem>,
    /** The static picture when there are no screenshots. */
    val artUrl: String?,
    /** A muted trailer for the hero (see [TrailerAutoplay]); null when off, metered or there is none. */
    val trailerUrl: String? = null,
    val genresLine: String?,
    val priceBar: PriceBar,
    val chips: List<RatingChip>,
    /** How the GeForce NOW side starts and which plan it needs; null when there is nothing to say. */
    val gfnAccess: GfnAccessInfo? = null,
    val texts: DetailTexts,
    val features: List<String>,
    val providers: ProviderModel,
    val heroIndex: Int,
    val userTouched: Boolean,
    val descriptionExpanded: Boolean,
)

internal class DetailActions(
    val onBack: () -> Unit,
    val onSave: () -> Unit,
    /** Play button: the remembered provider, or the provider list when there is none. */
    val onPlay: () -> Unit,
    /** "Other ways": the provider list. */
    val onOtherWays: () -> Unit,
    val onHeroIndex: (Int) -> Unit,
    val onUserTouch: () -> Unit,
    val onOpenViewer: (Int) -> Unit,
    val onToggleDescription: () -> Unit,
    val providers: ProviderActions,
)

/** Icon, label and tint of the favourite / wishlist toggle in its current state. */
internal data class SaveVisual(val icon: ImageVector, val labelRes: Int, val tint: Color)

internal fun saveVisual(owned: Boolean, on: Boolean): SaveVisual = SaveVisual(
    icon = when {
        owned && on -> Icons.Filled.Favorite
        owned -> Icons.Filled.FavoriteBorder
        on -> Icons.Filled.Check
        else -> Icons.Filled.Add
    },
    labelRes = when {
        owned && on -> R.string.library_favorite_remove
        owned -> R.string.library_favorite_add
        on -> R.string.library_wishlist_remove
        else -> R.string.library_wishlist_add
    },
    tint = if (on) Palette.sale else Palette.text,
)

/** A pill button: [primary] is the accent-filled one. Focus state comes from [modifier] chain order, so pass focus modifiers in it. */
@Composable
internal fun DetailButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    tint: Color? = null,
) {
    val shape = RoundedCornerShape(999.dp)
    val content = tint ?: if (primary) Palette.onAccent else Palette.text
    Row(
        modifier
            .tvFocusBold(shape)
            .clip(shape)
            .background(if (primary) Palette.accent else Palette.surfaceHigh)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
        Text(label, color = content, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
