package com.yingqiao.bridge.ui.about

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.theme.BrowseColors
import com.yingqiao.bridge.ui.theme.menuSurface
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect

@Composable
fun AboutOverlay(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    val expanded = remember { androidx.compose.runtime.mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(BrowseColors.scrim).clickable(onClick = onDismiss))

        Column(Modifier.padding(18.dp).widthIn(max = 720.dp).fillMaxWidth()
            .menuSurface()
            .clickable(enabled = false) {}.padding(24.dp)) {
            Text(if (expanded.value) "开源许可与源码" else "关于 FN Bridge", fontSize = 23.sp,
                fontWeight = FontWeight.SemiBold, color = BrowseColors.textPrimary)
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (!expanded.value) {
                    AboutText("FN Bridge  V$version  ·  PICO Space Pro")
                    AboutText("独立第三方飞牛影视客户端，与飞牛、PICO 及上游项目无官方隶属关系。")
                    AboutText("基于 QiaoKes/fntv-electron 和明玄子移植的 FNTV-PSP。\nCopyright (c) 2025 Tag mig hånden")
                    AboutText(stringResource(R.string.about_license_summary))
                    AboutAction("开源许可与源码  ›") { expanded.value = true }
                } else {
                    AboutText(stringResource(R.string.login_license_header).trim())
                    AboutText("FN Bridge 维护者于 2026-12-15 至 2026-12-16 更新了品牌、登录、媒体库、离线缓存与窗口播放，重构了沉浸影院，加入《光环之外》本机演示。")
                    AboutText("2026-12-17 精简播放引擎和安装包，保留原生立体播放，增加本机解码器信息。历版组件的来源与许可见源码仓库的 LICENSING.md。")
                    AboutText("项目公开源码与构建说明\nhttps://github.com/henryxuu/fn-bridge")
                    AboutText("Jellyfin Media3 FFmpeg Decoder 1.6.1+1 · GPLv3\nhttps://github.com/jellyfin/jellyfin-androidx-media/tree/v1.6.1+1")
                    AboutText("AndroidX Media3 1.7.1、OkHttp 4.12.0 和 PICO Spatial SDK 等组件适用各自的许可条款。")
                    Text("GNU GPL 第 3 版", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = BrowseColors.textPrimary)
                    val license = remember {
                        runCatching { context.assets.open("licenses/GPL-3.0.txt").bufferedReader().use { it.readText() } }
                            .getOrNull()?.takeIf { it.isNotBlank() }
                            ?: "读取许可失败，请检查安装包。https://www.gnu.org/licenses/gpl-3.0.html"
                    }
                    license.chunkedByParagraph().forEach { AboutText(it) }
                }
            }
            Spacer(Modifier.height(8.dp))
            AboutAction(if (expanded.value) "返回" else "关闭") {
                if (expanded.value) expanded.value = false else onDismiss()
            }
        }
    }
}

private fun String.chunkedByParagraph() = split("\n\n").chunked(8).map { it.joinToString("\n\n") }

@Composable
private fun AboutText(value: String) {
    Text(value, fontSize = 15.sp, lineHeight = 23.sp, color = BrowseColors.textSecondary,
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp))
}

@Composable
private fun AboutAction(label: String, action: () -> Unit) {
    Text(label, fontSize = 16.sp, color = BrowseColors.textPrimary,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(BrowseColors.surfaceControl)
            .spatialHoverEffect().clickable(onClick = action).padding(horizontal = 18.dp, vertical = 13.dp))
}
