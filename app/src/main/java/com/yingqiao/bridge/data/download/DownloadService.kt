package com.yingqiao.bridge.data.download

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.yingqiao.bridge.R
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.platform.LaunchActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Only covers user-requested transfers. No screen lock or change to device power policy. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager get() = AppGraph.downloadManager
    private var watcher: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastWait = ""
    private var lastUpdate = 0L
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(progress: Int, count: Int, waiting: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, LaunchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java)
            .setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        val text = when {
            waiting.isNotBlank() -> waiting
            progress < 0 -> "正在准备离线缓存"
            else -> "当前影片 $progress%  ·  剩余 $count 项"
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_yq_play)
            .setContentTitle("FN Bridge · 离线缓存")
            .setContentText(text)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
            .setContentIntent(open)
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "全部暂停", pause).build())
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (intent?.action == PAUSE || AppGraph.configStore.offlineMode) {
            manager.pauseAll()
            finishTransfers()
            return START_NOT_STICKY
        }
        val notifications = getSystemService(NotificationManager::class.java)
        try {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "离线缓存",
                NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            startForeground(ID, notification(-1, 1, ""), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            manager.deferAll()
            finishTransfers()
            return START_NOT_STICKY
        }
        if (watcher?.isActive == true) return START_REDELIVER_INTENT
        wake = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "FNBridge:Download").apply {
                setReferenceCounted(false)
                acquire(6L * 60 * 60 * 1000)
            }
        watcher = scope.launch {
            if (flags and START_FLAG_REDELIVERY != 0) withContext(Dispatchers.IO) {
                if (AppGraph.currentAccount() == null) AppGraph.authRepository.restoreLocal()
                OfflineMedia.recover(promote = false)
            }
            manager.entries.map { list ->
                val active = list.filter { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
                val running = active.find { it.status == DownloadStatus.DOWNLOADING }
                val current = running ?: active.firstOrNull { it.message.isNotBlank() }
                Triple(running?.let { (100 * it.fraction).toInt().coerceAtMost(99) } ?: -1,
                    active.size, current?.message.orEmpty())
            }.distinctUntilChanged().collect { (percent, count, waiting) ->
                if (count == 0) {
                    finishTransfers()
                } else if (SystemClock.elapsedRealtime() - lastUpdate >= 1200 || waiting != lastWait) {
                    lastWait = waiting
                    lastUpdate = SystemClock.elapsedRealtime()
                    notifications.notify(ID, notification(percent, count, waiting))
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun finishTransfers() {
        watcher?.cancel()
        releaseLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStart)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        manager.deferAll()
        finishTransfers()
    }

    private fun releaseLock() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    override fun onDestroy() {
        scope.cancel()
        releaseLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "offline_transfer"
        private const val ID = 3801
        private const val PAUSE = "com.yingqiao.bridge.PAUSE_DOWNLOADS"
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }
    }
}
