package com.yingqiao.bridge.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.platform.AppGraph

internal const val POSTER_WIDTH = 400
internal const val BACKDROP_WIDTH = 1536
internal const val STILL_WIDTH = 640

private val covers = listOf(
    Color(0xFF496891), Color(0xFF397379), Color(0xFF716184), Color(0xFF906459),
).map { Brush.linearGradient(listOf(it, Color(0xFF182538))) }

/** The caller owns the card outline, so neither a second clip nor a fade layer is needed. */
@Composable
fun PosterImage(
    path: String,
    title: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showTitleFallback: Boolean = true,
    targetWidthPx: Int = POSTER_WIDTH,
    // Non-null only on landscape surfaces. If a still fails, show the uncropped poster.
    landscapeFallback: String? = null,
) {
    val loader = AppGraph.posters
    val request = remember(path, targetWidthPx) { PosterRequest(path, targetWidthPx) }
    var bitmap by remember(loader, request, landscapeFallback) { mutableStateOf(loader?.cached(request)) }
    val image = bitmap
    if (image != null) {
        val pixels = remember(image) { image.asImageBitmap() }
        if (landscapeFallback != null && image.width < image.height) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Image(pixels, null, Modifier.matchParentSize().blur(24.dp), contentScale = ContentScale.Crop)
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.22f)))
                Image(pixels, title, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
            }
            return
        }
        Image(
            bitmap = pixels,
            contentDescription = title,
            modifier = modifier,
            contentScale = contentScale,
        )
        return
    }
    if (loader != null && path.isNotBlank()) {
        LaunchedEffect(loader, request, landscapeFallback) {
            bitmap = loader.load(request) ?: landscapeFallback
                ?.takeIf { it.isNotBlank() && it != path }
                ?.let { loader.load(PosterRequest(it, targetWidthPx)) }
        }
    }
    Box(
        modifier.background(covers[Math.floorMod(title.hashCode(), covers.size)]),
        contentAlignment = Alignment.Center,
    ) {
        if (showTitleFallback) {
            Text(
                text = title,
                modifier = Modifier.padding(horizontal = 14.dp),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
