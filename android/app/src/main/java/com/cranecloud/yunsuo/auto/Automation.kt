package com.cranecloud.yunsuo.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log
import com.cranecloud.yunsuo.MainActivity
import com.cranecloud.yunsuo.YunsuoApp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.data.AppSettings
import com.cranecloud.yunsuo.engine.Http
import com.cranecloud.yunsuo.engine.NewDownload
import com.cranecloud.yunsuo.engine.RenameRules
import com.cranecloud.yunsuo.engine.TaskKind
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.ui.fileKind
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.util.Calendar
import java.util.zip.ZipInputStream

/** 按类型分子文件夹。 */
fun categoryFolder(name: String): String = when (val k = fileKind(name).label) {
    "视频", "音乐", "图片", "文档", "压缩包", "镜像", "种子", "字幕" -> k
    "应用" -> "安装包"
    else -> "其他"
}

/** 新建任务前统一套用：按类型分文件夹、重命名规则、按域名线程数。 */
fun prepareNew(req: NewDownload, s: AppSettings): NewDownload {
    var r = req
    val guessName = r.fileName ?: r.probe?.fileName ?: Http.nameFromUrl(r.url)
    if (s.renameRules.isNotBlank() && guessName.isNotBlank() && r.kind != TaskKind.TORRENT) {
        val n = RenameRules.apply(guessName, RenameRules.parse(s.renameRules))
        if (n != guessName) r = r.copy(fileName = n)
    }
    if (s.categorize) {
        val cat = if (r.kind == TaskKind.MEDIA) "视频" else if (r.kind == TaskKind.TORRENT) "BT" else categoryFolder(guessName)
        if (!r.dir.trimEnd('/').endsWith("/$cat")) r = r.copy(dir = File(r.dir, cat).absolutePath)
    }
    return r
}

/** 下载完成后的自动处理：解压、移动。在后台线程调用。 */
object PostProcess {
    fun onCompleted(ctx: Context, id: String) {
        val app = ctx.app
        val s = app.settings.value
        val t = app.manager.task(id) ?: return
        if (t.status != TaskStatus.COMPLETED || t.kind == TaskKind.TORRENT) return
        var file = File(t.dir, t.fileName)
        if (!file.exists()) return
        try {
            if (s.autoExtract && (file.name.endsWith(".zip", true) || file.name.endsWith(".7z", true))) {
                val out = uniqueDir(File(file.parentFile, file.nameWithoutExtension))
                app.manager.env.log(id, "自动解压到 ${out.name}")
                if (file.name.endsWith(".zip", true)) unzip(file, out) else un7z(file, out)
                if (s.deleteArchiveAfterExtract) { file.delete(); app.manager.env.log(id, "已删除压缩包"); return }
            }
            if (s.moveCompletedTo.isNotBlank()) {
                val dest = File(s.moveCompletedTo).apply { mkdirs() }
                if (dest.absolutePath != file.parentFile?.absolutePath) {
                    var target = File(dest, file.name)
                    var i = 1
                    while (target.exists()) target = File(dest, "${file.nameWithoutExtension} (${i++}).${file.extension}")
                    if (!file.renameTo(target)) { file.copyTo(target); file.delete() }
                    file = target
                    app.manager.relocate(id, dest.absolutePath, target.name)
                    app.manager.env.log(id, "已移动到 ${dest.absolutePath}")
                }
            }
        } catch (e: Exception) {
            Log.w("YunSuo", "post process", e)
            app.manager.env.log(id, "自动处理失败：${e.message}")
        }
    }

    private fun uniqueDir(d: File): File { var x = d; var i = 1; while (x.exists()) x = File(d.parentFile, "${d.name} (${i++})"); return x }

    private fun safe(root: File, name: String): File {
        val f = File(root, name)
        if (!f.canonicalPath.startsWith(root.canonicalPath)) throw SecurityException("压缩包里有非法路径：$name")
        return f
    }

