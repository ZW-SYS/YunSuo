package com.cranecloud.yunsuo.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.RingtoneManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import com.cranecloud.yunsuo.R
import com.cranecloud.yunsuo.YunsuoApp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.data.AppSettings
import com.cranecloud.yunsuo.engine.TaskStatus

/** 电量低于设定值时暂停下载，充上电或电量回升后自动继续。 */
object PowerGuard {
    /** 因为电量低被暂停的任务 */
    @Volatile var pausedIds: Set<String> = emptySet(); private set

    fun battery(ctx: Context): Pair<Int, Boolean> {
        val st = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100 to true
        val level = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = st.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = st.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return (if (level < 0) 100 else level * 100 / scale) to plugged
    }

    fun low(ctx: Context, s: AppSettings): Boolean {
        if (s.batteryStop <= 0) return false
        val (lv, charging) = battery(ctx)
        return !charging && lv < s.batteryStop
    }

    /** 由下载服务每隔几秒调用 */
    fun check(ctx: Context) {
        val app = ctx.app
        val s = app.settings.value
        val m = app.manager
        if (pausedIds.isEmpty()) {
            if (!low(ctx, s)) return
            val ids = m.views.value.filter { it.status.isActive || it.status == TaskStatus.QUEUED }.map { it.id }.toSet()
            if (ids.isEmpty()) return
            pausedIds = ids
            m.pause(ids)
            notify(ctx, "电量低，已暂停 ${ids.size} 个下载", "电量低于 ${s.batteryStop}%。充上电或电量回升后会自动继续。")
        } else {
            val (lv, charging) = battery(ctx)
            if (s.batteryStop <= 0 || charging || lv >= s.batteryStop + 3) {
                val ids = pausedIds
                pausedIds = emptySet()
                m.resume(ids)
                ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_BATTERY)
            }
        }
    }

    private const val NOTIF_BATTERY = 2002

    private fun notify(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_BATTERY, Notification.Builder(ctx, YunsuoApp.CH_ALERT).setSmallIcon(R.drawable.ic_stat_shuttle)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).build())
    }
}

/** 完成提醒：声音、振动按设置播放（通知渠道本身静音，这样开关能随时生效）。 */
object Alerts {
    fun play(ctx: Context, s: AppSettings) {
        if (s.notifySound) runCatching {
            RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play()
        }
        if (s.notifyVibrate) runCatching {
            val v = ctx.getSystemService(Vibrator::class.java)
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 160), -1))
        }
    }

    /** 全部下完后关 Wi-Fi：Android 10 起应用不能直接关，改为弹出 Wi-Fi 面板（或发一条通知） */
    @Suppress("DEPRECATION")
    fun wifiOff(ctx: Context) {
        if (Build.VERSION.SDK_INT < 29) {
            runCatching { ctx.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled = false }
            return
        }
        val panel = Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (ctx.app.foreground && runCatching { ctx.startActivity(panel) }.isSuccess) return
        val pi = PendingIntent.getActivity(ctx, 31, panel, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ctx.getSystemService(NotificationManager::class.java).notify(2003,
            Notification.Builder(ctx, YunsuoApp.CH_ALERT).setSmallIcon(R.drawable.ic_stat_shuttle)
                .setContentTitle("全部下载完成").setContentText("点这里关闭 Wi-Fi（Android 10 起系统不允许应用直接关闭）")
                .setContentIntent(pi).setAutoCancel(true).build())
    }
}
