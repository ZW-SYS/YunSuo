package com.cranecloud.yunsuo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.Screen
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.data.AppSettings
import com.cranecloud.yunsuo.data.ThemeMode
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.TaskView

/** 抽屉和设置页共用同一份设置：改完立即应用到引擎 / 服务 / 浏览器 */
fun updateSettings(ctx: Context, f: (AppSettings) -> AppSettings) {
    ctx.app.settings.update(f)
    ctx.app.applySettings()
}

/** SAF 选的文件夹换成真实路径（内置存储 / SD 卡），引擎用文件路径写入 */
fun treeUriToPath(uri: Uri): String? = runCatching {
    val id = DocumentsContract.getTreeDocumentId(uri)
    val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "")
    val root = if (vol.equals("primary", true)) "/storage/emulated/0" else "/storage/$vol"
    if (rel.isBlank()) root else "$root/$rel"
}.getOrNull()

/** 「授予文件夹权限」：选下载文件夹（SAF）或所有文件访问权限 */
@Composable
fun FolderPermissionDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val path = treeUriToPath(uri)
        if (path != null) { updateSettings(ctx) { it.copy(downloadDir = path) }; Toast.makeText(ctx, "下载位置：$path", Toast.LENGTH_LONG).show() }
        else Toast.makeText(ctx, "这个文件夹不能用作下载位置", Toast.LENGTH_SHORT).show()
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.FolderShared, null) },
        title = { Text("授予文件夹权限") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("选一个文件夹作为下载位置（系统会记住授权）。下载到「下载」以外的公共目录时，Android 11 起还需要「所有文件访问权限」。", fontSize = 13.sp)
                FilledTonalButton({ pick.launch(null) }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.CreateNewFolder, null); Spacer(Modifier.width(6.dp)); Text("选择下载文件夹") }
                if (Build.VERSION.SDK_INT >= 30) {
                    val granted = android.os.Environment.isExternalStorageManager()
                    OutlinedButton({
                        runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                            .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                        onDismiss()
                    }, Modifier.fillMaxWidth()) { Text(if (granted) "所有文件访问权限：已授予" else "授予所有文件访问权限") }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("关闭") } },
    )
}

