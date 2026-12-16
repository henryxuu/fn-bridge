package com.yingqiao.bridge.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * FN Bridge · 石墨黑 × 钛银白（规范 v0.1）
 *
 * 原则：让影片保留色彩，界面保持中性。石墨黑承托文字，钛银白只标识主操作与当前选择。
 * 海报、视频与 HDR 画面保持原有色彩，不用海报主色给 UI 染色。
 *
 * 属性名沿用旧名以减少改动面；语义见每行注释。
 */
object AppColors {
    // ── 钛银白 Accent：主操作与选中项，仅小面积使用 ─────────────────────────
    val brandBlue = Color(0xFFE6E6E9)      // Accent
    val brandBlueLight = Color(0xFFF0F0F2) // Accent 高亮（悬停/按下）
    val brandGlow = Color(0xFFE6E6E9)
    val brandCyan = Color(0xFFC5C5CB)
    /** 银白底上的文字、图标、选中标记。 */
    val onAccent = Color(0xFF151517)

    // ── 石墨黑 Surface：片库、控件与浮层底色 ────────────────────────────────
    /** 片库与详情面板：#18181B / 78%（已含 alpha）。 */
    val background = Color(0xC718181B)
    val canvasElevated = Color(0x9918181B)
    /** 播放控制条：#18181B / 84%。 */
    val surface = Color(0xD618181B)
    /** 音轨、字幕菜单：#18181B / 92%。 */
    val surfaceElevated = Color(0xEB18181B)
    val surfaceSubtle = Color(0x33FFFFFF)
    val surfaceControl = Color(0x1FFFFFFF)
    val surfaceHover = Color(0x1AFFFFFF)

    // ── 文本 ───────────────────────────────────────────────────────────────
    /** 雪白：片名、主要图标、时间、字幕、已播轨道。 */
    val textPrimary = Color(0xFFF5F5F7)
    /** 雾银：年份、时长、文件信息、音轨说明。 */
    val textSecondary = Color(0xFFC5C5CB)
    /** 中灰：未播轨道等低权信息，不用于正文。 */
    val textTertiary = Color(0xFF8B8B92)

    // ── 语义色：只用于图标与关键短语 ───────────────────────────────────────
    val success = Color(0xFFB8E6C8)
    /** 浅琥珀：缓冲异常、连接不稳。 */
    val warning = Color(0xFFFFD293)
    /** 柔红：登录失败、文件不可读、播放失败。 */
    val danger = Color(0xFFFFAAA4)

    // ── 分隔与遮罩 ─────────────────────────────────────────────────────────
    val scrim = Color(0xB3000000)
    /** 装饰分隔线：#FFFFFF / 12%，不能作为唯一控件边界。 */
    val border = Color(0x1FFFFFFF)
    val divider = Color(0x1FFFFFFF)
    val heroOverlay = Color(0xFF0B0B0D)
    val transparent = Color.Transparent

    /** 自绘浮层玻璃（见 Glass.kt 的层级映射）。 */
    val glass = Color(0xD618181B)
    val glassStrong = Color(0xEB18181B)

    /** 字幕衬底：#000000 / 72%，仅覆盖字幕区域。 */
    val subtitleBackdrop = Color(0xB8000000)
}
