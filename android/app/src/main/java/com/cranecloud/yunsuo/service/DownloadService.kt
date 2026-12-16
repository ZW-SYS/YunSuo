package com.cranecloud.yunsuo.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.cranecloud.yunsuo.MainActivity
import com.cranecloud.yunsuo.R
import com.cranecloud.yunsuo.YunsuoApp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.EngineEvent
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.engine.TaskView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 前台服务：有任务在下就常驻，持有唤醒锁 / Wi-Fi 锁，每秒刷新一条合并通知。
 * Android 16+ 单任务时用 ProgressStyle 实时进度通知（状态栏胶囊）。
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private lateinit var nm: NotificationManager
    private var idleTicks = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        nm = getSystemService(NotificationManager::class.java)
        goForeground(build(app.manager.views.value))
        acquireLocks()
        scope.launch {
            var tick = 0
            while (true) {
                if (tick++ % 5 == 0) runCatching { PowerGuard.check(this@DownloadService) }
                val views = app.manager.views.value
                // 因电量低暂停时服务不退出，等充电后自动继续
                val active = views.any { it.status.isActive || it.status == TaskStatus.QUEUED } || PowerGuard.pausedIds.isNotEmpty()
                if (!active) { if (++idleTicks >= 3) { stopSelfClean(); return@launch } } else idleTicks = 0
                nm.notify(NOTIF_ID, build(views))
                delay(1000)
            }
        }
        scope.launch {
            app.manager.events.collect { e ->
                when (e) {
                    is EngineEvent.AllDone -> {
                        if (app.settings.value.wifiOffWhenDone) runCatching { Alerts.wifiOff(this@DownloadService) }
                        if (app.settings.value.exitWhenAllDone) {
                            app.manager.env.log("app", "全部完成，按设置退出")
                            stopSelfClean()
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }
                    }
                    is EngineEvent.TrafficLimit -> notifyText("traffic", "已达今日流量上限", "今天已下载 ${Fmt.size(e.bytes)}，明天自动恢复")
                    else -> if (app.settings.value.notifyOnComplete) notifyEvent(e)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(build(app.manager.views.value))
        return START_STICKY
    }

    /** Android 15 对 dataSync 有每日 6 小时上限，到点系统会回调这里：暂停所有任务，下次打开再继续。 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        app.manager.pauseAll()
        stopSelfClean()
    }

    private fun goForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
    }

    private fun stopSelfClean() {
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        val s = app.settings.value
        if (s.wakeLock) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yunsuo:download").apply { setReferenceCounted(false); acquire() }
        if (s.wifiLock) {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(mode, "yunsuo:wifi").apply { setReferenceCounted(false); acquire() }
        }
    }

    /** 设置里切换了唤醒锁 / Wi-Fi 锁：立即按新设置重新持有 */
    fun refreshLocks() { releaseLocks(); acquireLocks() }

    private fun releaseLocks() {
        runCatching { wake?.release() }; runCatching { wifi?.release() }
        wake = null; wifi = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private fun contentIntent(taskId: String? = null): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        taskId?.let { i.putExtra(MainActivity.EXTRA_TASK, it) }
        return PendingIntent.getActivity(this, taskId?.hashCode() ?: 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(act: String, label: String): Notification.Action {
        val pi = PendingIntent.getBroadcast(this, act.hashCode(), Intent(this, ActionReceiver::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, label, pi).build()
    }

    private fun build(views: List<TaskView>): Notification {
        val bits = app.settings.value.speedInBits
        val running = views.filter { it.status.isActive }
        val queued = views.count { it.status == TaskStatus.QUEUED }
        val speed = running.sumOf { it.speed }
        val total = running.sumOf { maxOf(it.total, 0) }
        val done = running.sumOf { if (it.total > 0) it.downloaded else 0 }
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val b = Notification.Builder(this, YunsuoApp.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_shuttle)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setColor(Color.parseColor("#4F46E5"))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent(running.singleOrNull()?.id))
        if (running.isEmpty()) {
            val bp = PowerGuard.pausedIds.size
            if (bp > 0) b.setContentTitle("电量低，已暂停 $bp 个下载").setContentText("充上电或电量回升后自动继续")
            else b.setContentTitle(if (queued > 0) "$queued 个任务排队中" else "云梭").setContentText("等待网络或空闲槽位…")
        } else {
            val title = if (running.size == 1) running[0].fileName else "${running.size} 个任务下载中"
            val eta = if (speed > 0 && total > 0) " · 剩余 ${Fmt.duration((total - done) / speed)}" else ""
            b.setContentTitle(title)
                .setContentText("${Fmt.speed(speed, bits)} · $pct%$eta")
                .setSubText(if (queued > 0) "$queued 个排队" else null)
            if (total > 0) b.setProgress(100, pct, false) else b.setProgress(0, 0, true)
            if (Build.VERSION.SDK_INT >= 36 && running.size == 1 && total > 0) applyLiveUpdate(b, running[0], pct, bits)
            b.setStyle(if (Build.VERSION.SDK_INT >= 36 && running.size == 1 && total > 0) liveStyle(pct) else
                Notification.InboxStyle().also { st ->
                    running.take(5).forEach { v -> st.addLine("${(v.progress * 100).toInt()}%  ${Fmt.speed(v.speed, bits)}  ${v.fileName}") }
                })
        }
        b.addAction(action(ActionReceiver.PAUSE_ALL, "全部暂停"))
        b.addAction(action(ActionReceiver.START_ALL, "全部开始"))
        return b.build()
    }

    private fun applyLiveUpdate(b: Notification.Builder, v: TaskView, pct: Int, bits: Boolean) {
        // Android 16 实时进度通知：请求「推广为持续进行中」，状态栏显示速度胶囊
        b.extras.putBoolean("android.requestPromotedOngoing", true)
        if (Build.VERSION.SDK_INT >= 36) runCatching {
            Notification.Builder::class.java.getMethod("setShortCriticalText", String::class.java).invoke(b, Fmt.speed(v.speed, bits))
        }
    }

    private fun liveStyle(pct: Int): Notification.Style {
        if (Build.VERSION.SDK_INT >= 36) {
            return Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgress(pct.coerceIn(0, 100))
                .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100).setColor(Color.parseColor("#6366F1"))))
        }
        return Notification.BigTextStyle()
    }

    private fun notifyText(key: String, title: String, text: String) {
        nm.notify(key.hashCode(), Notification.Builder(this, YunsuoApp.CH_DONE).setSmallIcon(R.drawable.ic_stat_shuttle)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(contentIntent()).build())
    }

    private fun notifyEvent(e: EngineEvent) {
        val (id, title, text) = when (e) {
            is EngineEvent.Completed -> Triple(e.id, "下载完成", e.fileName)
            is EngineEvent.Failed -> Triple(e.id, "下载失败", "${e.fileName}：${e.reason}")
            else -> return
        }
        val s = app.settings.value
        val n = Notification.Builder(this, if (s.notifyHeadsUp) YunsuoApp.CH_POPUP else YunsuoApp.CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_shuttle)
            .setContentTitle(title).setContentText(text)
            .setColor(Color.parseColor(if (e is EngineEvent.Completed) "#10B981" else "#EF4444"))
            .setAutoCancel(true)
            .setContentIntent(contentIntent(id))
            .build()
        nm.notify(id.hashCode(), n)
        Alerts.play(this, s)
    }

    companion object {
        const val NOTIF_ID = 1001
        @Volatile var instance: DownloadService? = null
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val m = context.app.manager
        when (intent.action) {
            PAUSE_ALL -> m.pauseAll()
            START_ALL -> m.startAll()
        }
    }

    companion object {
        const val PAUSE_ALL = "com.cranecloud.yunsuo.PAUSE_ALL"
        const val START_ALL = "com.cranecloud.yunsuo.START_ALL"
    }
}
