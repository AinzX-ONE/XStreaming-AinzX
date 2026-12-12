package com.xstreaming.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xstreaming.R
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.chart.StorePrice
import com.xstreaming.core.ui.Palette
import com.xstreaming.core.ui.sliderKeys
import com.xstreaming.core.ui.tvFocusBold
import com.xstreaming.core.ui.tvFocusRing
import kotlin.math.roundToInt

/**
 * The Store's Filter sheet (a bottom sheet over the grid): the Game Pass catalog switch, the price
 * ceiling and the rating floor. Favorites and Wishlist stay pills of their own. Changes apply to the grid behind it at once; the button closes the sheet.
 */
@Composable
internal fun LibraryFilterSheet(
    catalog: Boolean,
    onCatalog: (Boolean) -> Unit,
    catalogAvailable: Boolean,
    priceScale: PriceScale,
    pricePosition: Int,
    onPrice: (Int) -> Unit,
    ratingPosition: Int,
    onRating: (Int) -> Unit,
    ratingLoading: Boolean,
    ratingFailed: Boolean,
    playableVisible: Boolean,
    playableOnly: Boolean,
    onPlayableOnly: (Boolean) -> Unit,
    plan: GfnPlan,
    resultCount: Int,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                    .background(Palette.surfaceHigh)
                    // Taps on the sheet must not fall through to the scrim.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 18.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 38.dp, height = 4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Palette.textDim),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.library_filter_title),
                        modifier = Modifier.weight(1f),
                        color = Palette.text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    val resetShape = RoundedCornerShape(8.dp)
                    Text(
                        stringResource(R.string.library_filter_reset),
                        modifier = Modifier
                            .tvFocusBold(resetShape)
                            .clip(resetShape)
                            .clickable(role = Role.Button, onClick = onReset)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        color = Palette.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                SwitchRow(
                    title = stringResource(R.string.library_filter_catalog_only),
                    subtitle = if (catalogAvailable) null else stringResource(R.string.library_filter_catalog_unavailable),
                    subtitleColor = Palette.textDim,
                    checked = catalog,
                    enabled = catalogAvailable,
                    onChange = onCatalog,
                )
                PriceSliderBlock(priceScale, pricePosition, onPrice)
                RatingSliderBlock(ratingPosition, onRating, ratingLoading, ratingFailed)
                if (playableVisible) {
                    SwitchRow(
                        title = stringResource(R.string.library_filter_playable),
                        subtitle = if (plan.known) {
                            stringResource(R.string.library_filter_playable_note, stringResource(gfnPlanNameRes(plan)))
                        } else {
                            stringResource(R.string.library_filter_playable_unknown)
                        },
                        subtitleColor = Palette.textDim,
                        checked = playableOnly && plan.known,
                        enabled = plan.known,
                        onChange = onPlayableOnly,
                    )
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .tvFocusBold(RoundedCornerShape(12.dp)),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Palette.onAccent),
                ) {
                    Text(
                        stringResource(R.string.library_filter_show, resultCount),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    subtitleColor: androidx.compose.ui.graphics.Color = Palette.sale,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .tvFocusRing(shape)
            .clip(shape)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.text, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, color = subtitleColor, fontSize = 11.5.sp)
        }
        Switch(
            checked = checked,
            // The row itself is the toggle (one focus stop, one touch target).
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Palette.accent,
                checkedThumbColor = Palette.onAccent,
                uncheckedTrackColor = Palette.surface,
                uncheckedThumbColor = Palette.textDim,
                uncheckedBorderColor = Palette.outline,
            ),
        )
    }
}

@Composable
private fun PriceSliderBlock(scale: PriceScale, position: Int, onChange: (Int) -> Unit) {
    val limit = scale.limit(position)
    val value = when {
        limit == null -> stringResource(R.string.library_filter_any)
        position == 0 -> stringResource(R.string.library_filter_price_free)
        else -> stringResource(R.string.library_filter_price_max, StorePrice.formatPrice(limit, scale.currency))
    }
    SliderBlock(
        label = stringResource(R.string.library_filter_price),
        value = value,
        position = position,
        max = PriceScale.STEPS,
        onChange = onChange,
        startLabel = stringResource(R.string.library_filter_price_free_end),
        endLabel = stringResource(R.string.library_filter_price_top, StorePrice.formatPrice(scale.top, scale.currency)),
    )
}

