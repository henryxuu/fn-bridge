package com.yingqiao.bridge.ui.home.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.BoxWithConstraints
import com.yingqiao.bridge.ui.common.AppIcon
import androidx.compose.ui.draw.rotate
import com.yingqiao.bridge.ui.theme.GlassShapeSmall
import com.yingqiao.bridge.ui.theme.menuSurface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import com.yingqiao.bridge.platform.AppGraph
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yingqiao.bridge.platform.FnIdLoginActivity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.SpatialPopup
import com.pico.spatial.ui.design.windows.popup.HorizontalPlacement
import com.pico.spatial.ui.design.windows.popup.VerticalPlacement
import com.pico.spatial.ui.design.windows.rememberSpatialPopupPositionProvider
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.BrandMark
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.ui.home.HomeAccount
import com.yingqiao.bridge.ui.home.connectionInfo
import com.yingqiao.bridge.ui.home.HomeTab
import com.yingqiao.bridge.ui.home.PillContainerShape
import com.yingqiao.bridge.ui.theme.BrowseColors

/** Shelf updates do not need to recompose the tabs or account popup. */
@Composable
internal fun HomeHeader(
    selectedTab: HomeTab,
    onTabSelected: (HomeTab) -> Unit,
    refreshing: Boolean,
    account: HomeAccount,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onDemo: () -> Unit,
    onShowAbout: () -> Unit = {},
    selector: (@Composable () -> Unit)? = null,
    search: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    // Keep navigation on the same surface as the artwork. Balanced wings keep
    // its centre fixed when the library tools appear or disappear.
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding)) {
        val compact = maxWidth < 1100.dp
        Column {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (search != null) {
                    BrandMark(compact = true)
                    Box(Modifier.weight(1f).padding(horizontal = 32.dp)) { search() }
                    AccountMenu(account, onLogout, onShowAbout, onRefresh, onDemo)
                } else {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(compact = true)
                        if (!compact && selector != null) {
                            Spacer(Modifier.width(26.dp))
                            selector()
                        }
                    }
                    Row(
                        Modifier.clip(PillContainerShape).background(BrowseColors.surfaceControl)
                            .selectableGroup().padding(5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HomeTab.entries.forEach { tab ->
                            HeaderTab(tab, selectedTab == tab, compact) { onTabSelected(tab) }
                        }
                    }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
                        if (refreshing && !compact && selectedTab == HomeTab.RECOMMENDED) {
                            Text(stringResource(R.string.home_status_refreshing), color = BrowseColors.textSecondary,
                                fontSize = 15.sp)
                        }
                        actions()
                        AccountMenu(account, onLogout, onShowAbout, onRefresh, onDemo)
                    }
                }
            }
            if (compact && selector != null && search == null) {
                Box(Modifier.padding(bottom = 16.dp)) { selector() }
            }
        }
    }
}

private enum class AccountPage { Summary, Connection, Logout }

