@file:OptIn(ExperimentalFoundationApi::class)

package com.xstreaming.library.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.library.RoundIconButton

/**
 * The phone layout, top to bottom: slideshow hero (title over its fade), price, ratings, description,
 * screenshots, features, facts, then the provider list; Play and Other ways stay pinned at the bottom.
 */
@Composable
internal fun DetailPhone(
    model: DetailModel,
    actions: DetailActions,
    providerAnchor: BringIntoViewRequester,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val save = saveVisual(model.owned, model.saveOn)
    Box(modifier.fillMaxSize().background(Palette.bg)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            DetailHero(
                items = model.media,
                fallbackUrl = model.artUrl,
            trailerUrl = model.trailerUrl,
                index = model.heroIndex,
                userTouched = model.userTouched,
                isTv = false,
                showSegments = true,
                onIndexChange = actions.onHeroIndex,
                onUserTouch = actions.onUserTouch,
                onOpen = actions.onOpenViewer,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            ) {
                Box(Modifier.fillMaxSize().heroFade())
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        model.title.title,
                        color = Palette.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    model.genresLine?.let {
                        Text(it, color = Palette.textSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Spacer(Modifier.height(0.dp))
                PriceBarRow(model.priceBar)
                RatingChips(model.chips)
                model.gfnAccess?.let { GfnAccessSection(it) }
                model.texts.description?.let {
                    DescriptionBlock(
                        text = it,
                        expanded = model.descriptionExpanded,
                        collapsedLines = 3,
                        onToggle = actions.onToggleDescription,
                    )
                }
                if (model.features.isNotEmpty()) {
                    SectionLabel(stringResource(R.string.detail_features))
                    FeatureChips(model.features)
                }
                InfoGrid(model.texts)
                ProviderSection(
                    model = model.providers,
                    actions = actions.providers,
                    firstRow = Modifier,
                    rowTrace = { Modifier },
                    // Scrolling to the list stops short of the pinned Play bar.
                    modifier = Modifier.bringIntoViewRequester(providerAnchor).padding(bottom = if (model.storeOnly) 32.dp else 104.dp),
                )
            }
        }

        RoundIconButton(
            icon = Icons.Filled.ArrowBack,
            contentDescription = stringResource(R.string.library_close),
            onClick = actions.onBack,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 18.dp),
            background = Palette.scrim.copy(alpha = 0.6f),
            size = 40.dp,
        )
        RoundIconButton(
            icon = save.icon,
            contentDescription = stringResource(save.labelRes),
            onClick = actions.onSave,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = 18.dp),
            tint = save.tint,
            background = Palette.scrim.copy(alpha = 0.6f),
            size = 40.dp,
        )

        if (!model.storeOnly) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to Palette.bg.copy(alpha = 0.92f), 1f to Palette.bg))
                    .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DetailButton(
                    label = stringResource(R.string.detail_play),
                    onClick = actions.onPlay,
                    icon = Icons.Filled.PlayArrow,
                    primary = true,
                    modifier = Modifier.weight(1f).testTag("detail-play"),
                )
                DetailButton(
                    label = stringResource(R.string.detail_other_ways),
                    onClick = actions.onOtherWays,
                )
            }
        }
    }
}