    private fun unzip(zip: File, out: File) {
        out.mkdirs()
        // 先试 UTF-8，失败再用 GBK（国内 Windows 打的包）
        val cs = runCatching { ZipInputStream(zip.inputStream(), Charsets.UTF_8).use { z -> while (z.nextEntry != null) {} }; Charsets.UTF_8 }
            .getOrDefault(charset("GBK"))
        ZipInputStream(zip.inputStream().buffered(), cs).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = safe(out, e.name)
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it, 1 shl 16) } }
            }
        }
    }

    private fun un7z(file: File, out: File) {
        out.mkdirs()
        SevenZFile.builder().setFile(file).get().use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = safe(out, e.name)
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile?.mkdirs()
                f.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) { val n = z.read(buf); if (n < 0) break; o.write(buf, 0, n) }
                }
            }
        }
    }
}

/** 定时器：用 AlarmManager 在开始 / 停止时刻唤醒。 */
object Scheduler {
    const val ACTION_START = "com.cranecloud.yunsuo.SCHED_START"
    const val ACTION_STOP = "com.cranecloud.yunsuo.SCHED_STOP"

    private fun pi(ctx: Context, action: String) = PendingIntent.getBroadcast(
        ctx, action.hashCode(), Intent(ctx, ScheduleReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** 下一个满足星期条件的 HH:mm 时刻。 */
    fun next(hhmm: String, days: Int, from: Long = System.currentTimeMillis()): Long? {
        val h = hhmm.substringBefore(':').toIntOrNull() ?: return null
        val m = hhmm.substringAfter(':', "0").toIntOrNull() ?: 0
        if (days == 0) return null
        val c = Calendar.getInstance().apply { timeInMillis = from; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        repeat(8) {
            if (c.timeInMillis > from) {
                val dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 // 周一=0
                if (days and (1 shl dow) != 0) return c.timeInMillis
            }
            c.add(Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    fun apply(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val s = ctx.app.settings.value.schedule
        am.cancel(pi(ctx, ACTION_START)); am.cancel(pi(ctx, ACTION_STOP))
        if (!s.enabled) return
        next(s.start, s.days)?.let { set(am, it, pi(ctx, ACTION_START)) }
        if (s.stop.isNotBlank()) next(s.stop, 0b1111111)?.let { set(am, it, pi(ctx, ACTION_STOP)) }
    }

    private fun set(am: AlarmManager, at: Long, pi: PendingIntent) {
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    fun isCharging(ctx: Context): Boolean {
        val st = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val p = st.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return p != 0
    }

    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.app
        val s = app.settings.value.schedule
        when (intent.action) {
            Scheduler.ACTION_START -> {
                val ok = (!s.chargingOnly || Scheduler.isCharging(ctx)) && (!s.wifiOnly || Scheduler.onWifi(ctx))
                if (ok) {
                    val ids = app.manager.views.value.filter {
                        it.status == TaskStatus.PAUSED || it.status == TaskStatus.FAILED || (it.status == TaskStatus.QUEUED)
                    }.filter { !s.onlyScheduled || it.id in app.scheduledIds() }.map { it.id }
                    app.manager.resume(ids)
                    app.startService()
                } else {
                    // 条件不满足：15 分钟后再试（在停止时间之前）
                    val am = ctx.getSystemService(AlarmManager::class.java)
                    val retry = PendingIntent.getBroadcast(ctx, 77, Intent(ctx, ScheduleReceiver::class.java).setAction(Scheduler.ACTION_START), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 15 * 60_000, retry)
                    return
                }
            }
            Scheduler.ACTION_STOP -> app.manager.pauseAll()
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {}
        }
        Scheduler.apply(ctx)
    }
}

/** 给 Tasker / MacroDroid / adb 用：am broadcast -a com.cranecloud.yunsuo.action.START_ALL */
class ExternalReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val m = ctx.app.manager
        when (intent.action) {
            "com.cranecloud.yunsuo.action.START_ALL" -> { m.startAll(); ctx.app.startService() }
            "com.cranecloud.yunsuo.action.PAUSE_ALL" -> m.pauseAll()
            "com.cranecloud.yunsuo.action.ADD" -> intent.getStringExtra("url")?.let { u ->
                val s = ctx.app.settings.value
                m.add(prepareNew(NewDownload(u, intent.getStringExtra("filename"), intent.getStringExtra("dir") ?: s.downloadDir), s))
            }
        }
    }
}

/** 快捷设置磁贴：点一下读剪贴板里的链接并打开新建下载。 */
class QuickTile : TileService() {
    override fun onClick() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_CLIPBOARD, true)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 9, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
