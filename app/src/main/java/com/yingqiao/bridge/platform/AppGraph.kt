package com.yingqiao.bridge.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import android.content.pm.ApplicationInfo
import com.yingqiao.bridge.data.local.ConfigStore
import com.yingqiao.bridge.data.local.PosterDiskCache
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.data.remote.LocalPlaybackProxy
import com.yingqiao.bridge.data.repository.AuthRepositoryImpl
import com.yingqiao.bridge.data.repository.MediaRepositoryImpl
import com.yingqiao.bridge.data.repository.PosterLoader
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.ui.player.PlayerController

/**
 * Process-wide service graph. Spatial container compositions are separate
 * Compose trees, so the account, repository and player are intentionally
 * shared here instead of being scoped to a single WindowContainer.
 */
object AppGraph {
    @Volatile
    private var initialized = false

    @Volatile
    var debugBuild: Boolean = false
        private set

    lateinit var configStore: ConfigStore
        private set
    /**
     * Application context, exposed so non-Composable layers (ViewModels) can resolve
     * user-facing copy from string resources instead of hardcoding it.
     */
    lateinit var appContext: Context
        private set
    lateinit var http: FntvHttp
        private set
    lateinit var authRepository: AuthRepositoryImpl
        private set
    lateinit var mediaRepository: MediaRepositoryImpl
        private set
    lateinit var playbackProxy: LocalPlaybackProxy
        private set
    lateinit var playerController: PlayerController
        private set

    lateinit var downloadStore: com.yingqiao.bridge.data.download.DownloadStore
        private set
    lateinit var downloadManager: com.yingqiao.bridge.data.download.DownloadManager
        private set

    internal lateinit var cachedProgress: com.yingqiao.bridge.data.progress.CachedProgress
        private set

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            configStore = ConfigStore(context)
            lightBrowser.value = configStore.lightBrowser
            http = FntvHttp()
            authRepository = AuthRepositoryImpl(configStore, http, PosterDiskCache(context.cacheDir.resolve("posters")))
            debugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            mediaRepository = MediaRepositoryImpl(authRepository, debugBuild)
            playbackProxy = LocalPlaybackProxy(http)
            playerController = PlayerController(context.applicationContext, mediaRepository, configStore, playbackProxy)
            downloadStore = com.yingqiao.bridge.data.download.DownloadStore(context.applicationContext)
            if (debugBuild) {
                android.util.Log.i(
                    "YqDownload",
                    "root=${downloadStore.rootDir.absolutePath} exists=${downloadStore.rootDir.exists()} writable=${downloadStore.rootDir.canWrite()}",
                )
            }
            downloadManager = com.yingqiao.bridge.data.download.DownloadManager(
                downloadStore,
                okhttp3.OkHttpClient.Builder()
                    .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build(),
            )
            cachedProgress = com.yingqiao.bridge.data.progress.CachedProgress(
                appContext.noBackupFilesDir.resolve("playback-progress"), downloadManager,
            )
            authRepository.routes.watch(appContext, downloadManager.traffic::networkChanged)
            initialized = true
        }
    }

    internal val lightBrowser = kotlinx.coroutines.flow.MutableStateFlow(true)

    internal fun toggleBrowserAppearance() {
        val light = !lightBrowser.value
        configStore.lightBrowser = light
        lightBrowser.value = light
    }

    internal val offline = kotlinx.coroutines.flow.MutableStateFlow(false)

    internal fun enterOffline() {
        configStore.offlineMode = true
        authRepository.routes.clear()
        http.localOnly(true)
        downloadManager.pauseAll()
        offline.value = true
    }

    fun isInitialized(): Boolean = initialized

    internal fun canConnect(): Boolean = appContext.checkSelfPermission(android.Manifest.permission.INTERNET) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED &&
        appContext.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null

    internal val connectivity = callbackFlow {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(canConnect()) }
            override fun onLost(network: Network) { trySend(canConnect()) }
        }
        val registered = manager != null && runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        trySend(canConnect())
        awaitClose { if (registered) runCatching { manager?.unregisterNetworkCallback(callback) } }
    }.distinctUntilChanged()

    internal val posters: PosterLoader?
        get() = when {
            !initialized -> null
            else -> authRepository.posters
        }

    fun currentAccount(): AccountConfig? = if (initialized) authRepository.currentAccount() else null
}
