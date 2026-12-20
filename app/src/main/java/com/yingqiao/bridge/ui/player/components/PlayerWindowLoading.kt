package com.yingqiao.bridge.ui.player.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.formatDuration
import com.yingqiao.bridge.ui.theme.AppColors

/** Cancelled automatically if the backend is attached before the indicator is due. */
@Composable
internal fun showPreparation(error: String?): Boolean {
    var slow by remember(error) { mutableStateOf(false) }
    LaunchedEffect(error) {
        if (error == null) {
            delay(500)
            slow = true
        }
    }
    return error != null || slow
}

@Composable
internal fun PlayerWindowLoading(
    error: String?, onExit: () -> Unit, onRetryAudio: (() -> Unit)? = null, onRetryOnline: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        if (showPreparation(error)) PreparationContent(error, onExit, onRetryAudio, onRetryOnline)
    }
}

@Composable
internal fun PreparationContent(
    error: String?, onExit: () -> Unit, onRetryAudio: (() -> Unit)? = null, onRetryOnline: (() -> Unit)? = null,
) {
    val controller = com.yingqiao.bridge.platform.AppGraph.playerController
    val conflict by controller.resumePrompt.collectAsState()
    conflict?.let { pair ->
        Column(Modifier.width(490.dp).clip(RoundedCornerShape(16.dp))
            .background(AppColors.surface.copy(alpha = 0.96f)).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("选择续播位置", color = AppColors.textPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PreparationButton("头显  " + formatDuration(pair.mark.local), false) { controller.chooseResume(pair, true) }
                PreparationButton("飞牛  " + formatDuration(pair.remote), false) { controller.chooseResume(pair, false) }
            }
            PreparationButton("取消", false, onExit)
        }
        return
    }
    val panel = if (error == null) Modifier else Modifier.width(500.dp)
        .clip(RoundedCornerShape(16.dp))
        .background(AppColors.surface.copy(alpha = 0.96f))
        .border(1.dp, AppColors.border, RoundedCornerShape(16.dp))
        .padding(30.dp)
    Column(panel, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (error == null) {
            CircularProgressIndicator()
        } else {
            Text("播放失败", color = AppColors.danger, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.height(8.dp))
            Text(error, color = AppColors.textPrimary,
                fontSize = 16.sp, textAlign = TextAlign.Center, maxLines = 5)
        }
        // A short preparation should never flash a button over the first frame.
        var delayedCancel by remember(error) { mutableStateOf(false) }
        LaunchedEffect(error) {
            if (error == null) {
                delay(1_500)
                delayedCancel = true
            }
        }
        Spacer(Modifier.height(22.dp))
        if (error == null && !delayedCancel) {
            Spacer(Modifier.height(52.dp))
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val retry = (onRetryAudio ?: onRetryOnline)?.takeIf { error != null }
            if (retry != null) PreparationButton(if (onRetryAudio != null) "切换音轨" else "在线播放", true, retry)
            PreparationButton(
                stringResource(if (error == null) R.string.player_btn_cancel_playback else R.string.home_back),
                error != null && retry == null, onExit,
            )
        }
    }
}

@Composable
private fun PreparationButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) AppColors.brandBlue else AppColors.surface,
            contentColor = if (primary) AppColors.onAccent else AppColors.textPrimary,
        ),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}
