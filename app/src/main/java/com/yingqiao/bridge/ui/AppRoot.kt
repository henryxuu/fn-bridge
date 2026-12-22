package com.yingqiao.bridge.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.AppBackdrop
import com.yingqiao.bridge.ui.common.BrandMark
import com.yingqiao.bridge.ui.home.HomeTab
import com.yingqiao.bridge.ui.login.LoginRoute
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.ui.detail.DemoDetail
import com.yingqiao.bridge.ui.player.PLAYER_STAGE_ID
import com.yingqiao.bridge.ui.player.PlayerPhase
import com.yingqiao.bridge.ui.player.PlayerWindowScreen
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.drawWithContent
import com.yingqiao.bridge.ui.theme.BrowseColors
import com.yingqiao.bridge.ui.theme.BrowseTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.download.DownloadStatus

@Composable
internal fun AppRoot(
    demo: LocalDemo?,
    onDemoChange: (LocalDemo?) -> Unit,
    account: AccountConfig?,
    restoring: Boolean,
    onRestored: () -> Unit,
) {
    val light by AppGraph.lightBrowser.collectAsStateWithLifecycle()
    var demoLight by remember(demo) { mutableStateOf(light) }
    val lightWindowRequested = if (demo != null) demoLight else light
    val activity = LocalActivity.current
    val debugIntent = activity?.intent
    if (AppGraph.debugBuild && debugIntent?.getBooleanExtra("debug_login_preview", false) == true) {
        BrowseTheme(light) { LoginRoute(preview = true) }
        return
    }
    // The request survives a failed restore, even though no catalog is enabled without an account.
    val model: AppViewModel = viewModel(factory = AppViewModel.Factory)
    // The window can be minimized for the entire Stage lifetime. Keep observing
    // just the playback routing state so the return action can bring it back.
    val playerShell by model.playback.collectAsState(initial = AppUiState())
    val offline by AppGraph.offline.collectAsStateWithLifecycle()
    var offlineBusy by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var stageError by remember { mutableStateOf("") }
    var playerRequested by remember { mutableStateOf(false) }
    var stageOpen by remember { mutableStateOf(false) }
    var stageWasOpen by remember { mutableStateOf(false) }
    var stageToWindow by remember { mutableStateOf(false) }
    var foregroundEpoch by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    val navigator = LocalSpatialNavigator.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val backStack = remember { mutableStateListOf<AppScreen>(AppScreen.Home) }
    val current = backStack.lastOrNull() ?: AppScreen.Home
    var homeTab by rememberSaveable { mutableStateOf(HomeTab.RECOMMENDED) }
    var homeLibraryGuid by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(stageError) {
        if (stageError.isNotBlank()) {
            delay(5000)
            stageError = ""
        }
    }

    LaunchedEffect(Unit) {
        if (model.restoreAccount()) homeTab = HomeTab.LIBRARY
        onRestored()
    }

    // Re-read the default network on resume even if no callback survived headset sleep.
    val connected by key(foregroundEpoch) {
        AppGraph.connectivity.collectAsState(initial = remember { AppGraph.canConnect() })
    }
    val lifecycle by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val browsing = lifecycle.isAtLeast(Lifecycle.State.RESUMED) && account != null && demo == null &&
        !restoring && !playerRequested && !connecting && !offlineBusy &&
        (current == AppScreen.Home || current is AppScreen.Library)
    val canVerify = offline && connected && account != null && demo == null && !restoring && !connecting && !offlineBusy
    LaunchedEffect(browsing, canVerify, connected, offline, account?.token) {
        when (libraryAction(offline, AppGraph.configStore.offlineMode, connected, browsing || canVerify)) {
            LibraryAction.STAY -> Unit
            LibraryAction.SHOW_LOCAL -> {
                delay(1200) // Ignore short handovers between access points.
                if (AppGraph.canConnect() || AppGraph.configStore.offlineMode) return@LaunchedEffect
                if (current is AppScreen.Library) {
                    backStack.clear()
                    backStack.add(AppScreen.Home)
                }
                homeTab = HomeTab.LIBRARY
                AppGraph.offline.value = true
            }
            LibraryAction.VERIFY_SESSION -> {
                var wait = 1200L
                while (true) {
                    delay(wait)
                    if (!AppGraph.canConnect() || AppGraph.configStore.offlineMode) break
                    if (model.restoreWhenReachable()) {
                        if (browsing) homeTab = HomeTab.LIBRARY
                        break
                    }
                    wait = (wait * 3).coerceAtMost(60_000L)
                }
            }
        }
    }
    // A complete outage can happen while lifecycle-aware connectivity collection is stopped.
    LaunchedEffect(account, restoring, connected, offline, foregroundEpoch, demo) {
        if (demo == null && account != null && !restoring && !offline && connected && AppGraph.canConnect()) {
            withContext(Dispatchers.IO) { OfflineMedia.recover() }
        }
    }
    // Refresh on startup, reconnect, foreground return and newly completed files.
    // A NAS can come back on the same Wi-Fi without a connectivity callback.
    LaunchedEffect(account, restoring, connected, offline, demo, foregroundEpoch, playerRequested) {
        if (account == null || restoring || !connected || offline || demo != null ||
            AppGraph.configStore.offlineMode) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val progress = AppGraph.cachedProgress
            launch {
                var previous = emptySet<String>()
                AppGraph.downloadManager.entries.map { entries ->
                    entries.filter { it.status == DownloadStatus.DONE && OfflineMedia.owned(it) }
                        .map { it.id }.toSet()
                }.distinctUntilChanged().collect { ids ->
                    // Never re-scan the whole library when one episode finishes.
                    progress.refresh(account, ids - previous, pendingOnly = playerRequested)
                    previous = ids
                }
            }
            while (true) {
                delay(30_000)
                if (AppGraph.canConnect() && progress.book.pending.value.isNotEmpty()) {
                    progress.refresh(account, emptySet(), pendingOnly = true)
                }
            }
        }
    }

    LaunchedEffect(account, restoring, connected, offline, demo) {
        if (demo != null || account == null || restoring || offline) return@LaunchedEffect
        val loader = AppGraph.posters ?: return@LaunchedEffect
        val api = AppGraph.authRepository.currentApi() ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            AppGraph.downloadManager.entries.map { entries ->
                entries.filter(OfflineMedia::owned).map { it.mediaGuid }.toSet()
            }.distinctUntilChanged().collectLatest { guids ->
                if (loader !== AppGraph.posters) return@collectLatest
                runCatching { loader.catalog.prune(guids) }
                if (!connected) return@collectLatest
                for (guid in guids) {
                    if (loader !== AppGraph.posters || !AppGraph.canConnect()) break
                    try {
                        val saved = loader.catalog.requestedArtwork(guid)
                        if (saved != null && loader.catalog.pinned(saved.poster) != null &&
                            (saved.stillPath.isBlank() || loader.catalog.pinned(saved.stillPath) != null) &&
                            saved.credits.take(12).all { it.photo.isBlank() || loader.catalog.pinned(it.photo) != null }) continue
                        val item = api.offlineDetail(guid) ?: continue
                        if (loader === AppGraph.posters) loader.preserve(item)
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { /* Missing artwork never blocks local playback. */ }
                }
            }
        }
    }

    LaunchedEffect(account) {
        if (demo != null && demo.fromLibrary != (account != null)) {
            model.player.stop()
            playerRequested = false
            onDemoChange(null)
        }
        if (account == null) {
            backStack.clear()
            backStack.add(AppScreen.Home)
            homeTab = HomeTab.RECOMMENDED
            homeLibraryGuid = ""
            playerRequested = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> if (!stageOpen && playerRequested) model.player.onBackground()
                Lifecycle.Event.ON_RESUME -> {
                    foregroundEpoch++
                    if (!stageOpen) model.player.onForeground()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    model.player.stop()
                    scope.launch(Dispatchers.Main.immediate) {
                        runCatching { navigator.closeStage() }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun push(screen: AppScreen) {
        if (backStack.lastOrNull() != screen) backStack.add(screen)
    }

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun closePlayer() {
        playerRequested = false
        model.player.stop()
    }

    fun openPlayer(
        itemGuid: String,
        startPositionSec: Int? = null,
        autoSubtitleQuery: String? = null,
        sourceIndex: Int = -1,
        sourceMediaGuid: String = "",
        previewOffline: Boolean = false,
        fromHistoryCard: Boolean = false,
    ) {
        if (itemGuid.isBlank()) return
        stageError = ""
        playerRequested = true
        model.player.play(
            itemGuid = itemGuid,
            sourceIndex = sourceIndex,
            sourceMediaGuid = sourceMediaGuid,
            fromHistoryCard = fromHistoryCard,
            startPositionSec = startPositionSec,
            autoSubtitleQuery = autoSubtitleQuery,
            previewOffline = previewOffline,
            demo = demo,
        )
    }

    // PICO can only restore a minimized window while its Stage is still open.
    // A late restore is rejected and can strand the viewer on the system desktop.
    suspend fun restoreAndCloseStage() {
        if (!model.player.stageWasLost()) {
            runCatching { navigator.restoreWindowContainer("YqMainWindow") }
            runCatching { navigator.closeStage() }
        }
        stageOpen = false
    }

    // Both cinema and native VR use this single navigation owner.
    LaunchedEffect(
        playerRequested,
        playerShell.hasPlan,
        playerShell.shouldUseStage,
    ) {
        if (!playerRequested) {
            if (stageOpen) restoreAndCloseStage()
            return@LaunchedEffect
        }
        if (!playerShell.hasPlan) return@LaunchedEffect
        val useStage = playerShell.shouldUseStage
        if (useStage && !stageOpen) {
            stageToWindow = false
            stageOpen = true
            val result = runCatching { navigator.openStage(PLAYER_STAGE_ID, StageStyle.Full) }
            ensureActive() // A cancelled open must not stop a newer session.
            if (result.getOrNull() !is OpenStageResult.Allowed) {
                if (model.player.state.value.cinemaMode) {
                    stageToWindow = true
                    model.player.setCinemaMode(false)
                    stageError = "暂时无法进入沉浸观影，已返回窗口"
                } else {
                    playerRequested = false
                    model.player.stop()
                    stageError = "当前无法打开沉浸视频"
                }
                stageOpen = false
            }
        } else if (!useStage && stageOpen) {
            stageToWindow = true
            model.player.detachStage()
            restoreAndCloseStage()
        }
    }

    // A Stage can be removed by the OS as well as by the user's exit action.
    // Never start an Activity after system removal.
    LaunchedEffect(stageOpen) {
        val leaving = stageWasOpen && !stageOpen
        stageWasOpen = stageOpen
        if (!leaving) return@LaunchedEffect
        val returningToWindow = stageToWindow
        stageToWindow = false
        // Playback overlays the current browse page. Ending it should reveal
        // that page with its history intact, just like closing the window player.
        if (!returningToWindow) playerRequested = false
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            // A window which stayed resumed throughout the handoff won't get ON_RESUME.
            if (returningToWindow && playerRequested) model.player.onForeground()
            return@LaunchedEffect
        }
        if (model.player.stageWasLost() || activity == null) return@LaunchedEffect

        // Space OS may leave an explicitly restored window behind the home environment.
        // Cancel the fallback if another foreground transition or playback supersedes it.
        val epoch = foregroundEpoch
        val generation = model.player.state.value.backendGeneration
        delay(150)
        val currentPlayer = model.player.state.value
        if (stageOpen || model.player.hasStageSurface() || foregroundEpoch != epoch ||
            playerRequested != returningToWindow || generation != currentPlayer.backendGeneration ||
            (currentPlayer.plan != null && currentPlayer.shouldUseStage) ||
            activity.isDestroyed || activity.isFinishing ||
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            activity.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        ) return@LaunchedEffect
        val launchIntent = activity.packageManager.getLaunchIntentForPackage(activity.packageName)
            ?: return@LaunchedEffect
        launchIntent.addFlags(
            android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        runCatching { activity.startActivity(launchIntent) }
    }

    // Keep the originating login/library/offline page and the demo visit intact.
    // Failed assets must not present cache recovery or an online retry.
    LaunchedEffect(demo, playerRequested, playerShell.phase) {
        if (demo != null && playerRequested && playerShell.phase == PlayerPhase.ERROR &&
            model.player.state.value.phase == PlayerPhase.ERROR) {
            closePlayer()
            stageError = "暂时无法播放这部短片，请选择其他演示"
        }
    }

    // Return to browse window once Stage back action stops the player.
    LaunchedEffect(playerRequested, playerShell.phase, playerShell.hasPlan) {
        if (playerRequested &&
            playerShell.phase == PlayerPhase.IDLE && model.player.state.value.phase == PlayerPhase.IDLE &&
            !playerShell.hasPlan
        ) {
            playerRequested = false
        }
    }

    var debugPlayHandled by remember { mutableStateOf(false) }
    LaunchedEffect(account, restoring) {
        if (debugPlayHandled || restoring) return@LaunchedEffect
        model.handleDebugPlayback(debugIntent, account) { guid, start, subtitle ->
            debugPlayHandled = true
            val preview = debugIntent?.getBooleanExtra("debug_preview", false) == true
            debugIntent?.removeExtra("debug_play_guid")
            debugIntent?.removeExtra("debug_preview")
            openPlayer(guid, start, subtitle, previewOffline = preview)
        }
    }

    // Keep scroll and search scoped to this profile. Never save a login form here.
    val pages = key(AppGraph.posters?.namespace, account != null) { rememberSaveableStateHolder() }
    // Only returning from playback needs the short transition back to a light window.
    val veil = remember { Animatable(0f) }
    LaunchedEffect(playerRequested, lightWindowRequested) {
        when {
            !lightWindowRequested -> veil.snapTo(0f)
            playerRequested -> veil.snapTo(0.52f)
            veil.value > 0f -> veil.animateTo(0f, tween(280))
        }
    }
    BrowseTheme(lightWindowRequested, playerRequested = playerRequested) {
        val lightWindow = BrowseColors.light
        Box(Modifier.fillMaxSize().drawWithContent {
            drawContent()
            if (lightWindow && veil.value > 0f) drawRect(Color.Black, alpha = veil.value)
        }) {
            when {
                restoring -> SplashScreen()
                account == null && demo == null -> LoginRoute(onDemo = {
                    if (AppGraph.currentAccount() == null) onDemoChange(LocalDemo())
                })
                playerRequested && !stageOpen && !(playerShell.hasPlan && playerShell.shouldUseStage) ->
                    PlayerWindowScreen(onExit = ::closePlayer)
                playerRequested -> Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                )
                demo != null -> AppBackdrop {
                    DemoDetail(demo, onPlay = { start -> openPlayer(LocalDemo.ID, start) },
                        onOrbit = { openPlayer(LocalDemo.ORBIT_ID, 0) },
                        onTheme = { demoLight = !demoLight },
                        onExit = { closePlayer(); onDemoChange(null) })
                }
                offline && current == AppScreen.Home -> pages.SaveableStateProvider("offline") {
                    AppBackdrop {
                        com.yingqiao.bridge.ui.download.OfflineHome(
                            onOpen = { push(AppScreen.Detail(it)) },
                            connecting = connecting,
                            onBusy = { offlineBusy = it },
                            onDemo = { onDemoChange(LocalDemo(fromLibrary = true)) },
                            reconnect = {
                                if (!connecting) scope.launch {
                                    connecting = true
                                    try {
                                        val manual = AppGraph.configStore.offlineMode
                                        val secure = account?.domain?.startsWith("https://", true) == true
                                        val restored = if (manual || !secure) !model.restoreAccount(reconnect = true)
                                            else model.restoreWhenReachable()
                                        if (restored) homeTab = HomeTab.LIBRARY
                                        else stageError = "暂时无法连接飞牛，仍可播放本机影片"
                                    } finally { connecting = false }
                                }
                            },
                        )
                    }
                }
                else -> AppBackdrop {
                    val content: @Composable () -> Unit = {
                        BrowseContent(
                            current = current,
                            homeTab = homeTab,
                            homeLibraryGuid = homeLibraryGuid,
                            onTabSelected = { homeTab = it },
                            onSelectLibrary = { homeLibraryGuid = it },
                            push = ::push,
                            pop = ::pop,
                            openPlayer = { guid, start, index, mediaGuid ->
                                openPlayer(guid, startPositionSec = start, sourceIndex = index, sourceMediaGuid = mediaGuid,
                                    fromHistoryCard = current == AppScreen.Home && index < 0)
                            },
                            onLogout = { AppGraph.downloadManager.pauseAll(); model.player.stop() },
                            onDemo = { onDemoChange(LocalDemo(fromLibrary = true)) },
                        )
                    }
                    when (current) {
                        AppScreen.Home -> pages.SaveableStateProvider("home", content)
                        is AppScreen.Library -> pages.SaveableStateProvider("library-" + current.guid, content)
                        is AppScreen.Detail -> content()
                    }
                }
            }
            if (stageError.isNotBlank()) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 24.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xF58F272B))
                        .clickable { stageError = "" }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(stageError, color = Color.White, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun SplashScreen() {
    AppBackdrop {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandMark()
            Spacer(Modifier.height(28.dp))
            CircularProgressIndicator()
        }
    }
}