@Composable
private fun AccountMenu(account: HomeAccount, onLogout: () -> Unit, onShowAbout: () -> Unit, onRefresh: () -> Unit, onDemo: () -> Unit) {
    var page by remember(account) { mutableStateOf<AccountPage?>(null) }
    Box {
        Box(
            Modifier.size(52.dp).clip(CircleShape)
                .background(if (page == null) BrowseColors.surfaceControl else BrowseColors.brandBlue)
                .spatialHoverEffect()
                .clickable(role = Role.Button) { page = if (page == null) AccountPage.Summary else null },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(Glyphs.User, stringResource(R.string.home_account_btn), size = 24.dp,
                color = if (page == null) BrowseColors.textPrimary else BrowseColors.onAccent)
        }
        val current = page ?: return@Box
        SpatialPopup(
            onDismissRequest = { page = null },
            disableMaterialBackground = true,
            cornerRadius = 24.dp,
            defaultMinWidth = 360.dp,
            defaultMinHeight = 0.dp,
            popupPositionProvider = rememberSpatialPopupPositionProvider(
                horizontalPlacement = HorizontalPlacement.alignEnd(),
                verticalPlacement = VerticalPlacement.below(offset = 12.dp),
            ),
        ) {
            Column(
                Modifier.width(360.dp).heightIn(max = 546.dp).menuSurface()
                    .verticalScroll(rememberScrollState()).padding(14.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(52.dp).clip(CircleShape).background(BrowseColors.surfaceControl),
                        contentAlignment = Alignment.Center) {
                        Glyph(Glyphs.User, size = 26.dp, color = BrowseColors.textPrimary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(account.accountName.ifBlank { stringResource(R.string.home_account_fallback) },
                            fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = BrowseColors.textPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(account.serverName.ifBlank { stringResource(R.string.home_account_server_fallback) },
                            fontSize = 15.sp, color = BrowseColors.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                AccountDivider()
                when (current) {
                    AccountPage.Summary -> {
                        val transfers by androidx.compose.runtime.remember { AppGraph.downloadManager.entries }
                            .collectAsStateWithLifecycle()
                        if (transfers.none { it.status == com.yingqiao.bridge.data.download.DownloadStatus.DOWNLOADING ||
                                it.status == com.yingqiao.bridge.data.download.DownloadStatus.QUEUED }) {
                            MenuAction("离线模式") { page = null; AppGraph.enterOffline() }
                        }
                        MenuAction(if (BrowseColors.light) "切换深色外观" else "切换浅色外观") {
                            page = null
                            AppGraph.toggleBrowserAppearance()
                        }
                        MenuAction("刷新片库") { page = null; onRefresh() }
                        MenuAction(stringResource(R.string.home_connection_details)) { page = AccountPage.Connection }
                        MenuAction("本机演示") { page = null; onDemo() }
                        MenuAction(stringResource(R.string.about_entry)) {
                            page = null
                            onShowAbout()
                        }
                        AccountDivider()
                        MenuAction(stringResource(R.string.home_btn_logout), warning = true) {
                            page = AccountPage.Logout
                        }
                    }
                    AccountPage.Connection -> {
                        val connection = remember(account.serverHost) { account.connectionInfo() }
                        val routes = AppGraph.authRepository.routes
                        val link by routes.status.collectAsStateWithLifecycle()
                        ConnectionField("媒体线路", link.label)
                        val issue by routes.issue.collectAsStateWithLifecycle()
                        if (link == com.yingqiao.bridge.data.remote.LinkKind.RELAY) {
                            issue?.let { ConnectionField("直连检测", it.label) }
                        }
                        ConnectionField(stringResource(R.string.home_server_address),
                            connection.address.ifBlank { stringResource(R.string.home_account_host_unknown) })
                        if (connection.protocol.isNotEmpty()) {
                            ConnectionField(stringResource(R.string.home_connection_protocol), connection.protocol)
                        }
                        connection.fnId?.let { ConnectionField("FN ID", it) }
                        if (AppGraph.currentAccount()?.isFnConnect == true) {
                            val checking by routes.checking.collectAsStateWithLifecycle()
                            MenuAction(if (checking) "正在检测安全线路…" else "重新检测线路") {
                                if (!checking) routes.refresh()
                            }
                        }
                        if (AppGraph.debugBuild) {
                            val context = LocalContext.current
                            MenuAction("验证 FN Connect") {
                                page = null
                                context.startActivity(FnIdLoginActivity.checkIntent(context))
                            }
                        }
                        AccountDivider()
                        MenuAction(stringResource(R.string.home_back), back = true) { page = AccountPage.Summary }
                    }
                    AccountPage.Logout -> {
                        Text(stringResource(R.string.home_logout_question), fontSize = 17.sp,
                            color = BrowseColors.textPrimary, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
                        Text(stringResource(R.string.home_logout_hint), fontSize = 14.sp,
                            color = BrowseColors.textSecondary, modifier = Modifier.padding(horizontal = 12.dp))
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ConfirmAction(stringResource(R.string.home_cancel), Modifier.weight(1f), false) {
                                page = AccountPage.Summary
                            }
                            ConfirmAction(stringResource(R.string.home_logout_confirm), Modifier.weight(1f), true) {
                                page = null
                                onLogout()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountDivider() {
    Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(BrowseColors.divider))
}

@Composable
private fun ConnectionField(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, fontSize = 14.sp, color = BrowseColors.textSecondary)
        Text(value, fontSize = 16.sp, lineHeight = 22.sp, color = BrowseColors.textPrimary)
    }
}

@Composable
private fun MenuAction(label: String, warning: Boolean = false, back: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(GlassShapeSmall).spatialHoverEffect()
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back) Glyph(Glyphs.Back, size = 17.dp, color = BrowseColors.textSecondary)
        Text(label, modifier = Modifier.weight(1f), fontSize = 16.sp,
            color = if (warning) BrowseColors.danger else BrowseColors.textPrimary)
        if (!back && !warning) Glyph(Glyphs.Back, modifier = Modifier.rotate(180f), size = 17.dp,
            color = BrowseColors.textSecondary)
    }
}

@Composable
private fun ConfirmAction(label: String, modifier: Modifier, warning: Boolean, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 50.dp).clip(PillContainerShape).background(BrowseColors.surfaceControl)
        .spatialHoverEffect().clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            color = if (warning) BrowseColors.danger else BrowseColors.textPrimary)
    }
}

@Composable
private fun HeaderTab(tab: HomeTab, selected: Boolean, compact: Boolean, onClick: () -> Unit) {
    val background by animateColorAsState(
        if (selected) BrowseColors.brandBlue else Color.Transparent, tween(150), label = "header-tab-bg",
    )
    val ink by animateColorAsState(
        if (selected) BrowseColors.onAccent else BrowseColors.textPrimary, tween(150), label = "header-tab-ink",
    )
    val icon = when (tab) {
        HomeTab.RECOMMENDED -> R.drawable.ic_yq_home
        HomeTab.LIBRARY -> R.drawable.ic_yq_library
        HomeTab.DOWNLOADS -> R.drawable.ic_yq_download
    }
    Row(
        Modifier.width(if (compact) 112.dp else 134.dp).height(52.dp)
            .clip(PillContainerShape).background(background).spatialHoverEffect()
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        AppIcon(icon, size = 22.dp, tint = ink)
        Text(stringResource(tab.labelRes), color = ink, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
    }
}
