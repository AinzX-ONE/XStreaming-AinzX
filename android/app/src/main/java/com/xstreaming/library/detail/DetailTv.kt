@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)

package com.xstreaming.library.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.library.RoundIconButton

/** The focus handles the TV layout wires together; the screen keeps them so it can move focus on open and from Play. */
internal class TvFocusMap {
    val back = FocusRequester()
    val play = FocusRequester()
    val save = FocusRequester()
    val other = FocusRequester()

    /** First row of the provider list (or of the store rows). */
    val firstProvider = FocusRequester()
}

/**
 * The TV layout: the slideshow fills the screen behind a dark fade, with the title, price, ratings,
 * description and buttons in a left panel. Features, facts and the provider list sit below,
 * reached by scrolling.
 *
 * D-pad order is explicit instead of left to the geometric search: Back, then the buttons top to
 * bottom (Play, favourite, Other ways), then the provider rows (up / down). Nothing else takes focus.
 */
@Composable
internal fun DetailTv(
    model: DetailModel,
    actions: DetailActions,
    focus: TvFocusMap,
    trace: FocusTrace?,
    providerAnchor: BringIntoViewRequester,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val save = saveVisual(model.owned, model.saveOn)
    val hasPlay = !model.storeOnly
    // Buttons from top to bottom; each one's neighbours follow from this list.
    val buttons = listOfNotNull(focus.play.takeIf { hasPlay }, focus.save, focus.other.takeIf { hasPlay })
    // Where Down goes from the last button, and Up from the first provider row.
    fun belowButtons(): FocusRequester = focus.firstProvider
    fun aboveProviders(): FocusRequester = buttons.last()

    fun Modifier.buttonFocus(self: FocusRequester, name: String): Modifier {
        val i = buttons.indexOf(self)
        return this
            .focusRequester(self)
            .focusProperties {
                up = buttons.getOrNull(i - 1) ?: focus.back
                down = buttons.getOrNull(i + 1) ?: belowButtons()
                left = FocusRequester.Cancel
                right = FocusRequester.Cancel
            }
            .traceFocus(trace, name)
    }

    BoxWithConstraints(modifier.fillMaxSize().background(Palette.bg)) {
        val screenHeight = maxHeight
        DetailHero(
            items = model.media,
            fallbackUrl = model.artUrl,
            trailerUrl = model.trailerUrl,
            index = model.heroIndex,
            userTouched = model.userTouched,
            isTv = true,
            showSegments = false,
            onIndexChange = actions.onHeroIndex,
            onUserTouch = actions.onUserTouch,
            onOpen = actions.onOpenViewer,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to Palette.bg.copy(alpha = 0.94f), 0.5f to Palette.bg.copy(alpha = 0.72f), 1f to Color.Transparent),
            ),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Palette.bg.copy(alpha = 0.85f))))

        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Box(Modifier.fillMaxWidth().heightIn(min = screenHeight)) {
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .widthIn(max = 520.dp)
                        .padding(start = 48.dp, top = 28.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RoundIconButton(
                        icon = Icons.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.library_close),
                        onClick = actions.onBack,
                        modifier = Modifier
                            .focusRequester(focus.back)
                            .focusProperties {
                                down = buttons.firstOrNull() ?: belowButtons()
                                up = FocusRequester.Cancel
                                left = FocusRequester.Cancel
                                right = FocusRequester.Cancel
                            }
                            .traceFocus(trace, "back"),
                        background = Palette.scrim.copy(alpha = 0.6f),
                        size = 44.dp,
                    )
                    Text(
                        model.title.title,
                        color = Palette.text,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    model.genresLine?.let {
                        Text(it, color = Palette.textSoft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    PriceBarRow(model.priceBar)
                    RatingChips(model.chips)
                    model.gfnAccess?.let { GfnAccessSection(it) }
                    model.texts.description?.let {
                        DescriptionBlock(text = it, expanded = false, collapsedLines = 3, onToggle = null)
                    }
                    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasPlay) {
                            DetailButton(
                                label = stringResource(R.string.detail_play),
                                onClick = actions.onPlay,
                                icon = Icons.Filled.PlayArrow,
                                primary = true,
                                modifier = Modifier.fillMaxWidth().buttonFocus(focus.play, "play"),
                            )
                        }
                        DetailButton(
                            label = stringResource(save.labelRes),
                            onClick = actions.onSave,
                            icon = save.icon,
                            tint = save.tint,
                            modifier = Modifier.fillMaxWidth().buttonFocus(focus.save, "save"),
                        )
                        if (hasPlay) {
                            DetailButton(
                                label = stringResource(R.string.detail_other_ways),
                                onClick = actions.onOtherWays,
                                modifier = Modifier.fillMaxWidth().buttonFocus(focus.other, "other-ways"),
                            )
                        }
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Palette.bg.copy(alpha = 0.94f))
                    .padding(horizontal = 48.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (model.features.isNotEmpty()) {
                    SectionLabel(stringResource(R.string.detail_features))
                    FeatureChips(model.features, Modifier.widthIn(max = 900.dp))
                }
                // The panel above cuts the description at three lines and nothing there takes focus: the rest is here.
                model.texts.description?.takeIf { it.length > 160 }?.let {
                    DescriptionBlock(text = it, expanded = true, collapsedLines = 3, onToggle = null, modifier = Modifier.widthIn(max = 900.dp))
                }
                InfoGrid(model.texts)
                ProviderSection(
                    model = model.providers,
                    actions = actions.providers,
                    firstRow = Modifier
                        .focusRequester(focus.firstProvider)
                        .focusProperties { up = aboveProviders() },
                    rowTrace = { name -> Modifier.traceFocus(trace, name).bringIntoViewOnFocus() },
                    modifier = Modifier.widthIn(max = 900.dp).bringIntoViewRequester(providerAnchor),
                )
            }
        }
    }
}
