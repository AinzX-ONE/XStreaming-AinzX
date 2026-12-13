package com.xstreaming.library

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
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

/** A ticket on a 24 x 24 grid: a rounded body with a notch cut out of each side. */
private const val TICKET_PATH = "M4 6h16a1 1 0 0 1 1 1v3a2 2 0 0 0 0 4v3a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-3a2 2 0 0 0 0-4V7a1 1 0 0 1 1-1z"

/** The three perforation dashes of the ticket (x = 14.5, from y to y). */
private val TICKET_DASHES = listOf(7.5f to 9.1f, 11.2f to 12.8f, 14.9f to 16.5f)

/**
 * The mark after the Xbox badge for a title included with Game Pass (LibraryView's CatalogMark): a
 * ticket on a cyan square, so it reads differently from the Xbox green "X" next to it.
 */
@Composable
internal fun GamePassMark(label: String, size: Dp = 18.dp) {
    val ticket = remember { PathParser().parsePathString(TICKET_PATH).toPath() }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .background(GamePassColor)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.68f)) {
            val unit = this.size.minDimension / 24f
            scale(unit, unit, pivot = Offset.Zero) {
                drawPath(ticket, Palette.onAccent)
                // Cut-outs: the perforation is the badge colour drawn over the ticket.
                TICKET_DASHES.forEach { (from, to) ->
                    drawLine(GamePassColor, Offset(14.5f, from), Offset(14.5f, to), strokeWidth = 1.5f, cap = StrokeCap.Round)
                }
            }
        }
    }
}

/** The Game Pass colour: not the Xbox / GeForce NOW greens, the lock's gold or the sale pink. */
internal val GamePassColor = Palette.info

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
