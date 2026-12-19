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
    // ─── 抽屉「下载」「选项」「通知」 ───
    /** 速度限制开关 + 数值（KB/s），关掉时保留数值 */
    val speedLimitOn: Boolean = false,
    val speedLimitKb: Int = 2048,
    /** 代理开关；关掉时保留填好的代理 */
    val proxyEnabled: Boolean = false,
    val proxy: ProxyConfig = ProxyConfig(),
    /** 电量低于这个百分比（且没在充电）时暂停下载，0 = 关 */
    val batteryStop: Int = 0,
    val priorityNew: Boolean = false,
    val sequential: Boolean = false,
    val disableBt: Boolean = false,
    /** BT 全局最大连接数：连太多手机发热、Socket 吃紧 */
    val btMaxConnections: Int = 200,
    val wifiOffWhenDone: Boolean = false,
    val removeWhenDone: Boolean = false,
    val notifySound: Boolean = true,
    val notifyVibrate: Boolean = false,
    val notifyHeadsUp: Boolean = false,
    // ─── 浏览器 ───
    /** 内置规则组：成人网站弹窗 / 跳转广告 */
    val adultAdBlock: Boolean = true,
    /** 自定义规则，格式同订阅（hosts、||域名^、@@||域名^） */
    val adCustomRules: String = "",
    val webDark: Boolean = false,
    val javascript: Boolean = true,
    val desktopDefault: Boolean = false,
    val forceContextMenu: Boolean = false,
    /** 网页文字缩放（%） */
    val textZoom: Int = 100,
    /** 起始页壁纸：auto（跟随主题色）/ g1..g6（内置渐变）/ image（相册图片）/ none */
    val startWallpaper: String = "auto",
    val startLogo: Boolean = true,
    val startRecent: Boolean = true,
    val restoreTabs: Boolean = true,
    val openAppLinks: Boolean = true,
    val gpc: Boolean = false,
    /** 去掉链接里的追踪参数（utm_*、fbclid…）——参考 DuckDuckGo / Brave */
    val stripParams: Boolean = true,
    /** 加密 DNS（DoH）：off / ali / tencent / cloudflare / google */
    val doh: String = "off",
    /** 切到后台或锁屏时继续播放网页音视频；全屏视频回桌面进画中画——参考 FOSS Browser / Brave */
    val bgPlay: Boolean = true,
    val pip: Boolean = true,
    val httpsOnly: Boolean = false,
    val strictTracking: Boolean = false,
    val clearOnExit: Boolean = false,
    /** 普通标签不记录浏览历史（Cookie、登录照常保留；与无痕模式不同） */
    val noHistory: Boolean = false,
    /** 内置规则组「追踪器拦截」（Obscura 列表） */
    val trackerBlock: Boolean = true,
    /** 防指纹：GeckoView 指纹保护 + 隐藏 navigator.webdriver */
    val antiFingerprint: Boolean = false,
    /** 网站权限默认值：ask / block（通知只有 block） */
    val permLocation: String = "ask",
    val permCamera: String = "ask",
    val permMic: String = "ask",
    val autoplay: String = "block",
) {
    /** 引擎设置里由开关派生出来的部分 */
    fun normalized(): AppSettings = copy(engine = engine.copy(
        globalSpeedLimit = if (speedLimitOn) speedLimitKb.coerceAtLeast(1) * 1024L else 0L,
        proxy = if (proxyEnabled && proxy.type != ProxyType.NONE && proxy.host.isNotBlank()) proxy else ProxyConfig(),
        sequential = sequential, newFirst = priorityNew,
    ))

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
    private val _state = MutableStateFlow(load().normalized())
    val state: StateFlow<AppSettings> = _state
    val value get() = _state.value

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_state.value).normalized()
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
        _state.value = load().normalized()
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
            speedLimitOn = sp.getBoolean("speedLimitOn", sp.getLong("globalSpeedLimit", 0) > 0),
            speedLimitKb = sp.getInt("speedLimitKb", sp.getLong("globalSpeedLimit", 0).takeIf { it > 0 }?.let { (it / 1024).toInt() } ?: 2048),
            proxyEnabled = sp.getBoolean("proxyEnabled", sp.getString("proxyType", "NONE") != "NONE"),
            proxy = ProxyConfig(
                type = runCatching { ProxyType.valueOf(sp.getString("proxyType", "NONE")!!) }.getOrDefault(ProxyType.NONE),
                host = sp.getString("proxyHost", "")!!, port = sp.getInt("proxyPort", 0),
                user = sp.getString("proxyUser", "")!!, password = sp.getString("proxyPass", "")!!,
            ),
            batteryStop = sp.getInt("batteryStop", 0),
            priorityNew = sp.getBoolean("priorityNew", false),
            sequential = sp.getBoolean("sequential", false),
            disableBt = sp.getBoolean("disableBt", false),
            btMaxConnections = sp.getInt("btMaxConnections", 200),
            wifiOffWhenDone = sp.getBoolean("wifiOffWhenDone", false),
            removeWhenDone = sp.getBoolean("removeWhenDone", false),
            notifySound = sp.getBoolean("notifySound", true),
            notifyVibrate = sp.getBoolean("notifyVibrate", false),
            notifyHeadsUp = sp.getBoolean("notifyHeadsUp", false),
            adultAdBlock = sp.getBoolean("adultAdBlock", true),
            adCustomRules = sp.getString("adCustomRules", "")!!,
            webDark = sp.getBoolean("webDark", false),
            javascript = sp.getBoolean("javascript", true),
            desktopDefault = sp.getBoolean("desktopDefault", false),
            forceContextMenu = sp.getBoolean("forceContextMenu", false),
            textZoom = sp.getInt("textZoom", 100),
            startWallpaper = sp.getString("startWallpaper", "auto")!!,
            startLogo = sp.getBoolean("startLogo", true),
            startRecent = sp.getBoolean("startRecent", true),
            restoreTabs = sp.getBoolean("restoreTabs", true),
            openAppLinks = sp.getBoolean("openAppLinks", true),
            gpc = sp.getBoolean("gpc", false),
            stripParams = sp.getBoolean("stripParams", true),
            doh = sp.getString("doh", "off")!!,
            bgPlay = sp.getBoolean("bgPlay", true),
            pip = sp.getBoolean("pip", true),
            httpsOnly = sp.getBoolean("httpsOnly", false),
            strictTracking = sp.getBoolean("strictTracking", false),
            clearOnExit = sp.getBoolean("clearOnExit", false),
            noHistory = sp.getBoolean("noHistory", false),
            trackerBlock = sp.getBoolean("trackerBlock", true),
            antiFingerprint = sp.getBoolean("antiFingerprint", false),
            permLocation = sp.getString("permLocation", "ask")!!,
            permCamera = sp.getString("permCamera", "ask")!!,
            permMic = sp.getString("permMic", "ask")!!,
            autoplay = sp.getString("autoplay", "block")!!,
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
            .putString("proxyType", s.proxy.type.name).putString("proxyHost", s.proxy.host).putInt("proxyPort", s.proxy.port)
            .putString("proxyUser", s.proxy.user).putString("proxyPass", s.proxy.password).putBoolean("proxyEnabled", s.proxyEnabled)
            .putBoolean("speedLimitOn", s.speedLimitOn).putInt("speedLimitKb", s.speedLimitKb)
            .putInt("batteryStop", s.batteryStop).putBoolean("priorityNew", s.priorityNew).putBoolean("sequential", s.sequential)
            .putBoolean("disableBt", s.disableBt).putInt("btMaxConnections", s.btMaxConnections).putBoolean("wifiOffWhenDone", s.wifiOffWhenDone).putBoolean("removeWhenDone", s.removeWhenDone)
            .putBoolean("notifySound", s.notifySound).putBoolean("notifyVibrate", s.notifyVibrate).putBoolean("notifyHeadsUp", s.notifyHeadsUp)
            .putBoolean("adultAdBlock", s.adultAdBlock).putString("adCustomRules", s.adCustomRules)
            .putBoolean("webDark", s.webDark).putBoolean("javascript", s.javascript).putBoolean("desktopDefault", s.desktopDefault)
            .putBoolean("forceContextMenu", s.forceContextMenu).putInt("textZoom", s.textZoom)
            .putString("startWallpaper", s.startWallpaper).putBoolean("startLogo", s.startLogo).putBoolean("startRecent", s.startRecent)
            .putBoolean("restoreTabs", s.restoreTabs).putBoolean("openAppLinks", s.openAppLinks)
            .putBoolean("gpc", s.gpc).putBoolean("stripParams", s.stripParams).putString("doh", s.doh).putBoolean("bgPlay", s.bgPlay).putBoolean("pip", s.pip).putBoolean("httpsOnly", s.httpsOnly).putBoolean("strictTracking", s.strictTracking)
            .putBoolean("clearOnExit", s.clearOnExit).putBoolean("noHistory", s.noHistory)
            .putBoolean("trackerBlock", s.trackerBlock).putBoolean("antiFingerprint", s.antiFingerprint).putString("permLocation", s.permLocation).putString("permCamera", s.permCamera)
            .putString("permMic", s.permMic).putString("autoplay", s.autoplay)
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
