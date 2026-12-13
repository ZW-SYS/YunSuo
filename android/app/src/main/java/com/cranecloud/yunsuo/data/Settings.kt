package com.cranecloud.yunsuo.data

import android.content.Context
import android.os.Environment
import com.cranecloud.yunsuo.engine.EngineSettings
import com.cranecloud.yunsuo.engine.ProxyConfig
import com.cranecloud.yunsuo.engine.ProxyType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val engine: EngineSettings = EngineSettings(),
    val downloadDir: String = defaultDir(),
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val speedInBits: Boolean = false,
    val wifiOnly: Boolean = false,
    val wakeLock: Boolean = true,
    val wifiLock: Boolean = true,
    val notifyOnComplete: Boolean = true,
    val clipboardPrompt: Boolean = true,
    val desktopUa: Boolean = false,
    /** 按类型分到子文件夹（视频 / 音乐 / 图片 / 文档 / 压缩包 / 安装包 / 其他） */
    val categorize: Boolean = false,
    /** 每行「正则 => 替换」，新建任务时套用到文件名 */
    val renameRules: String = "",
    val autoExtract: Boolean = false,
    val deleteArchiveAfterExtract: Boolean = false,
    /** 下完移动到这个目录，空 = 不移动 */
    val moveCompletedTo: String = "",
    val exitWhenAllDone: Boolean = false,
    /** 按域名线程数，每行「域名=线程数」 */
    val domainThreadsText: String = "",
    val schedule: Schedule = Schedule(),
    /** 浏览器 */
    val searchEngine: String = "bing",
    val adBlock: Boolean = true,
    /** 广告规则订阅，每行一个地址（hosts 或 ||域名^ 格式） */
    val adSubs: String = DEFAULT_AD_SUBS,
    val blockPopups: Boolean = true,
    val sniffMedia: Boolean = true,
) {
    companion object {
        const val DEFAULT_AD_SUBS = "https://anti-ad.net/easylist.txt"
        fun defaultDir(): String =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "云梭").absolutePath
    }
}

/** 定时器：每天 start 开始全部任务，stop 暂停（空 = 不自动停）。days 位掩码，bit0 = 周一。 */
data class Schedule(
    val enabled: Boolean = false,
    val start: String = "01:00",
    val stop: String = "07:00",
    val days: Int = 0b1111111,
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
    /** true：只开始「加入计划」的任务；false：开始全部未完成任务 */
    val onlyScheduled: Boolean = false,
)

fun parseDomainThreads(text: String): Map<String, Int> = text.lines().mapNotNull { l ->
    val i = l.indexOf('=')
    if (i <= 0) null else l.substring(0, i).trim().lowercase().removePrefix("http://").removePrefix("https://").trimEnd('/')
        .takeIf { it.isNotEmpty() }?.let { d -> l.substring(i + 1).trim().toIntOrNull()?.coerceIn(1, 32)?.let { d to it } }
}.toMap()

