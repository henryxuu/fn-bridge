package com.yingqiao.bridge.ui.detail.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.PosterImage
import com.yingqiao.bridge.ui.common.formatDuration
import com.yingqiao.bridge.ui.common.progressFraction
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.BrowseColors

/** Labels on the still always use light ink over a dark scrim, independent of the card below. */
private val EpisodeScrim = Brush.verticalGradient(
    0.35f to Color.Transparent,
    1f to Color(0xE6070B12),
)
private val EpisodeCardShape = RoundedCornerShape(12.dp)

@Composable
internal fun EpisodeCard(
    episode: Episode,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val progress = progressFraction(episode.watchedTs * 1000L, episode.durationSec * 1000L)
    // There is no separate "selected episode" state in DetailUiState, so the
    // card the user is currently inside (it has an unfinished resume point) is
    // the one that gets the brand ring and the lifted surface.
    val isCurrent = episode.watchedTs > 0 && progress < 0.98f
    Column(
        modifier
            .clip(EpisodeCardShape)
            .background(if (isCurrent) BrowseColors.surfaceElevated else BrowseColors.surface)
            .border(
                width = if (isCurrent) 2.dp else 1.dp,
                color = if (isCurrent) BrowseColors.brandBlue else BrowseColors.border,
                shape = EpisodeCardShape,
            )
            .spatialHoverEffect()
            .clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
        ) {
            PosterImage(
                path = episode.poster,
                title = episode.title,
                modifier = Modifier.fillMaxSize(),
                targetWidthPx = 480,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(EpisodeScrim),
            )
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.60f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(Glyphs.Play, "播放", size = 16.dp, color = AppColors.textPrimary)
            }
            if (episode.durationSec > 0) {
                Text(
                    text = formatDuration(episode.durationSec),
                    color = AppColors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.18f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress)
                            .height(3.dp)
                            .background(AppColors.brandBlue),
                    )
                }
            }
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = if (episode.episodeNumber > 0) {
                    stringResource(R.string.detail_episode_number, episode.episodeNumber)
                } else {
                    stringResource(R.string.detail_episodes_heading)
                },
                color = BrowseColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = episode.title,
                color = BrowseColors.textSecondary,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
