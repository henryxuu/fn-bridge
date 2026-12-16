package com.yingqiao.bridge.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.BrowseColors

/** Standard horizontal gutter. Wider than the old 32dp so artwork breathes. */
val PageHorizontalPadding = 40.dp

private val PillShape = RoundedCornerShape(50)
private val MetricChipShape = RoundedCornerShape(18.dp)

/** Vertical gradient that turns the window content into a dark theatre canvas. */
private val CanvasBrush = Brush.verticalGradient(
    0f to AppColors.canvasElevated,
    0.45f to AppColors.background,
    1f to Color(0xFF06080B),
)

private val MistBrush = Brush.verticalGradient(
    0f to Color(0xE6F8F8FA),
    1f to Color(0xDDECEEF1),
)

private val GlassFill @Composable get() = if (BrowseColors.light) BrowseColors.surfaceControl else Color(0x58000000)
private val GlassStroke @Composable get() = if (BrowseColors.light) BrowseColors.border else Color(0x24FFFFFF)

@Composable
fun AppBackdrop(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(if (BrowseColors.light) MistBrush else CanvasBrush),
    ) {
        content()
    }
}

/**
 * Brand lockup: icon + product name + a second line.
 *
 * [subtitle] overrides the second line so the home screen can show the user's own
 * cinema name ("COCEAN 私人影院") instead of the static tagline.
 */
@Composable
fun BrandMark(compact: Boolean = false, subtitle: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(
            painter = painterResource(R.drawable.yq_logo),
            contentDescription = null,
            modifier = Modifier
                .size(if (compact) 42.dp else 46.dp)
                .clip(androidx.compose.foundation.shape.CircleShape),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.width(if (compact) 10.dp else 14.dp))
        Column {
            Text(
                text = stringResource(R.string.app_name),
                color = BrowseColors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = if (compact) 22.sp else 24.sp,
                letterSpacing = (-0.2).sp,
            )
            // Compact headers still show the second line when a subtitle is supplied —
            // that is where the user's own cinema name appears.
            val secondLine = subtitle
            if (secondLine != null) {
                Text(
                    text = secondLine,
                    color = BrowseColors.textSecondary,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = if (compact) 0.4.sp else 2.4.sp,
                )
            }
        }
    }
}

@Composable
fun ScreenTitle(
    title: String,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PageHorizontalPadding, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(
                onClick = onBack,
                size = IconButtonDefaults.Regular,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = GlassFill,
                    contentColor = BrowseColors.textPrimary,
                ),
            ) {
                Glyph(Glyphs.Back, "返回", size = 22.dp)
            }
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = BrowseColors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = BrowseColors.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions()
        }
    }
}

@Composable
fun SectionHeader(title: String, subtitle: String = "", onMore: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = PageHorizontalPadding, end = PageHorizontalPadding, top = 26.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = title,
            color = BrowseColors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp,
            letterSpacing = (-0.3).sp,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(
                subtitle,
                color = BrowseColors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        if (onMore != null) {
            Button(
                onClick = onMore,
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    contentColor = BrowseColors.textSecondary,
                ),
            ) {
                Text(
                    stringResource(R.string.common_btn_view_all),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * Neutral glass chip. The tint only colours the text, so a screen never shows
 * several saturated capsules at once.
 */
@Composable
fun Pill(
    text: String,
    color: Color = BrowseColors.textSecondary,
    solidDark: Boolean = false,
) {
    Box(
        Modifier
            .background(if (solidDark) Color(0x99000000) else GlassFill, PillShape)
            .border(1.dp, GlassStroke, PillShape)
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            color = if (solidDark) color else BrowseColors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
        )
    }
}

@Composable
fun MetricChip(label: String, value: String) {
    Column(
        Modifier
            .clip(MetricChipShape)
            .background(GlassFill)
            .border(1.dp, GlassStroke, MetricChipShape)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Text(
            value,
            color = BrowseColors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
        )
        Spacer(Modifier.height(3.dp))
        Text(label, color = BrowseColors.textSecondary, fontSize = 12.sp)
    }
}

@Composable
fun LoadingState(message: String = stringResource(R.string.common_loading)) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(18.dp))
        Text(message, color = BrowseColors.textSecondary, fontSize = 14.sp)
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 64.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            stringResource(R.string.common_error_title),
            color = BrowseColors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 28.sp,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(message, color = BrowseColors.textSecondary, fontSize = 14.sp)
        if (onRetry != null) {
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onRetry,
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrowseColors.brandBlue,
                    contentColor = BrowseColors.onAccent,
                ),
            ) {
                Text(
                    stringResource(R.string.common_btn_retry),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
fun EmptyState(message: String, hint: String = "") {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 64.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            message,
            color = BrowseColors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp,
            letterSpacing = (-0.2).sp,
        )
        if (hint.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(hint, color = BrowseColors.textSecondary, fontSize = 14.sp)
        }
    }
}

@Composable
fun GlyphAction(
    symbol: String,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    size: Int = 22,
    tint: Color = BrowseColors.textPrimary,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        size = IconButtonDefaults.Regular,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Transparent,
            contentColor = tint,
        ),
    ) {
        Glyph(symbol, label, size = size.dp)
    }
}

@Composable
fun PrimaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = BrowseColors.brandBlue,
            contentColor = BrowseColors.onAccent,
        ),
        leadingIcon = leading,
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SoftAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = BrowseColors.surfaceElevated,
            contentColor = BrowseColors.textPrimary,
        ),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun IconFromPainter(painter: Painter, description: String?, modifier: Modifier = Modifier) {
    Icon(painter = painter, contentDescription = description, modifier = modifier)
}
