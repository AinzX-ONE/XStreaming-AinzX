package com.xstreaming.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.StreamProvider
import com.xstreaming.core.ui.tvFocusBold
import com.xstreaming.core.ui.tvFocusRing

/** Dim fill for a provider a title is listed on but not owned on (LibraryView's DIM_BADGE_BG). */
internal val DimBadgeBg = Palette.text.copy(alpha = 0.3f)

/** "-NN%" on a card's top-right corner, in the colour of the service the discount is on. */
@Composable
internal fun SaleBadge(sale: Sale, big: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (big) 6.dp else 5.dp))
            .background(
                Palette.saleBadge(
                    when (sale.provider) {
                        SaleProvider.XBOX -> StreamProvider.XBOX
                        SaleProvider.GFN -> StreamProvider.GFN
                        null -> null
                    },
                ),
            )
            .padding(horizontal = if (big) 7.dp else 5.dp, vertical = 2.dp),
    ) {
        Text(
            text = "-${sale.percent}%",
            color = Palette.onAccent,
            fontSize = if (big) 12.sp else 10.sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}

/** The mark after the Xbox badge for a title included with Game Pass (LibraryView's CatalogMark). */
@Composable
internal fun GamePassMark(label: String, size: Dp = 18.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .background(Palette.Provider.xbox)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "GP",
            color = Palette.white,
            fontSize = (size.value * 0.45f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** A round icon-only button with a TV focus ring. */
@Composable
internal fun RoundIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Palette.text,
    background: Color = Palette.surfaceHigh,
    size: Dp = 36.dp,
) {
    Box(
        modifier = modifier
            .tvFocusRing(CircleShape)
            .sizeIn(minWidth = size, minHeight = size)
            .clip(CircleShape)
            .background(background)
            .clickable(role = Role.Button, onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(size * 0.55f))
    }
}

/** The square "X" / "N" provider mark: lit in the service colour when owned there, dimmed otherwise. */
/** A gold lock for a GeForce NOW title that needs a paid plan (one look for every paid plan). */
@Composable
internal fun PremiumLockBadge(size: Dp = 18.dp) {
    val label = stringResource(R.string.library_premium_badge)
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .background(Palette.warning)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = Palette.onAccent, modifier = Modifier.size(size * 0.62f))
    }
}

@Composable
internal fun ProviderBadge(
    letter: String,
    color: Color,
    owned: Boolean,
    size: Dp = 18.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .background(if (owned) color else DimBadgeBg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letter,
            color = if (owned) Palette.white else Palette.textSoft,
            fontSize = (size.value * 0.6f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
