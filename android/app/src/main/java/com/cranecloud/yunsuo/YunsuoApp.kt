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

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsRepo(this)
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
        manager = DownloadManager(TaskStore(File(filesDir, "tasks")), env, ::networkAllowed)
        manager.runnerFactory = RunnerFactory { t, e, persist, done -> if (t.kind == TaskKind.TORRENT) TorrentRunner(t, e, persist, done) else null }
        scope.launch {
            manager.events.collect { ev ->
                when (ev) {
                    is EngineEvent.Completed -> launch(Dispatchers.IO) {
                        PostProcess.onCompleted(this@YunsuoApp, ev.id)
                        unmarkScheduled(ev.id)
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
        Scheduler.apply(this)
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
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "下载完成 / 失败", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CH_PROGRESS = "progress"
        const val CH_DONE = "done"
        lateinit var instance: YunsuoApp; private set
        val Context.app get() = applicationContext as YunsuoApp
    }
}
