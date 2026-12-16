package com.cranecloud.yunsuo.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.BuildConfig
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.data.AppSettings
import com.cranecloud.yunsuo.data.ThemeMode
import com.cranecloud.yunsuo.engine.EngineSettings
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.data.Schedule
import com.cranecloud.yunsuo.data.parseDomainThreads
import com.cranecloud.yunsuo.auto.Scheduler
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import com.cranecloud.yunsuo.engine.ProxyConfig
import com.cranecloud.yunsuo.engine.ProxyType

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(onBack: () -> Unit, initialQuery: String = "", focusSearch: Boolean = false, onNav: (com.cranecloud.yunsuo.Screen) -> Unit = {}) {
    val ctx = LocalContext.current
    val repo = ctx.app.settings
    val s by repo.state.collectAsState()
    fun set(f: (AppSettings) -> AppSettings) { repo.update(f); ctx.app.applySettings() }
    fun eng(f: (EngineSettings) -> EngineSettings) = set { it.copy(engine = f(it.engine)) }
    var proxyDialog by remember { mutableStateOf(false) }
    var uaDialog by remember { mutableStateOf(false) }
    var textDialog by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf(initialQuery) }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(focusSearch) { if (focusSearch) runCatching { searchFocus.requestFocus() } }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val o = org.json.JSONObject().put("app", "YunSuo").put("version", BuildConfig.VERSION_NAME)
                .put("settings", org.json.JSONObject(repo.exportJson()))
                .put("tasks", org.json.JSONArray(ctx.app.manager.exportUnfinished()))
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(o.toString(2).toByteArray()) }
        }.onSuccess { Toast.makeText(ctx, "已备份", Toast.LENGTH_SHORT).show() }.onFailure { Toast.makeText(ctx, "备份失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val o = org.json.JSONObject(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
            o.optJSONObject("settings")?.let { repo.importJson(it.toString()) }
            val n = o.optJSONArray("tasks")?.let { ctx.app.manager.importTasks(it.toString()) } ?: 0
            ctx.app.applySettings()
            n
        }.onSuccess { Toast.makeText(ctx, "已恢复设置和 $it 个任务", Toast.LENGTH_SHORT).show() }.onFailure { Toast.makeText(ctx, "恢复失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val ignoringBattery = pm.isIgnoringBatteryOptimizations(ctx.packageName)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        CompositionLocalProvider(LocalQuery provides query.trim()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item {
                OutlinedTextField(query, { query = it }, placeholder = { Text("搜索设置") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, modifier = Modifier.fillMaxWidth().focusRequester(searchFocus), shape = RoundedCornerShape(28.dp))
            }
            item {
                Section("速度", "默认线程数 同时下载任务数 高级下载法 每线程分块数 末尾动态劈块 限流时自动降线程 强制 HTTP/1.1 预分配文件 写入缓冲 全局限速 按域名线程数") {
                    SettingRow("按域名线程数", if (s.domainThreadsText.isBlank()) "某些网站限制连接数时单独设置" else s.domainThreadsText.lines().filter { it.isNotBlank() }.joinToString("，")) { textDialog = "domain" }
                    SliderRow("默认线程数", s.engine.threads, 1..32) { v -> eng { it.copy(threads = v) } }
                    SliderRow("同时下载任务数", s.engine.maxConcurrent, 1..30) { v -> eng { it.copy(maxConcurrent = v) } }
                    SwitchRow("高级下载法", "把文件切成线程数 × ${s.engine.partsPerThread} 个小块排队，跑完一块马上领下一块（1DM 同款）", s.engine.advancedMethod) { v -> eng { it.copy(advancedMethod = v) } }
                    if (s.engine.advancedMethod) SliderRow("每线程分块数", s.engine.partsPerThread, 1..8) { v -> eng { it.copy(partsPerThread = v) } }
                    SwitchRow("末尾动态劈块", "空闲线程把最慢那块的剩余部分对半劈走，消灭「最后 1% 卡半天」", s.engine.workStealing) { v -> eng { it.copy(workStealing = v) } }
                    SwitchRow("限流时自动降线程", "服务器返回 429/503 时减少连接，恢复后再加回", s.engine.adaptiveThreads) { v -> eng { it.copy(adaptiveThreads = v) } }
                    SwitchRow("强制 HTTP/1.1", "让每个线程走独立 TCP 连接；HTTP/2 会把所有线程挤进一条连接", s.engine.forceHttp11) { v -> eng { it.copy(forceHttp11 = v) } }
                    SwitchRow("预分配文件", "开始前一次性占好空间，写入更稳", s.engine.preallocate) { v -> eng { it.copy(preallocate = v) } }
                    ChipRow("写入缓冲", listOf(256, 512, 1024, 2048).map { "${it}K" to (it * 1024) }, s.engine.bufferBytes) { v -> eng { it.copy(bufferBytes = v) } }
                    SwitchRow("全局限速", if (s.speedLimitOn) speedLabel(s.speedLimitKb) else "不限速", s.speedLimitOn) { v -> set { it.copy(speedLimitOn = v) } }
                    if (s.speedLimitOn) LimitRow(s.speedLimitKb * 1024L) { v -> set { it.copy(speedLimitKb = (v / 1024).toInt().coerceAtLeast(1)) } }
                }
            }
            item {
                Section("连接与重试", "重试次数 卡住多久重连 代理 User-Agent 忽略证书错误") {
                    ChipRow("重试次数", listOf("不重试" to 0, "无限" to -1, "5" to 5, "20" to 20, "100" to 100), s.engine.maxRetries) { v -> eng { it.copy(maxRetries = v) } }
                    ChipRow("卡住多久重连", listOf("10秒" to 10_000L, "20秒" to 20_000L, "40秒" to 40_000L), s.engine.stallTimeoutMs) { v -> eng { it.copy(stallTimeoutMs = v) } }
                    SettingRow("代理", if (s.proxyEnabled) proxyLabel(s.proxy) else "不使用" + if (s.proxy.host.isNotBlank()) "（已保存 ${s.proxy.host}）" else "") { proxyDialog = true }
                    SettingRow("User-Agent", when (s.engine.userAgent) { EngineSettings.UA_MOBILE -> "手机"; EngineSettings.UA_DESKTOP -> "电脑"; else -> "自定义" }) { uaDialog = true }
                    SwitchRow("忽略证书错误", "仅在自签名证书的内网服务器上开启", s.engine.trustAllCerts) { v -> eng { it.copy(trustAllCerts = v) } }
                }
            }
            item {
                Section("下载", "保存位置 同名自动改名 仅 Wi-Fi 下载 唤醒锁 Wi-Fi 锁 关闭电池优化 完成通知 每日流量上限 智能下载 剪贴板") {
                    SettingRow("保存位置", s.downloadDir) {}
                    OutlinedTextField(s.downloadDir, { v -> set { it.copy(downloadDir = v) } }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                    SwitchRow("同名自动改名", "已存在同名文件时保存为「名字 (1)」", s.engine.autoRename) { v -> eng { it.copy(autoRename = v) } }
                    SwitchRow("仅 Wi-Fi 下载", "流量网络下暂不开始新任务", s.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }
                    SwitchRow("唤醒锁", "锁屏时保持 CPU 运行", s.wakeLock) { v -> set { it.copy(wakeLock = v) } }
                    SwitchRow("Wi-Fi 锁", "锁屏时保持 Wi-Fi 高性能", s.wifiLock) { v -> set { it.copy(wifiLock = v) } }
                    if (!ignoringBattery) SettingRow("关闭电池优化", "防止后台下载被系统杀掉（强烈建议）") {
                        runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                        }
                    }
                    SwitchRow("完成通知", null, s.notifyOnComplete) { v -> set { it.copy(notifyOnComplete = v) } }
                    SwitchRow("智能下载", "打开云梭时，如果剪贴板里有新链接，弹出「一键下载」", s.clipboardPrompt) { v -> set { it.copy(clipboardPrompt = v) } }
                    ChipRow("每日流量上限", listOf("不限" to 0L, "1G" to (1L shl 30), "5G" to (5L shl 30), "20G" to (20L shl 30), "50G" to (50L shl 30)), s.engine.dailyLimitBytes) { v -> eng { it.copy(dailyLimitBytes = v) } }
                    if (s.engine.dailyLimitBytes > 0) Text("今天已下载 ${Fmt.size(ctx.app.manager.trafficToday)}" + if (ctx.app.manager.trafficBlocked) "，已达上限，明天自动恢复" else "",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("下完自动处理", "按类型分文件夹 重命名规则 自动解压 删除压缩包 移动到 全部完成后退出 流媒体 MP4 合并") {
                    SwitchRow("按类型分文件夹", "视频、音乐、图片、文档、压缩包、安装包各进各的子文件夹", s.categorize) { v -> set { it.copy(categorize = v) } }
                    SettingRow("重命名规则", if (s.renameRules.isBlank()) "用正则批量改文件名，例如去掉网站前缀" else "${s.renameRules.lines().count { "=>" in it }} 条规则") { textDialog = "rename" }
                    SwitchRow("自动解压", "zip / 7z 下完自动解压到同名文件夹（zip 自动识别 GBK 文件名）", s.autoExtract) { v -> set { it.copy(autoExtract = v) } }
                    if (s.autoExtract) SwitchRow("解压后删除压缩包", null, s.deleteArchiveAfterExtract) { v -> set { it.copy(deleteArchiveAfterExtract = v) } }
                    SettingRow("下完移动到", s.moveCompletedTo.ifBlank { "不移动" }) { textDialog = "move" }
                    SwitchRow("流媒体转成 MP4", "m3u8 下完把 TS 无损转封装成 MP4（关掉则保留 .ts）", s.engine.mediaToMp4) { v -> eng { it.copy(mediaToMp4 = v) } }
                    SwitchRow("全部完成后退出", "所有任务下完后关闭云梭，省电", s.exitWhenAllDone) { v -> set { it.copy(exitWhenAllDone = v) } }
                }
            }
            item {
                val sc = s.schedule
                fun sch(f: (Schedule) -> Schedule) = set { it.copy(schedule = f(it.schedule)) }
                Section("定时器", "定时器 计划 开始时间 停止时间 星期 仅充电 仅 Wi-Fi 夜间") {
                    SwitchRow("启用定时下载", "到点自动开始，到点自动暂停；适合夜间闲时流量", sc.enabled) { v -> sch { it.copy(enabled = v) } }
                    if (sc.enabled) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                            TimeField("开始", sc.start, Modifier.weight(1f)) { v -> sch { it.copy(start = v) } }
                            TimeField("停止（空 = 不停）", sc.stop, Modifier.weight(1f)) { v -> sch { it.copy(stop = v) } }
                        }
                        Text("星期", modifier = Modifier.padding(top = 4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf("一", "二", "三", "四", "五", "六", "日").forEachIndexed { i, d ->
                                val on = sc.days and (1 shl i) != 0
                                FilterChip(on, { sch { it.copy(days = it.days xor (1 shl i)) } }, label = { Text(d) })
                            }
                        }
                        SwitchRow("只开始「加入计划」的任务", "关闭则到点开始所有未完成任务", sc.onlyScheduled) { v -> sch { it.copy(onlyScheduled = v) } }
                        SwitchRow("仅充电时", null, sc.chargingOnly) { v -> sch { it.copy(chargingOnly = v) } }
                        SwitchRow("仅 Wi-Fi 时", null, sc.wifiOnly) { v -> sch { it.copy(wifiOnly = v) } }
                        val am = ctx.getSystemService(android.app.AlarmManager::class.java)
                        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) SettingRow("允许精确闹钟", "不开的话系统可能推迟几分钟触发") {
                            runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))) }
                        }
                        Scheduler.next(sc.start, sc.days)?.let { t ->
                            Text("下次开始：" + java.text.SimpleDateFormat("M月d日 E HH:mm", java.util.Locale.CHINA).format(java.util.Date(t)), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            item {
                Section("备份与外部控制", "备份 恢复 导出 导入 Tasker 快捷开关 磁贴 adb") {
                    SettingRow("备份设置和未完成任务", "存成一个 JSON 文件") { backupLauncher.launch("云梭备份.json") }
                    SettingRow("从备份恢复", "设置会被覆盖，任务会合并进来") { restoreLauncher.launch(arrayOf("application/json", "*/*")) }
                    SettingRow("Tasker / 自动化", "广播 com.cranecloud.yunsuo.action.START_ALL / PAUSE_ALL / ADD（extra: url、filename、dir），点击复制") {
                        copyText(ctx, "am broadcast -a com.cranecloud.yunsuo.action.START_ALL -n ${ctx.packageName}/.auto.ExternalReceiver")
                    }
                    Text("下拉通知栏编辑快捷开关，可以加「云梭下载」磁贴：点一下就用剪贴板里的链接新建下载。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("浏览器", "浏览器 搜索引擎 广告拦截 规则订阅 弹窗 嗅探 视频 书签 历史 白名单 扩展 火狐 插件 站点") {
                    ChipRow("搜索引擎", listOf("必应" to "bing", "百度" to "baidu", "谷歌" to "google", "搜狗" to "sogou"), s.searchEngine) { v -> set { it.copy(searchEngine = v) } }
                    SwitchRow("广告拦截", "云梭自己的规则体系：内置规则 + 订阅 + 成人站弹窗规则组", s.adBlock) { v -> set { it.copy(adBlock = v) } }
                    SwitchRow("视频嗅探", "自动发现网页里的 m3u8 / mp4 / 音频（不嗅探 YouTube）", s.sniffMedia) { v -> set { it.copy(sniffMedia = v) } }
                    SettingRow("浏览器设置", "常规、书签、显示、隐私、网站权限、无障碍、高级") { onNav(com.cranecloud.yunsuo.Screen.BrowserPage("main")) }
                    SettingRow("管理广告拦截规则", "订阅、内置规则组、自定义规则、白名单 · 当前 ${com.cranecloud.yunsuo.browser.AdBlock.ruleCount} 条") { onNav(com.cranecloud.yunsuo.Screen.BrowserPage("adrules")) }
                    SettingRow("扩展", "安装火狐扩展（addons.mozilla.org 链接或本地 .xpi）") { onNav(com.cranecloud.yunsuo.Screen.BrowserPage("extensions")) }
                }
            }
            item {
                Section("外观", "主题 动态取色 速度用 bit/s 显示") {
                    ChipRow("主题", listOf("跟随系统" to ThemeMode.SYSTEM, "浅色" to ThemeMode.LIGHT, "深色" to ThemeMode.DARK), s.theme) { v -> set { it.copy(theme = v) } }
                    if (Build.VERSION.SDK_INT >= 31) SwitchRow("动态取色", "跟随壁纸颜色（Material You）", s.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
                    SwitchRow("速度用 bit/s 显示", "例如 100 Mbps 而不是 12.5 MB/s", s.speedInBits) { v -> set { it.copy(speedInBits = v) } }
                }
            }
            item {
                Section("关于", "关于 版本") {
                    Text("云梭 ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
                    Text("免费 32 线程 · 动态分块 · 末尾劈块 · M3U8 / DASH / BT · 无广告", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        }
    }

    when (textDialog) {
        "domain" -> TextDialog("按域名线程数", "每行一个：域名=线程数\n例如 pan.example.com=4（子域名也生效）", s.domainThreadsText, { textDialog = null }) { t ->
            set { it.copy(domainThreadsText = t, engine = it.engine.copy(domainThreads = parseDomainThreads(t))) }; textDialog = null
        }
        "rename" -> TextDialog("重命名规则", "每行一条：正则 => 替换，新建任务时依次套用\n例如：^\\[.*?\\]\\s* =>（去掉开头的 [网站名]）", s.renameRules, { textDialog = null }) { t ->
            set { it.copy(renameRules = t) }; textDialog = null
        }
        "adsubs" -> TextDialog("广告规则订阅", "每行一个地址，支持 hosts 和 AdBlock「||域名^」格式\n默认 anti-AD（国内网站规则多）", s.adSubs, { textDialog = null }) { t ->
            set { it.copy(adSubs = t.trim()) }; textDialog = null
            com.cranecloud.yunsuo.browser.AdBlock.refreshAsync(ctx, t.trim()) {}
        }
        "move" -> TextDialog("下完移动到", "填目录路径，空 = 不移动\n例如 /storage/emulated/0/Movies", s.moveCompletedTo, { textDialog = null }) { t ->
            set { it.copy(moveCompletedTo = t.trim()) }; textDialog = null
        }
    }

    if (proxyDialog) ProxyDialog(if (s.proxyEnabled) s.proxy else s.proxy.copy(type = ProxyType.NONE), { proxyDialog = false }) { p ->
        set { if (p.type == ProxyType.NONE) it.copy(proxyEnabled = false) else it.copy(proxy = p, proxyEnabled = p.host.isNotBlank()) }; proxyDialog = false
    }
    if (uaDialog) UaDialog(s.engine.userAgent, { uaDialog = false }) { ua -> set { it.copy(desktopUa = ua == EngineSettings.UA_DESKTOP, engine = it.engine.copy(userAgent = ua)) }; uaDialog = false }
}

val LocalQuery = compositionLocalOf { "" }

@Composable
private fun matches(vararg texts: String?): Boolean {
    val q = LocalQuery.current
    return q.isEmpty() || texts.any { it?.contains(q, ignoreCase = true) == true }
}

/** 搜索时只显示关键词里含搜索词的分组。 */
@Composable
private fun Section(title: String, keywords: String, content: @Composable ColumnScope.() -> Unit) {
    val q = LocalQuery.current
    if (q.isNotEmpty() && !title.contains(q, true) && !keywords.contains(q, true)) return
    if (q.isNotEmpty() && title.contains(q, true)) CompositionLocalProvider(LocalQuery provides "") { Card(title, content) }
    else Card(title, content)
}

@Composable
private fun TimeField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    var t by remember(value) { mutableStateOf(value) }
    OutlinedTextField(t, { v ->
        t = v.filter { it.isDigit() || it == ':' }.take(5)
        if (t.isEmpty() || t.matches(Regex("([01]?\\d|2[0-3]):[0-5]\\d"))) onChange(t)
    }, label = { Text(label) }, placeholder = { Text("23:00") }, singleLine = true, modifier = modifier, shape = RoundedCornerShape(14.dp),
        isError = t.isNotEmpty() && !t.matches(Regex("([01]?\\d|2[0-3]):[0-5]\\d")))
}

@Composable
private fun TextDialog(title: String, hint: String, value: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(t, { t = it }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton({ onSave(t) }) { Text("保存") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

private fun proxyLabel(p: ProxyConfig) = if (p.type == ProxyType.NONE || p.host.isBlank()) "不使用" else "${p.type.name} ${p.host}:${p.port}"

@Composable
private fun SliderRow(title: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    if (!matches(title)) return
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f))
            Text("${v.toInt()}", fontWeight = FontWeight.Black, fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(v, { v = it }, valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceAtLeast(0),
            onValueChangeFinished = { onChange(v.toInt()) })
    }
}

@Composable
private fun SwitchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    if (!matches(title, sub)) return
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            sub?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onChange)
    }
}

@Composable
private fun SettingRow(title: String, sub: String, onClick: () -> Unit) {
    if (!matches(title, sub)) return
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title)
        Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChipRow(title: String, options: List<Pair<String, T>>, value: T, onChange: (T) -> Unit) {
    if (!matches(title)) return
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(title)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (label, v) -> FilterChip(value == v, { onChange(v) }, label = { Text(label) }) }
        }
    }
}

@Composable
private fun LimitRow(bps: Long, onChange: (Long) -> Unit) {
    var t by remember(bps) { mutableStateOf(if (bps > 0) (bps / 1024).toString() else "") }
    Column(Modifier.padding(vertical = 6.dp)) {
        Text("全局限速")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(t, { t = it.filter(Char::isDigit) }, placeholder = { Text("KB/s，空 = 不限") }, singleLine = true,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            TextButton({ onChange((t.toLongOrNull() ?: 0) * 1024) }) { Text("应用") }
        }
    }
}

@Composable
private fun ProxyDialog(p: ProxyConfig, onDismiss: () -> Unit, onSave: (ProxyConfig) -> Unit) {
    var type by remember { mutableStateOf(p.type) }
    var host by remember { mutableStateOf(p.host) }
    var port by remember { mutableStateOf(if (p.port > 0) p.port.toString() else "") }
    var user by remember { mutableStateOf(p.user) }
    var pass by remember { mutableStateOf(p.password) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("代理") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("不用" to ProxyType.NONE, "HTTP" to ProxyType.HTTP, "SOCKS5" to ProxyType.SOCKS).forEach { (l, t) ->
                        FilterChip(type == t, { type = t }, label = { Text(l) })
                    }
                }
                if (type != ProxyType.NONE) {
                    OutlinedTextField(host, { host = it.trim() }, label = { Text("主机") }, singleLine = true)
                    OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("端口") }, singleLine = true)
                    OutlinedTextField(user, { user = it }, label = { Text("用户名（可选）") }, singleLine = true)
                    OutlinedTextField(pass, { pass = it }, label = { Text("密码（可选）") }, singleLine = true)
                }
            }
        },
        confirmButton = { TextButton({ onSave(ProxyConfig(type, host, port.toIntOrNull() ?: 0, user, pass)) }) { Text("保存") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
private fun UaDialog(ua: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var custom by remember { mutableStateOf(if (ua != EngineSettings.UA_MOBILE && ua != EngineSettings.UA_DESKTOP) ua else "") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("User-Agent") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ onSave(EngineSettings.UA_MOBILE) }) { Text("手机（默认）") }
                TextButton({ onSave(EngineSettings.UA_DESKTOP) }) { Text("电脑") }
                OutlinedTextField(custom, { custom = it }, label = { Text("自定义") }, maxLines = 3)
            }
        },
        confirmButton = { TextButton({ if (custom.isNotBlank()) onSave(custom.trim()) else onDismiss() }) { Text("保存自定义") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