class SettingsRepo(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state
    val value get() = _state.value

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_state.value)
        _state.value = n
        save(n)
    }

    /** 备份：把所有设置导出为 JSON。 */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        sp.all.forEach { (k, v) -> o.put(k, org.json.JSONObject().put("t", v?.javaClass?.simpleName ?: "Null").put("v", v)) }
        return o.toString(2)
    }

    fun importJson(text: String) {
        val o = org.json.JSONObject(text)
        val e = sp.edit()
        o.keys().forEach { k ->
            val it = o.getJSONObject(k)
            when (it.getString("t")) {
                "Boolean" -> e.putBoolean(k, it.getBoolean("v"))
                "Integer" -> e.putInt(k, it.getInt("v"))
                "Long" -> e.putLong(k, it.getLong("v"))
                "Float" -> e.putFloat(k, it.getDouble("v").toFloat())
                "String" -> e.putString(k, it.getString("v"))
            }
        }
        e.commit()
        _state.value = load()
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val e = d.engine
        val desktop = sp.getBoolean("desktopUa", false)
        val domainText = sp.getString("domainThreads", "")!!
        return AppSettings(
            engine = EngineSettings(
                threads = sp.getInt("threads", e.threads),
                maxConcurrent = sp.getInt("maxConcurrent", e.maxConcurrent),
                advancedMethod = sp.getBoolean("advancedMethod", e.advancedMethod),
                partsPerThread = sp.getInt("partsPerThread", e.partsPerThread),
                workStealing = sp.getBoolean("workStealing", e.workStealing),
                minSplitBytes = sp.getLong("minSplitBytes", e.minSplitBytes),
                globalSpeedLimit = sp.getLong("globalSpeedLimit", 0),
                maxRetries = sp.getInt("maxRetries", e.maxRetries),
                retryDelayMs = sp.getLong("retryDelayMs", e.retryDelayMs),
                stallTimeoutMs = sp.getLong("stallTimeoutMs", e.stallTimeoutMs),
                forceHttp11 = sp.getBoolean("forceHttp11", e.forceHttp11),
                preallocate = sp.getBoolean("preallocate", e.preallocate),
                bufferBytes = sp.getInt("bufferBytes", e.bufferBytes),
                autoRename = sp.getBoolean("autoRename", e.autoRename),
                adaptiveThreads = sp.getBoolean("adaptiveThreads", e.adaptiveThreads),
                userAgent = sp.getString("customUa", null)?.takeIf { it.isNotBlank() }
                    ?: if (desktop) EngineSettings.UA_DESKTOP else EngineSettings.UA_MOBILE,
                proxy = ProxyConfig(
                    type = runCatching { ProxyType.valueOf(sp.getString("proxyType", "NONE")!!) }.getOrDefault(ProxyType.NONE),
                    host = sp.getString("proxyHost", "")!!, port = sp.getInt("proxyPort", 0),
                    user = sp.getString("proxyUser", "")!!, password = sp.getString("proxyPass", "")!!,
                ),
                trustAllCerts = sp.getBoolean("trustAllCerts", false),
                dailyLimitBytes = sp.getLong("dailyLimitBytes", 0),
                domainThreads = parseDomainThreads(domainText),
                mediaToMp4 = sp.getBoolean("mediaToMp4", true),
            ),
            downloadDir = sp.getString("downloadDir", d.downloadDir)!!,
            theme = runCatching { ThemeMode.valueOf(sp.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM),
            dynamicColor = sp.getBoolean("dynamicColor", true),
            speedInBits = sp.getBoolean("speedInBits", false),
            wifiOnly = sp.getBoolean("wifiOnly", false),
            wakeLock = sp.getBoolean("wakeLock", true),
            wifiLock = sp.getBoolean("wifiLock", true),
            notifyOnComplete = sp.getBoolean("notifyOnComplete", true),
            clipboardPrompt = sp.getBoolean("clipboardPrompt", true),
            desktopUa = desktop,
            categorize = sp.getBoolean("categorize", false),
            renameRules = sp.getString("renameRules", "")!!,
            autoExtract = sp.getBoolean("autoExtract", false),
            deleteArchiveAfterExtract = sp.getBoolean("deleteArchive", false),
            moveCompletedTo = sp.getString("moveCompletedTo", "")!!,
            exitWhenAllDone = sp.getBoolean("exitWhenAllDone", false),
            domainThreadsText = domainText,
            searchEngine = sp.getString("searchEngine", "bing")!!,
            adBlock = sp.getBoolean("adBlock", true),
            adSubs = sp.getString("adSubs", AppSettings.DEFAULT_AD_SUBS)!!,
            blockPopups = sp.getBoolean("blockPopups", true),
            sniffMedia = sp.getBoolean("sniffMedia", true),
            schedule = Schedule(
                enabled = sp.getBoolean("schedEnabled", false),
                start = sp.getString("schedStart", "01:00")!!, stop = sp.getString("schedStop", "07:00")!!,
                days = sp.getInt("schedDays", 0b1111111), wifiOnly = sp.getBoolean("schedWifi", false),
                chargingOnly = sp.getBoolean("schedCharging", false), onlyScheduled = sp.getBoolean("schedOnly", false),
            ),
        )
    }

    private fun save(s: AppSettings) {
        val e = s.engine
        val customUa = e.userAgent.takeIf { it != EngineSettings.UA_DESKTOP && it != EngineSettings.UA_MOBILE } ?: ""
        sp.edit()
            .putInt("threads", e.threads).putInt("maxConcurrent", e.maxConcurrent)
            .putBoolean("advancedMethod", e.advancedMethod).putInt("partsPerThread", e.partsPerThread)
            .putBoolean("workStealing", e.workStealing).putLong("minSplitBytes", e.minSplitBytes)
            .putLong("globalSpeedLimit", e.globalSpeedLimit).putInt("maxRetries", e.maxRetries)
            .putLong("retryDelayMs", e.retryDelayMs).putLong("stallTimeoutMs", e.stallTimeoutMs)
            .putBoolean("forceHttp11", e.forceHttp11).putBoolean("preallocate", e.preallocate)
            .putInt("bufferBytes", e.bufferBytes).putBoolean("autoRename", e.autoRename)
            .putBoolean("adaptiveThreads", e.adaptiveThreads).putString("customUa", customUa)
            .putString("proxyType", e.proxy.type.name).putString("proxyHost", e.proxy.host).putInt("proxyPort", e.proxy.port)
            .putString("proxyUser", e.proxy.user).putString("proxyPass", e.proxy.password)
            .putBoolean("trustAllCerts", e.trustAllCerts)
            .putString("downloadDir", s.downloadDir).putString("theme", s.theme.name)
            .putBoolean("dynamicColor", s.dynamicColor).putBoolean("speedInBits", s.speedInBits)
            .putBoolean("wifiOnly", s.wifiOnly).putBoolean("wakeLock", s.wakeLock).putBoolean("wifiLock", s.wifiLock)
            .putBoolean("notifyOnComplete", s.notifyOnComplete).putBoolean("clipboardPrompt", s.clipboardPrompt)
            .putBoolean("desktopUa", s.desktopUa)
            .putLong("dailyLimitBytes", e.dailyLimitBytes).putBoolean("mediaToMp4", e.mediaToMp4)
            .putString("domainThreads", s.domainThreadsText)
            .putBoolean("categorize", s.categorize).putString("renameRules", s.renameRules)
            .putBoolean("autoExtract", s.autoExtract).putBoolean("deleteArchive", s.deleteArchiveAfterExtract)
            .putString("moveCompletedTo", s.moveCompletedTo).putBoolean("exitWhenAllDone", s.exitWhenAllDone)
            .putString("searchEngine", s.searchEngine).putBoolean("adBlock", s.adBlock).putString("adSubs", s.adSubs)
            .putBoolean("blockPopups", s.blockPopups).putBoolean("sniffMedia", s.sniffMedia)
            .putBoolean("schedEnabled", s.schedule.enabled).putString("schedStart", s.schedule.start).putString("schedStop", s.schedule.stop)
            .putInt("schedDays", s.schedule.days).putBoolean("schedWifi", s.schedule.wifiOnly)
            .putBoolean("schedCharging", s.schedule.chargingOnly).putBoolean("schedOnly", s.schedule.onlyScheduled)
            .apply()
    }
}
