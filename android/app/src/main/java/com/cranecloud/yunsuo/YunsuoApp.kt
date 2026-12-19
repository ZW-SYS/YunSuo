package com.cranecloud.yunsuo

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.system.Os
import androidx.core.content.ContextCompat
import com.cranecloud.yunsuo.auto.PostProcess
import com.cranecloud.yunsuo.auto.Scheduler
import com.cranecloud.yunsuo.auto.prepareNew
import com.cranecloud.yunsuo.bt.TorrentEngine
import com.cranecloud.yunsuo.bt.TorrentRunner
import com.cranecloud.yunsuo.data.SettingsRepo
import com.cranecloud.yunsuo.engine.EngineEvent
import com.cranecloud.yunsuo.engine.NewDownload
import com.cranecloud.yunsuo.engine.RunnerFactory
import com.cranecloud.yunsuo.engine.TaskKind
import com.cranecloud.yunsuo.media.AndroidMuxer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.cranecloud.yunsuo.engine.DownloadManager
import com.cranecloud.yunsuo.engine.EngineEnv
import com.cranecloud.yunsuo.engine.FileAllocator
import com.cranecloud.yunsuo.engine.TaskStore
import com.cranecloud.yunsuo.service.DownloadService
import java.io.File

class YunsuoApp : Application() {
    lateinit var settings: SettingsRepo; private set
    lateinit var manager: DownloadManager; private set
    val browserStore by lazy { com.cranecloud.yunsuo.browser.BrowserStore(this) }
    /** GeckoView 运行时：全局只能有一个，第一次打开浏览器时在主线程创建 */
    val gecko: org.mozilla.geckoview.GeckoRuntime by lazy { com.cranecloud.yunsuo.browser.Gecko.create(this) }
    /** 是否有界面在前台（用来决定能不能直接弹系统面板） */
    @Volatile var foreground = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        // GeckoView 的子进程（:tab、:gpu、:media…）也会走到这里，只在主进程初始化
        if (!com.cranecloud.yunsuo.browser.Gecko.isMainProcess(this)) return
        settings = SettingsRepo(this)
        com.cranecloud.yunsuo.browser.Favicons.init(this)
        createChannels()
        // 真正占住磁盘空间（setLength 在 ext4/f2fs 上只是稀疏文件）
        val allocator = FileAllocator { raf, size ->
            try { Os.posix_fallocate(raf.fd, 0, size) } catch (e: Exception) {
                if (e is android.system.ErrnoException && e.errno == android.system.OsConstants.ENOSPC) throw java.io.IOException("ENOSPC")
                raf.setLength(size)
            }
        }
        val env = EngineEnv(settings.value.engine, allocator)
        env.muxer = AndroidMuxer()
        TorrentEngine.init(this)
        TorrentEngine.maxConnections = settings.value.btMaxConnections
        manager = DownloadManager(TaskStore(File(filesDir, "tasks")), env, ::networkAllowed)
        manager.runnerFactory = RunnerFactory { t, e, persist, done ->
            when {
                t.kind != TaskKind.TORRENT -> null
                settings.value.disableBt -> com.cranecloud.yunsuo.bt.FailRunner(t, "BT 已在设置里禁用", persist, done)
                else -> TorrentRunner(t, e, persist, done) { settings.value.sequential }
            }
        }
        scope.launch {
            manager.events.collect { ev ->
                when (ev) {
                    is EngineEvent.Completed -> launch(Dispatchers.IO) {
                        PostProcess.onCompleted(this@YunsuoApp, ev.id)
                        unmarkScheduled(ev.id)
                        // 下完从列表删除（只删记录，不删文件）
                        if (settings.value.removeWhenDone) manager.remove(listOf(ev.id), false)
                    }
                    else -> {}
                }
            }
        }
        Scheduler.apply(this)
        manager.onActiveChanged = { active -> if (active) startService() }
        if (manager.hasActive) startService()
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = manager.onNetworkChanged()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = manager.onNetworkChanged()
        })
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs by lazy { getSharedPreferences("state", MODE_PRIVATE) }

    fun applySettings() {
        manager.updateSettings(settings.value.engine)
        TorrentEngine.applyMaxConnections(settings.value.btMaxConnections)
        Scheduler.apply(this)
        if (com.cranecloud.yunsuo.browser.Gecko.ready) com.cranecloud.yunsuo.browser.Gecko.applySettings(settings.value)
        DownloadService.instance?.refreshLocks()
    }

    /** 统一新建入口：套用分类文件夹 / 重命名规则。 */
    fun addDownload(req: NewDownload, scheduled: Boolean = false): String {
        val id = manager.add(prepareNew(req, settings.value))
        if (scheduled) prefs.edit().putStringSet("scheduled", scheduledIds() + id).apply()
        return id
    }

    fun scheduledIds(): Set<String> = prefs.getStringSet("scheduled", emptySet())!!.toSet()
    private fun unmarkScheduled(id: String) { if (id in scheduledIds()) prefs.edit().putStringSet("scheduled", scheduledIds() - id).apply() }

    /** 剪贴板里上次提示过的链接，避免重复弹 */
    var lastClipPrompt: String?
        get() = prefs.getString("lastClip", null)
        set(v) { prefs.edit().putString("lastClip", v).apply() }

    private fun networkAllowed(): Boolean {
        // 电量低于设定值且没充电：不开始新任务
        if (com.cranecloud.yunsuo.service.PowerGuard.low(this, settings.value)) return false
        if (!settings.value.wifiOnly) return true
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun startService() {
        runCatching { ContextCompat.startForegroundService(this, Intent(this, DownloadService::class.java)) }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "下载进度", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false); description = "下载中显示的常驻通知"
        })
        // 完成通知：声音、振动由代码按设置播放，渠道本身静音；悬浮通知用高优先级渠道
        runCatching { nm.deleteNotificationChannel("done") }
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "下载完成 / 失败", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); enableVibration(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_POPUP, "下载完成（悬浮通知）", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "提醒（电量、流量、Wi-Fi）", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CH_PROGRESS = "progress"
        const val CH_DONE = "done_v2"
        const val CH_POPUP = "done_popup"
        const val CH_ALERT = "alert"
        lateinit var instance: YunsuoApp; private set
        val Context.app get() = applicationContext as YunsuoApp
    }
}
