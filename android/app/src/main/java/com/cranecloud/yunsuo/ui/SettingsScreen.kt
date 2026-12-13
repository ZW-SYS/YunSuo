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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.BuildConfig
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.data.AppSettings
import com.cranecloud.yunsuo.data.ThemeMode
import com.cranecloud.yunsuo.engine.EngineSettings
import com.cranecloud.yunsuo.engine.ProxyConfig
import com.cranecloud.yunsuo.engine.ProxyType

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val repo = ctx.app.settings
    val s by repo.state.collectAsState()
    fun set(f: (AppSettings) -> AppSettings) { repo.update(f); ctx.app.applySettings() }
    fun eng(f: (EngineSettings) -> EngineSettings) = set { it.copy(engine = f(it.engine)) }
    var proxyDialog by remember { mutableStateOf(false) }
    var uaDialog by remember { mutableStateOf(false) }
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
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Card("速度") {
                    SliderRow("默认线程数", s.engine.threads, 1..32) { v -> eng { it.copy(threads = v) } }
                    SliderRow("同时下载任务数", s.engine.maxConcurrent, 1..30) { v -> eng { it.copy(maxConcurrent = v) } }
                    SwitchRow("高级下载法", "把文件切成线程数 × ${s.engine.partsPerThread} 个小块排队，跑完一块马上领下一块（1DM 同款）", s.engine.advancedMethod) { v -> eng { it.copy(advancedMethod = v) } }
                    if (s.engine.advancedMethod) SliderRow("每线程分块数", s.engine.partsPerThread, 1..8) { v -> eng { it.copy(partsPerThread = v) } }
                    SwitchRow("末尾动态劈块", "空闲线程把最慢那块的剩余部分对半劈走，消灭「最后 1% 卡半天」", s.engine.workStealing) { v -> eng { it.copy(workStealing = v) } }
                    SwitchRow("限流时自动降线程", "服务器返回 429/503 时减少连接，恢复后再加回", s.engine.adaptiveThreads) { v -> eng { it.copy(adaptiveThreads = v) } }
                    SwitchRow("强制 HTTP/1.1", "让每个线程走独立 TCP 连接；HTTP/2 会把所有线程挤进一条连接", s.engine.forceHttp11) { v -> eng { it.copy(forceHttp11 = v) } }
                    SwitchRow("预分配文件", "开始前一次性占好空间，写入更稳", s.engine.preallocate) { v -> eng { it.copy(preallocate = v) } }
                    ChipRow("写入缓冲", listOf(256, 512, 1024, 2048).map { "${it}K" to (it * 1024) }, s.engine.bufferBytes) { v -> eng { it.copy(bufferBytes = v) } }
                    LimitRow(s.engine.globalSpeedLimit) { v -> eng { it.copy(globalSpeedLimit = v) } }
                }
            }
            item {
                Card("连接与重试") {
                    ChipRow("重试次数", listOf("无限" to -1, "5" to 5, "20" to 20, "100" to 100), s.engine.maxRetries) { v -> eng { it.copy(maxRetries = v) } }
                    ChipRow("卡住多久重连", listOf("10秒" to 10_000L, "20秒" to 20_000L, "40秒" to 40_000L), s.engine.stallTimeoutMs) { v -> eng { it.copy(stallTimeoutMs = v) } }
                    SettingRow("代理", proxyLabel(s.engine.proxy)) { proxyDialog = true }
                    SettingRow("User-Agent", when (s.engine.userAgent) { EngineSettings.UA_MOBILE -> "手机"; EngineSettings.UA_DESKTOP -> "电脑"; else -> "自定义" }) { uaDialog = true }
                    SwitchRow("忽略证书错误", "仅在自签名证书的内网服务器上开启", s.engine.trustAllCerts) { v -> eng { it.copy(trustAllCerts = v) } }
                }
            }
            item {
                Card("下载") {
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
                }
            }
            item {
                Card("外观") {
                    ChipRow("主题", listOf("跟随系统" to ThemeMode.SYSTEM, "浅色" to ThemeMode.LIGHT, "深色" to ThemeMode.DARK), s.theme) { v -> set { it.copy(theme = v) } }
                    if (Build.VERSION.SDK_INT >= 31) SwitchRow("动态取色", "跟随壁纸颜色（Material You）", s.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
                    SwitchRow("速度用 bit/s 显示", "例如 100 Mbps 而不是 12.5 MB/s", s.speedInBits) { v -> set { it.copy(speedInBits = v) } }
                }
            }
            item {
                Card("关于") {
                    Text("云梭 ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
                    Text("免费 32 线程 · 动态分块 · 末尾劈块 · 无广告", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (proxyDialog) ProxyDialog(s.engine.proxy, { proxyDialog = false }) { p -> eng { it.copy(proxy = p) }; proxyDialog = false }
    if (uaDialog) UaDialog(s.engine.userAgent, { uaDialog = false }) { ua -> set { it.copy(desktopUa = ua == EngineSettings.UA_DESKTOP, engine = it.engine.copy(userAgent = ua)) }; uaDialog = false }
}

private fun proxyLabel(p: ProxyConfig) = if (p.type == ProxyType.NONE || p.host.isBlank()) "不使用" else "${p.type.name} ${p.host}:${p.port}"

@Composable
private fun SliderRow(title: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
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
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title)
        Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChipRow(title: String, options: List<Pair<String, T>>, value: T, onChange: (T) -> Unit) {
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
