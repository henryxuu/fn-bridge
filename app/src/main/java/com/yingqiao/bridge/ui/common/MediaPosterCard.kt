package com.yingqiao.bridge.ui.common

import androidx.compose.foundation.background
import com.pico.spatial.ui.foundation.hover.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.yingqiao.bridge.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.data.download.episodeLabel
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.ui.theme.BrowseColors

internal val LocalSavedMovies = staticCompositionLocalOf<Set<String>> { emptySet() }

// Use the compositor's private hover state. On a light canvas the default
// opaque white highlight obscures a dark scene, especially on the wide hero.
internal fun Modifier.artworkHover(): Modifier = spatialHoverEffect { state ->
    val active = state.isActive
    animation(tween(durationMillis = 130)) {
        alpha(if (active) 0.935f else 1f)
    }
}

private val CardShape = RoundedCornerShape(16.dp)
private val PosterShape = RoundedCornerShape(16.dp)

@Composable
fun MediaPosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(226.dp),
    posterHeight: Int? = null,
    showTitle: Boolean = true,
    offlineLabel: String = "",
) {
    val rating = remember(item.voteAverage, item.type) {
        if (item.type == MediaType.DIRECTORY || item.type == MediaType.MEDIA_DB) ""
        else formatRating(item.voteAverage)
    }
    val saved = item.guid in LocalSavedMovies.current
    val episode = offlineLabel.isNotBlank() && item.type == MediaType.EPISODE
    val subtitle = if (episode) item.episodeLabel else formatYear(item.releaseDate)
    Column(
        modifier
            .clip(CardShape)
            .artworkHover()
            .clickable(onClick = onClick),
    ) {
        val posterModifier = if (posterHeight != null) {
            Modifier
                .fillMaxWidth()
                .height(posterHeight.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
        }
        Box(posterModifier.clip(PosterShape)) {
            PosterImage(
                path = item.poster,
                title = item.title,
                modifier = Modifier.fillMaxSize(),
            )
            if (rating.isNotEmpty()) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(12.dp)
                        .background(Color(0xBC15171B), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                        .clearAndSetSemantics { contentDescription = "评分 $rating 分" },
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(R.drawable.ic_yq_rating, size = 15.dp, tint = Color(0xFFF5F5F7))
                    Text(rating, fontSize = 16.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            if (item.watched) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .size(30.dp)
                        .background(Color(0x99000000), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(Glyphs.Check, "已观看", size = 15.dp, color = Color.White)
                }
            }
            val footer = when {
                offlineLabel.isNotBlank() -> offlineLabel
                saved -> "已下载"
                item.type == MediaType.DIRECTORY -> "文件夹"
                item.type == MediaType.TV && item.localNumberOfEpisodes > 0 ->
                    "${item.localNumberOfEpisodes} 集"
                else -> ""
            }
            if (footer.isNotBlank()) {
                Text(
                    text = footer,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .background(Color(0xC01A1D22), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showTitle) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (episode) item.tvTitle.ifBlank { item.title } else item.title,
                color = BrowseColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = BrowseColors.textSecondary,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}