@Composable
private fun RatingSliderBlock(position: Int, onChange: (Int) -> Unit, loading: Boolean, failed: Boolean) {
    val tier = RatingFloor.at(position)
    val value = when {
        tier == null -> stringResource(R.string.library_filter_any)
        position == RatingFloor.MAX_POSITION -> ratingTierLabel(tier)
        else -> stringResource(R.string.library_filter_rating_or_better, ratingTierLabel(tier))
    }
    SliderBlock(
        label = stringResource(R.string.library_filter_rating),
        value = value,
        position = position,
        max = RatingFloor.MAX_POSITION,
        onChange = onChange,
        startLabel = stringResource(R.string.library_filter_any),
        endLabel = ratingTierLabel(RatingTier.OVERWHELMINGLY_POSITIVE),
        hint = if (position > 0) {
            stringResource(
                when {
                    loading -> R.string.library_filter_rating_loading
                    failed -> R.string.library_filter_rating_failed
                    else -> R.string.library_filter_rating_note
                },
            )
        } else {
            null
        },
    )
}

@Composable
private fun ratingTierLabel(tier: RatingTier): String = stringResource(
    when (tier) {
        RatingTier.OVERWHELMINGLY_POSITIVE -> R.string.library_rating_overwhelmingly_positive
        RatingTier.VERY_POSITIVE -> R.string.library_rating_very_positive
        RatingTier.POSITIVE -> R.string.library_rating_positive
        RatingTier.MOSTLY_POSITIVE -> R.string.library_rating_mostly_positive
        RatingTier.MIXED -> R.string.library_rating_mixed
        RatingTier.MOSTLY_NEGATIVE -> R.string.library_rating_mostly_negative
        RatingTier.NEGATIVE -> R.string.library_rating_negative
        RatingTier.VERY_NEGATIVE -> R.string.library_rating_very_negative
        RatingTier.OVERWHELMINGLY_NEGATIVE -> R.string.library_rating_overwhelmingly_negative
    },
)

/** A labelled slider over [0, max] whole steps; follows the finger locally and commits on every step. */
@Composable
private fun SliderBlock(
    label: String,
    value: String,
    position: Int,
    max: Int,
    onChange: (Int) -> Unit,
    startLabel: String,
    endLabel: String,
    hint: String? = null,
) {
    var local by remember { mutableStateOf(position.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(position) { if (!dragging) local = position.toFloat() }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(value, color = Palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = local,
            onValueChange = {
                dragging = true
                local = it
                val step = it.roundToInt().coerceIn(0, max)
                if (step != position) onChange(step)
            },
            onValueChangeFinished = { dragging = false },
            valueRange = 0f..max.toFloat(),
            steps = (max - 1).coerceAtLeast(0),
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                // A gamepad or remote moves it one step per press; touch drags as above.
                .sliderKeys { direction ->
                    val next = (position + direction).coerceIn(0, max)
                    local = next.toFloat()
                    if (next != position) onChange(next)
                }
                .tvFocusRing(RoundedCornerShape(8.dp)),
            colors = SliderDefaults.colors(
                thumbColor = Palette.accent,
                activeTrackColor = Palette.accent,
                inactiveTrackColor = Palette.white.copy(alpha = 0.14f),
            ),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(startLabel, modifier = Modifier.weight(1f), color = Palette.textDim, fontSize = 10.5.sp)
            Text(endLabel, color = Palette.textDim, fontSize = 10.5.sp)
        }
        if (hint != null) {
            Spacer(Modifier.height(4.dp))
            Text(hint, color = Palette.textSoft, fontSize = 11.sp)
        }
    }
}

/** The plan's name as GeForce NOW spells it (the same in every language). */
internal fun gfnPlanNameRes(plan: GfnPlan): Int = when (plan) {
    GfnPlan.FREE -> R.string.gfn_plan_free
    GfnPlan.PERFORMANCE -> R.string.gfn_plan_performance
    GfnPlan.ULTIMATE -> R.string.gfn_plan_ultimate
    GfnPlan.UNKNOWN -> R.string.gfn_plan_unknown
}