@Composable
fun HomeDrawer(views: List<TaskView>, onCategory: (Category) -> Unit, onNav: (Screen) -> Unit, onBrowser: () -> Unit, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val files = remember(views) { downloadedFiles(views) }
    val scheme = MaterialTheme.colorScheme
    var folderDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    fun set(f: (AppSettings) -> AppSettings) = updateSettings(ctx, f)

    ModalDrawerSheet(drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp), modifier = Modifier.width(320.dp)) {
        LazyColumn(contentPadding = PaddingValues(12.dp)) {
            item {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(scheme.primaryContainer, scheme.tertiaryContainer))).padding(20.dp)) {
                    Column {
                        Text("云梭", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = scheme.onPrimaryContainer)
                        Spacer(Modifier.height(4.dp))
                        Text("已下载 ${files.size} 个文件 · ${Fmt.size(files.sumOf { it.total.coerceAtLeast(0) })}", fontSize = 13.sp,
                            color = scheme.onPrimaryContainer.copy(alpha = .75f))
                    }
                }
                DrawerHeader("文件分类")
            }
            items(Category.entries) { c ->
                val list = if (c == Category.ALL) files else files.filter { it.category() == c }
                NavigationDrawerItem(
                    label = { Text(c.label) },
                    icon = {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(10.dp)).background(c.color.copy(alpha = .15f)), contentAlignment = Alignment.Center) {
                            Icon(c.icon, null, tint = c.color, modifier = Modifier.size(17.dp))
                        }
                    },
                    badge = { Text("${list.size}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = if (list.isEmpty()) scheme.outline else scheme.onSurface) },
                    selected = false, onClick = { onCategory(c) }, modifier = Modifier.height(48.dp),
                )
            }

            // ─── 下载 ───
            item {
                DrawerHeader("下载")
                DrawerRow(Icons.Rounded.Folder, "下载位置", s.downloadDir) { folderDialog = true }
                DrawerSlider(Icons.Rounded.Layers, "同时下载数", s.engine.maxConcurrent, 1..30) { v -> set { it.copy(engine = it.engine.copy(maxConcurrent = v)) } }
                DrawerSlider(Icons.Rounded.Bolt, "线程数", s.engine.threads, 1..32) { v -> set { it.copy(engine = it.engine.copy(threads = v)) } }
                DrawerSwitch(Icons.Rounded.Speed, "速度限制", if (s.speedLimitOn) speedLabel(s.speedLimitKb) else "不限速", s.speedLimitOn) { v -> set { it.copy(speedLimitOn = v) } }
                if (s.speedLimitOn) SpeedLimitSlider(s.speedLimitKb) { v -> set { it.copy(speedLimitKb = v) } }
                DrawerSwitch(Icons.Rounded.ContentPaste, "智能下载", "打开云梭时发现剪贴板里的链接就提示下载", s.clipboardPrompt) { v -> set { it.copy(clipboardPrompt = v) } }
                DrawerSwitch(Icons.Rounded.WifiOff, "所有下载完成后关闭 Wi-Fi",
                    if (Build.VERSION.SDK_INT >= 29) "Android 10 起系统不让应用直接关，会弹出 Wi-Fi 面板" else null, s.wifiOffWhenDone) { v -> set { it.copy(wifiOffWhenDone = v) } }
                DrawerSwitch(Icons.Rounded.PlaylistRemove, "下完后从列表删除", "只删记录不删文件（文件分类里也不再显示）", s.removeWhenDone) { v -> set { it.copy(removeWhenDone = v) } }
            }

            // ─── 选项 ───
            item {
                DrawerHeader("选项")
                DrawerSwitch(Icons.Rounded.Wifi, "仅 Wi-Fi", "流量网络下不开始新任务", s.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }
                DrawerSwitch(Icons.Rounded.BatteryAlert, "电量低时停止下载", if (s.batteryStop > 0) "低于 ${s.batteryStop}% 且没充电时暂停，充电后继续" else "关闭", s.batteryStop > 0) { v ->
                    set { it.copy(batteryStop = if (v) 15 else 0) }
                }
                if (s.batteryStop > 0) Row(Modifier.padding(start = 52.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10, 15, 20, 30).forEach { p -> FilterChip(s.batteryStop == p, { set { it.copy(batteryStop = p) } }, label = { Text("$p%") }) }
                }
                DrawerSwitch(Icons.Rounded.VerticalAlignTop, "优先下载", "新加的任务排到队列最前面", s.priorityNew) { v -> set { it.copy(priorityNew = v) } }
                DrawerSwitch(Icons.Rounded.VpnLock, "使用代理", if (s.proxy.host.isBlank()) "还没填代理，点设置 → 代理" else "${s.proxy.type.name} ${s.proxy.host}:${s.proxy.port}", s.proxyEnabled) { v ->
                    if (v && s.proxy.host.isBlank()) { Toast.makeText(ctx, "先填写代理服务器", Toast.LENGTH_SHORT).show(); onNav(Screen.Settings("代理")) }
                    else set { it.copy(proxyEnabled = v) }
                }
                DrawerSwitch(Icons.Rounded.Hub, "禁用 BT", "不解析种子和磁力链接", s.disableBt) { v -> set { it.copy(disableBt = v) } }
                if (!s.disableBt) {
                    Text("BT 最大连接数（越多越快，也越费电发热）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 52.dp, top = 2.dp))
                    Row(Modifier.padding(start = 52.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(50, 100, 200, 400).forEach { c -> FilterChip(s.btMaxConnections == c, { set { it.copy(btMaxConnections = c) } }, label = { Text("$c") }) }
                    }
                }
                DrawerSwitch(Icons.Rounded.FormatListNumbered, "顺序下载", "按添加顺序一个一个下；BT 按分块顺序下（可边下边播）", s.sequential) { v -> set { it.copy(sequential = v) } }
                DrawerSwitch(Icons.Rounded.Replay, "出错重试", if (s.engine.maxRetries != 0) "网络出错自动重试" else "出错就停", s.engine.maxRetries != 0) { v ->
                    set { it.copy(engine = it.engine.copy(maxRetries = if (v) -1 else 0)) }
                }
                DrawerSwitch(Icons.Rounded.NoteAdd, "创建空文件", "开始前一次性占好磁盘空间", s.engine.preallocate) { v -> set { it.copy(engine = it.engine.copy(preallocate = v)) } }
                DrawerSwitch(Icons.Rounded.Lock, "唤醒锁", "锁屏时保持 CPU 运行", s.wakeLock) { v -> set { it.copy(wakeLock = v) } }
                DrawerSwitch(Icons.Rounded.SignalWifi4Bar, "Wi-Fi 锁", "锁屏时保持 Wi-Fi 高性能", s.wifiLock) { v -> set { it.copy(wifiLock = v) } }
            }

            // ─── 通知 ───
            item {
                DrawerHeader("通知")
                DrawerSwitch(Icons.Rounded.Notifications, "通知", "下载完成 / 失败时通知", s.notifyOnComplete) { v -> set { it.copy(notifyOnComplete = v) } }
                DrawerSwitch(Icons.Rounded.VolumeUp, "声音", null, s.notifySound) { v -> set { it.copy(notifySound = v) } }
                DrawerSwitch(Icons.Rounded.Vibration, "振动", null, s.notifyVibrate) { v -> set { it.copy(notifyVibrate = v) } }
                DrawerSwitch(Icons.Rounded.PictureInPictureAlt, "悬浮通知", "完成时在屏幕顶部弹出", s.notifyHeadsUp) { v -> set { it.copy(notifyHeadsUp = v) } }
            }

            // ─── 应用 ───
            item {
                DrawerHeader("应用")
                DrawerSwitch(Icons.Rounded.BrightnessAuto, "跟随系统主题", null, s.theme == ThemeMode.SYSTEM) { v ->
                    set { it.copy(theme = if (v) ThemeMode.SYSTEM else ThemeMode.LIGHT) }
                }
                if (s.theme != ThemeMode.SYSTEM) Row(Modifier.padding(start = 52.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(s.theme == ThemeMode.LIGHT, { set { it.copy(theme = ThemeMode.LIGHT) } }, label = { Text("浅色") }, leadingIcon = { Icon(Icons.Rounded.LightMode, null, Modifier.size(16.dp)) })
                    FilterChip(s.theme == ThemeMode.DARK, { set { it.copy(theme = ThemeMode.DARK) } }, label = { Text("深色") }, leadingIcon = { Icon(Icons.Rounded.DarkMode, null, Modifier.size(16.dp)) })
                }
                DrawerRow(Icons.Rounded.Palette, "主题", if (s.dynamicColor && Build.VERSION.SDK_INT >= 31) "Material You 动态取色" else "云梭靛蓝") {
                    if (Build.VERSION.SDK_INT >= 31) set { it.copy(dynamicColor = !it.dynamicColor) }
                }
                DrawerRow(Icons.Rounded.Translate, "语言", "简体中文") { langDialog = true }
                DrawerRow(Icons.Rounded.Share, "分享应用", "把云梭推荐给朋友") {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "云梭：免费 32 线程下载器，带去广告浏览器和视频嗅探，开源无广告。\nhttps://github.com/ZW-SYS/YunSuo/releases"), "分享云梭"))
                }
                DrawerRow(Icons.Rounded.Shield, "广告拦截规则", null) { onNav(Screen.BrowserPage("adrules")) }
                DrawerRow(Icons.Rounded.VideoLibrary, "资源嗅探", null) { onNav(Screen.BrowserPage("sniffer")) }
                DrawerRow(Icons.Rounded.DynamicFeed, "批量下载", null) { onNav(Screen.Batch) }
                DrawerRow(Icons.Rounded.TravelExplore, "网站抓取器", null) { onNav(Screen.Grabber) }
                DrawerRow(Icons.Rounded.HelpOutline, "常见问题", null) { onNav(Screen.Faq) }
                DrawerRow(Icons.Rounded.OfflinePin, "离线网页", null) { onNav(Screen.BrowserPage("offline")) }
                DrawerRow(Icons.Rounded.Language, "浏览器", "嗅探 · 去广告 · 火狐扩展") { onBrowser() }
                DrawerRow(Icons.Rounded.Storage, "存储信息", null) { onNav(Screen.Storage) }
                DrawerRow(Icons.Rounded.Settings, "设置", null) { onNav(Screen.Settings()) }
                DrawerRow(Icons.Rounded.PowerSettingsNew, "退出", "暂停所有下载并关闭云梭") { onExit() }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    if (folderDialog) DownloadDirDialog(s.downloadDir, onDismiss = { folderDialog = false }) { set { s2 -> s2.copy(downloadDir = it) }; folderDialog = false }
    if (langDialog) AlertDialog(
        onDismissRequest = { langDialog = false }, title = { Text("语言") },
        text = { Text("云梭目前只有简体中文界面，英文翻译还在做。Android 13 及以上也可以在系统的「应用语言」里设置。") },
        confirmButton = { TextButton({ langDialog = false }) { Text("好的") } },
        dismissButton = if (Build.VERSION.SDK_INT >= 33) ({
            TextButton({ langDialog = false; runCatching { ctx.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:${ctx.packageName}"))) } }) { Text("系统应用语言") }
        }) else null,
    )
}

fun speedLabel(kb: Int) = if (kb >= 1024) "%.1f MB/s".format(kb / 1024f) else "$kb KB/s"

/** 限速档位：64KB/s ~ 50MB/s */
private val SPEED_STEPS = listOf(64, 128, 256, 512, 768, 1024, 1536, 2048, 3072, 4096, 6144, 8192, 12288, 16384, 25600, 51200)

@Composable
private fun SpeedLimitSlider(kb: Int, onChange: (Int) -> Unit) {
    var i by remember(kb) { mutableFloatStateOf(SPEED_STEPS.indexOfFirst { it >= kb }.let { if (it < 0) SPEED_STEPS.lastIndex else it }.toFloat()) }
    Column(Modifier.padding(start = 52.dp, end = 12.dp)) {
        Text(speedLabel(SPEED_STEPS[i.toInt()]), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
        Slider(i, { i = it }, valueRange = 0f..SPEED_STEPS.lastIndex.toFloat(), steps = SPEED_STEPS.size - 2, onValueChangeFinished = { onChange(SPEED_STEPS[i.toInt()]) })
    }
}

@Composable
fun DownloadDirDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var t by remember { mutableStateOf(current) }
    var saf by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("下载位置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t, { t = it }, singleLine = false, maxLines = 3, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                TextButton({ t = AppSettings.defaultDir() }) { Text("恢复默认（下载/云梭）") }
                TextButton({ saf = true }) { Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("从文件管理器选择…") }
            }
        },
        confirmButton = { TextButton({ onSave(t.trim().trimEnd('/')) }) { Text("保存") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
    if (saf) FolderPermissionDialog { saf = false; onDismiss() }
}

@Composable
private fun DrawerHeader(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp))
}

@Composable
private fun DrawerRow(icon: ImageVector, title: String, sub: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            sub?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun DrawerSwitch(icon: ImageVector, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onChange(!checked) }.padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            sub?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Switch(checked, onChange, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun DrawerSlider(icon: ImageVector, title: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Text(title, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text("${v.toInt()}", fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
        }
        Slider(v, { v = it }, valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceAtLeast(0),
            onValueChangeFinished = { onChange(v.toInt()) }, modifier = Modifier.padding(start = 38.dp))
    }
}
