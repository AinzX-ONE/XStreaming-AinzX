package com.xstreaming.library.detail

import com.xstreaming.library.GamePassColor
import com.xstreaming.library.gfnPlanNameRes
import com.xstreaming.catalog.GfnTier
import com.xstreaming.catalog.GfnPlayType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.tvFocusBold

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = Palette.textDim,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp,
        modifier = modifier.padding(top = 6.dp),
    )
}

/** A small rounded label (rating, Game Pass, feature). */
@Composable
internal fun DetailChip(text: String, color: Color = Palette.textSoft, background: Color = Palette.surfaceHigh) {
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .background(background, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** The store price, with the sale's original price and percent, and the Game Pass chip. */
@Composable
internal fun PriceBarRow(bar: PriceBar, modifier: Modifier = Modifier) {
    if (bar.isEmpty) return
    WrapRow(
        modifier,
        horizontalSpacing = 8.dp,
        verticalSpacing = 6.dp,
    ) {
        val sale = bar.discountPercent != null
        if (bar.free) {
            Text(
                stringResource(R.string.detail_free),
                color = Palette.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        bar.current?.let {
            Text(
                it,
                color = if (sale) Palette.sale else Palette.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        bar.original?.let {
            Text(
                it,
                color = Palette.textDim,
                fontSize = 13.sp,
                textDecoration = TextDecoration.LineThrough,
            )
        }
        bar.discountPercent?.let {
            DetailChip("-$it%", color = Palette.onSale, background = Palette.sale)
        }
        if (bar.gamePass) {
            DetailChip(
                stringResource(R.string.library_included_game_pass),
                color = GamePassColor,
                background = GamePassColor.copy(alpha = 0.16f),
            )
        }
    }
}

@Composable
internal fun RatingChips(chips: List<RatingChip>, modifier: Modifier = Modifier) {
    if (chips.isEmpty()) return
    WrapRow(
        modifier,
        horizontalSpacing = 8.dp,
        verticalSpacing = 6.dp,
    ) {
        chips.forEach { chip ->
            val tone = when (chip.tone) {
                RatingChip.Tone.Positive -> Palette.success
                RatingChip.Tone.Mixed -> Palette.warning
                RatingChip.Tone.Negative -> Palette.danger
                RatingChip.Tone.Neutral -> when (chip.kind) {
                    RatingChip.Kind.Xbox -> Palette.warning
                    else -> Palette.textSoft
                }
            }
            DetailChip(chip.text, color = tone, background = tone.copy(alpha = 0.14f))
        }
    }
}

/**
 * The description: [collapsedLines] lines, with a Show more toggle on the phone ([onToggle] non-null).
 * On TV nothing here takes focus, so the text is simply cut off.
 */
@Composable
internal fun DescriptionBlock(
    text: String,
    expanded: Boolean,
    collapsedLines: Int,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            text,
            color = Palette.textSoft,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (onToggle != null) {
            Text(
                stringResource(if (expanded) R.string.library_collapse else R.string.library_expand),
                color = Palette.accent,
                fontSize = 13.sp,
                modifier = Modifier
                    .tvFocusBold(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun FeatureChips(ids: List<String>, modifier: Modifier = Modifier) {
    val known = remember(ids) { DetailFeatures.known(ids) }
    if (known.isEmpty()) return
    WrapRow(
        modifier,
        horizontalSpacing = 8.dp,
        verticalSpacing = 8.dp,
    ) {
        known.forEach { id ->
            DetailFeatures.labelRes(id)?.let { DetailChip(stringResource(it)) }
        }
    }
}

/** Developer / publisher / release date side by side. */
@Composable
internal fun InfoGrid(texts: DetailTexts, modifier: Modifier = Modifier) {
    if (!texts.hasInfo) return
        WrapRow(
        modifier,
        horizontalSpacing = 28.dp,
        verticalSpacing = 10.dp,
    ) {
        texts.developer?.let { InfoCell(stringResource(R.string.library_developer), it) }
        texts.publisher?.let { InfoCell(stringResource(R.string.library_publisher), it) }
        texts.releaseDate?.let { InfoCell(stringResource(R.string.detail_release_date), DetailDates.format(it)) }
    }
}

@Composable
private fun InfoCell(label: String, value: String) {
    Column {
        Text(label, color = Palette.textDim, fontSize = 12.sp)
        Text(value, color = Palette.text, fontSize = 14.sp)
    }
}

/**
 * Children side by side, wrapping onto a new line when the next one does not fit; each line's
 * children are centred vertically. (The foundation FlowRow of this Compose version is too limited.)
 */
@Composable
internal fun WrapRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val hGap = horizontalSpacing.roundToPx()
        val vGap = verticalSpacing.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val maxWidth = constraints.maxWidth
        val lines = mutableListOf<MutableList<Placeable>>()
        var line = mutableListOf<Placeable>()
        var lineWidth = 0
        for (p in placeables) {
            val needed = if (line.isEmpty()) p.width else lineWidth + hGap + p.width
            if (line.isNotEmpty() && needed > maxWidth) {
                lines += line
                line = mutableListOf()
                lineWidth = 0
            }
            lineWidth = if (line.isEmpty()) p.width else lineWidth + hGap + p.width
            line += p
        }
        if (line.isNotEmpty()) lines += line
        val lineHeights = lines.map { l -> l.maxOf { it.height } }
        val height = lineHeights.sum() + vGap * (lines.size - 1).coerceAtLeast(0)
        layout(maxWidth.coerceAtLeast(0), height.coerceIn(constraints.minHeight, constraints.maxHeight.coerceAtLeast(constraints.minHeight))) {
            var y = 0
            lines.forEachIndexed { i, l ->
                var x = 0
                for (p in l) {
                    p.placeRelative(x, y + (lineHeights[i] - p.height) / 2)
                    x += p.width + hGap
                }
                y += lineHeights[i] + vGap
            }
        }
    }
}

/** A chip with a small leading icon (the premium lock). */
@Composable
internal fun DetailIconChip(text: String, icon: ImageVector, color: Color) {
    Row(
        Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * GeForce NOW: Install to Play / Ready to Play, the paid plan it needs (a gold chip), one short
 * line about how it starts, and a warning when the account's plan is known and too low.
 */
@Composable
internal fun GfnAccessSection(info: GfnAccessInfo, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
            when (info.playType) {
                GfnPlayType.INSTALL_TO_PLAY ->
                    DetailChip(stringResource(R.string.detail_gfn_install_to_play), Palette.accent, Palette.accent.copy(alpha = 0.14f))
                GfnPlayType.READY_TO_PLAY ->
                    DetailChip(stringResource(R.string.detail_gfn_ready_to_play), Palette.Provider.gfn, Palette.Provider.gfn.copy(alpha = 0.14f))
                null -> Unit
            }
            info.tier?.takeIf { it.premium }?.let { tier ->
                DetailIconChip(
                    stringResource(R.string.detail_gfn_tier_chip, stringResource(gfnTierNameRes(tier))),
                    Icons.Filled.Lock,
                    Palette.warning,
                )
            }
        }
        when (info.playType) {
            GfnPlayType.INSTALL_TO_PLAY -> Text(stringResource(R.string.detail_gfn_install_note), color = Palette.textSoft, fontSize = 12.5.sp)
            GfnPlayType.READY_TO_PLAY -> Text(stringResource(R.string.detail_gfn_ready_note), color = Palette.textSoft, fontSize = 12.5.sp)
            null -> Unit
        }
        info.missing?.let { missing ->
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, Palette.warning.copy(alpha = 0.6f), shape)
                    .background(Palette.warning.copy(alpha = 0.1f), shape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    stringResource(R.string.detail_gfn_plan_required, stringResource(gfnTierNameRes(missing))),
                    color = Palette.warning,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.detail_gfn_current_plan, stringResource(gfnPlanNameRes(info.plan))),
                    color = Palette.textSoft,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

private fun gfnTierNameRes(tier: GfnTier): Int = when (tier) {
    GfnTier.FREE -> R.string.gfn_plan_free
    GfnTier.PERFORMANCE -> R.string.gfn_plan_performance
    GfnTier.ULTIMATE -> R.string.gfn_plan_ultimate
}
