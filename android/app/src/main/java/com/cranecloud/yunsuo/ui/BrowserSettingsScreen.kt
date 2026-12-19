package com.cranecloud.yunsuo.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.Screen
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.browser.AdBlock
import com.cranecloud.yunsuo.browser.AdultAds
import com.cranecloud.yunsuo.browser.BrowserActions
import com.cranecloud.yunsuo.browser.BrowserController
import com.cranecloud.yunsuo.browser.SiteSetting
import com.cranecloud.yunsuo.data.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.WebExtension
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 浏览器设置及子页面。page：main / adrules / sites / extensions / offline / sniffer */
@Composable
fun BrowserSettingsScreen(page: String, onBack: () -> Unit, onNav: (Screen) -> Unit, browser: () -> BrowserController, onOpenInBrowser: (String) -> Unit) {
    val title = when (page) {
        "adrules" -> "广告拦截规则"; "sites" -> "站点设置"; "extensions" -> "扩展"; "offline" -> "离线网页"; "sniffer" -> "资源嗅探"; else -> "浏览器设置"
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Box(Modifier.padding(top = pad.calculateTopPadding()).fillMaxSize()) {
            when (page) {
                "adrules" -> AdRulesPage()
                "sites" -> SitesPage()
                "extensions" -> ExtensionsPage(browser, onOpenInBrowser)
                "offline" -> OfflinePage(browser, onNav)
                "sniffer" -> SnifferPage(onNav)
                else -> MainPage(onNav, browser)
            }
        }
    }
}

// ─────────── 通用小部件 ───────────

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 28.dp, top = 18.dp, bottom = 6.dp))
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(vertical = 6.dp), content = content)
    }
}

@Composable
private fun Row2(icon: ImageVector?, title: String, sub: String? = null, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            sub?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        trailing?.invoke()
    }
}

@Composable
private fun Sw(icon: ImageVector?, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    Row2(icon, title, sub, trailing = { Switch(checked, onChange) }) { onChange(!checked) }

@Composable
private fun <T> Choice(icon: ImageVector?, title: String, options: List<Pair<String, T>>, value: T, onChange: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(16.dp)) }
            Text(title, fontSize = 15.sp)
        }
        Row(Modifier.padding(start = if (icon != null) 38.dp else 0.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (l, v) -> FilterChip(value == v, { onChange(v) }, label = { Text(l) }) }
        }
    }
}

// ─────────── 主设置 ───────────

@Composable
private fun MainPage(onNav: (Screen) -> Unit, browser: () -> BrowserController) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val store = ctx.app.browserStore
    fun set(f: (AppSettings) -> AppSettings) = updateSettings(ctx, f)
    var clear by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(store.exportBookmarksHtml().toByteArray()) } }
            .onSuccess { Toast.makeText(ctx, "已导出 ${store.bookmarks.size} 个书签", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { store.importBookmarksHtml(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }) }
            .onSuccess { Toast.makeText(ctx, "导入了 $it 个书签", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Group("常规") {
                Choice(Icons.Rounded.Search, "搜索引擎", listOf("必应" to "bing", "百度" to "baidu", "谷歌" to "google", "搜狗" to "sogou"), s.searchEngine) { v -> set { it.copy(searchEngine = v) } }
                Sw(Icons.Rounded.Restore, "恢复上次的标签", "下次打开浏览器时还原没关的标签", s.restoreTabs) { v -> set { it.copy(restoreTabs = v) } }
                Sw(Icons.Rounded.Computer, "默认桌面版", "新标签默认以电脑版打开网页", s.desktopDefault) { v -> set { it.copy(desktopDefault = v) } }
                Sw(Icons.Rounded.Launch, "允许网页打开应用", "点击 weixin://、intent:// 等链接时跳转；自动跳转始终拦截", s.openAppLinks) { v -> set { it.copy(openAppLinks = v) } }
                Sw(Icons.Rounded.Block, "拦截弹窗", "网页没经过你点击就弹出的新窗口一律拦下", s.blockPopups) { v -> set { it.copy(blockPopups = v) } }
            }
        }
        item {
            Group("书签") {
                Row2(Icons.Rounded.Bookmarks, "书签", "${store.bookmarks.size} 个")
                Row2(Icons.Rounded.FileDownload, "导入书签（HTML）", "Chrome / Edge / Firefox 导出的书签文件") { import.launch(arrayOf("text/html", "*/*")) }
                Row2(Icons.Rounded.FileUpload, "导出书签（HTML）", "通用书签格式") { export.launch("云梭书签.html") }
            }
        }
        item {
            Group("显示") {
                Sw(Icons.Rounded.DarkMode, "网页暗黑模式", "强制网页变暗（本来就是暗色的网页不处理）", s.webDark) { v -> set { it.copy(webDark = v) } }
                Row2(Icons.Rounded.Wallpaper, "起始页", "壁纸、Logo、快捷方式：在起始页右上角调整")
                Sw(Icons.Rounded.Image, "起始页显示 Logo", null, s.startLogo) { v -> set { it.copy(startLogo = v) } }
                Sw(Icons.Rounded.History, "起始页显示最近访问", null, s.startRecent) { v -> set { it.copy(startRecent = v) } }
            }
        }
        item {
            Group("隐私") {
                Sw(Icons.Rounded.Shield, "拦截广告", "云梭自己的规则体系", s.adBlock) { v -> set { it.copy(adBlock = v) } }
                Sw(Icons.Rounded.TrackChanges, "追踪器拦截", "${AdBlock.trackerCount} 个统计 / 分析 / 遥测域名（来自开源项目 Obscura，Apache-2.0），随广告拦截总开关生效", s.trackerBlock) { v -> set { it.copy(trackerBlock = v) } }
                Sw(Icons.Rounded.Security, "严格的跟踪保护", "Gecko 增强型跟踪保护「严格」档；个别网站可能显示不全", s.strictTracking) { v -> set { it.copy(strictTracking = v) } }
                Sw(Icons.Rounded.Fingerprint, "防指纹", "开启内核的指纹保护（Canvas / 字体 / 屏幕 / 硬件信息等），隐藏 navigator.webdriver；少数网站的验证码可能变难", s.antiFingerprint) { v -> set { it.copy(antiFingerprint = v) } }
                Sw(Icons.Rounded.HistoryToggleOff, "不记录浏览历史", "普通标签照常保留登录和 Cookie，只是不写历史和「最近访问」。要什么都不留请用无痕标签", s.noHistory) { v -> set { it.copy(noHistory = v) } }
                Row2(Icons.Rounded.VisibilityOff, "无痕标签", "独立的隐私会话：不写历史，Cookie、缓存只在内存里，关掉全部无痕标签即清除；不保存网站图标、不记住网站权限")
                Sw(Icons.Rounded.DoNotDisturbOn, "告诉网站不要出售或分享我的数据", "发送全球隐私控制信号（GPC）", s.gpc) { v -> set { it.copy(gpc = v) } }
                Sw(Icons.Rounded.Https, "仅 HTTPS 模式", "自动升级到 HTTPS，不支持的网站会先提示", s.httpsOnly) { v -> set { it.copy(httpsOnly = v) } }
                Sw(Icons.Rounded.LinkOff, "去除链接追踪参数", "打开链接时自动删掉 utm_*、fbclid、spm、share_* 等追踪参数（参考 DuckDuckGo / Brave）", s.stripParams) { v -> set { it.copy(stripParams = v) } }
                Choice(Icons.Rounded.Dns, "加密 DNS（DoH）", listOf("关闭" to "off", "阿里" to "ali", "腾讯" to "tencent", "Cloudflare" to "cloudflare", "Google" to "google"), s.doh) { v -> set { it.copy(doh = v) } }
                Sw(Icons.Rounded.DeleteForever, "退出浏览器时清除数据", "Cookie、缓存、网站数据全部清除", s.clearOnExit) { v -> set { it.copy(clearOnExit = v) } }
                Row2(Icons.Rounded.CleaningServices, "清除浏览数据", null) { clear = true }
            }
        }
        item {
            Group("网站权限") {
                Choice(Icons.Rounded.LocationOn, "位置", listOf("每次询问" to "ask", "阻止" to "block"), s.permLocation) { v -> set { it.copy(permLocation = v) } }
                Choice(Icons.Rounded.CameraAlt, "摄像头", listOf("每次询问" to "ask", "阻止" to "block"), s.permCamera) { v -> set { it.copy(permCamera = v) } }
                Choice(Icons.Rounded.Mic, "麦克风", listOf("每次询问" to "ask", "阻止" to "block"), s.permMic) { v -> set { it.copy(permMic = v) } }
                Choice(Icons.Rounded.PlayCircle, "自动播放有声媒体", listOf("阻止" to "block", "允许" to "allow"), s.autoplay) { v -> set { it.copy(autoplay = v) } }
                Sw(Icons.Rounded.Headphones, "后台播放", "切到别的 App 或锁屏时网页音视频继续播放（参考 FOSS Browser / Brave）", s.bgPlay) { v -> set { it.copy(bgPlay = v) } }
                Sw(Icons.Rounded.PictureInPicture, "画中画", "全屏看视频时回到桌面，自动变成小窗继续播放", s.pip) { v -> set { it.copy(pip = v) } }
                Row2(Icons.Rounded.NotificationsOff, "通知", "始终阻止（云梭不接收网页推送）")
            }
        }
        item {
            Group("站点设置列表") {
                Row2(Icons.Rounded.Tune, "站点设置", "按网站单独设置 JS、桌面版、权限、广告拦截（${store.sites.size + store.whitelist.size} 个）") { onNav(Screen.BrowserPage("sites")) }
            }
        }
        item {
            Group("无障碍") {
                var z by remember(s.textZoom) { mutableFloatStateOf(s.textZoom.toFloat()) }
                Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.TextFields, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(16.dp))
                        Text("文字缩放", fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("${z.toInt()}%", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(z, { z = (it / 10).toInt() * 10f }, valueRange = 50f..200f, steps = 14, onValueChangeFinished = { set { it.copy(textZoom = z.toInt()) } },
                        modifier = Modifier.padding(start = 38.dp))
                    Text("示例：云梭让下载像织布梭一样快", fontSize = (15 * z / 100).sp, modifier = Modifier.padding(start = 38.dp))
                }
            }
        }
        item {
            Group("高级") {
                Sw(Icons.Rounded.Javascript, "启用 JavaScript", "关掉后新标签不运行脚本（菜单里可按标签切换）", s.javascript) { v -> set { it.copy(javascript = v) } }
                Sw(Icons.Rounded.TouchApp, "强制长按菜单", "不让网页屏蔽长按、选择和复制", s.forceContextMenu) { v -> set { it.copy(forceContextMenu = v) } }
                Row2(Icons.Rounded.VideoLibrary, "资源嗅探", if (s.sniffMedia) "已开启" else "已关闭") { onNav(Screen.BrowserPage("sniffer")) }
                Row2(Icons.Rounded.Rule, "广告拦截规则", "${AdBlock.ruleCount} 条") { onNav(Screen.BrowserPage("adrules")) }
                Row2(Icons.Rounded.Extension, "扩展", "安装和管理火狐扩展") { onNav(Screen.BrowserPage("extensions")) }
                Row2(Icons.Rounded.Memory, "浏览器内核", "GeckoView ${org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION}（Firefox 同款引擎）")
            }
        }
    }
    if (clear) ClearDataDialog { clear = false }
}

// ─────────── 广告拦截规则 ───────────

@Composable
private fun AdRulesPage() {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val store = ctx.app.browserStore
    fun set(f: (AppSettings) -> AppSettings) = updateSettings(ctx, f)
    var addSub by remember { mutableStateOf(false) }
    var editCustom by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(AdBlock.ruleCount) }
    val subs = s.adSubs.lines().map { it.trim() }.filter { it.startsWith("http") }
    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Group("总开关") {
                Sw(Icons.Rounded.Shield, "拦截广告", "当前 $count 条域名规则" + if (AdBlock.lastUpdate > 0) " · 订阅更新于 " + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(AdBlock.lastUpdate)) else "", s.adBlock) { v -> set { it.copy(adBlock = v) } }
                Sw(Icons.Rounded.Block, "拦截弹窗", "非用户点击打开的新窗口", s.blockPopups) { v -> set { it.copy(blockPopups = v) } }
            }
        }
        item {
            Group("内置规则组") {
                Row2(Icons.Rounded.Verified, "常见广告与统计", "${AdBlock.builtinCount} 个域名，始终启用")
                Sw(Icons.Rounded.TrackChanges, "追踪器拦截", "${AdBlock.trackerCount} 个追踪 / 统计 / 遥测域名，来自开源无头浏览器 Obscura 内置列表（Apache-2.0）", s.trackerBlock) { v -> set { it.copy(trackerBlock = v) } }
                Sw(Icons.Rounded.NoAdultContent, "成人网站弹窗广告", "${AdultAds.DOMAINS.size} 个广告联盟域名（ExoClick、JuicyAds、TrafficJunky、Adsterra、PopAds…）+ popunder / 点击跳转 / 透明遮罩 / 挽留对话框拦截", s.adultAdBlock) { v -> set { it.copy(adultAdBlock = v) } }
            }
        }
        item {
            Group("订阅（${subs.size}）") {
                subs.forEach { u ->
                    Row2(Icons.Rounded.Link, u.substringAfter("://").substringBefore('/'), u, trailing = {
                        IconButton({ set { it.copy(adSubs = subs.filter { x -> x != u }.joinToString("\n")) } }) { Icon(Icons.Rounded.Close, "删除") }
                    })
                }
                Row2(Icons.Rounded.Add, "添加订阅", "hosts 或 AdBlock「||域名^」格式的规则地址") { addSub = true }
                Row2(Icons.Rounded.Sync, if (updating) "正在更新…" else "立即更新全部订阅", "规则每 7 天自动更新") {
                    if (updating) return@Row2
                    updating = true
                    AdBlock.refreshAsync(ctx, s.adSubs) { n ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            updating = false; count = AdBlock.ruleCount
                            Toast.makeText(ctx, if (n > 0) "已更新，共 ${AdBlock.ruleCount} 条规则" else "更新失败，请检查网络或订阅地址", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        item {
            Group("自定义规则") {
                Row2(Icons.Rounded.EditNote, "编辑自定义规则", if (s.adCustomRules.isBlank()) "每行一条：域名、0.0.0.0 域名、||域名^、@@||域名^（放行）"
                    else "${s.adCustomRules.lines().count { it.isNotBlank() && !it.startsWith("!") }} 条") { editCustom = true }
            }
        }
        item {
            Group("不拦截的网站（${store.whitelist.size}）") {
                if (store.whitelist.isEmpty()) Row2(null, "还没有", "在浏览器菜单里勾选「本站禁用广告拦截」")
                store.whitelist.toList().forEach { h ->
                    Row2(Icons.Rounded.Public, h, trailing = { IconButton({ store.toggleWhitelist(h) }) { Icon(Icons.Rounded.Close, "移除") } })
                }
            }
        }
        item {
            Group("元素隐藏规则（${store.hideRules.values.sumOf { it.size }}）") {
                if (store.hideRules.isEmpty()) Row2(null, "还没有", "在浏览器里点盾牌 → 点选隐藏网页元素")
                store.hideRules.toList().forEach { (h, list) ->
                    Text(h, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 18.dp, top = 8.dp))
                    list.forEach { sel ->
                        Row(Modifier.fillMaxWidth().padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(sel, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton({ store.removeHideRule(h, sel) }) { Icon(Icons.Rounded.Close, "删除", Modifier.size(18.dp)) }
                        }
                    }
                }
            }
        }
    }
    if (addSub) {
        var t by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { addSub = false }, title = { Text("添加订阅") },
            text = { OutlinedTextField(t, { t = it }, placeholder = { Text("https://…") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({
                val u = t.trim()
                if (u.startsWith("http")) { set { it.copy(adSubs = (subs + u).distinct().joinToString("\n")) }; AdBlock.refreshAsync(ctx, (subs + u).joinToString("\n")) { } }
                addSub = false
            }) { Text("添加") } },
            dismissButton = { TextButton({ addSub = false }) { Text("取消") } })
    }
    if (editCustom) {
        var t by remember { mutableStateOf(s.adCustomRules) }
        AlertDialog(onDismissRequest = { editCustom = false }, title = { Text("自定义规则") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("例：\n||ads.example.com^\n0.0.0.0 tracker.example.net\n@@||cdn.example.com^（放行）\n! 开头是注释", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(t, { t = it }, minLines = 5, maxLines = 12, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton({ set { it.copy(adCustomRules = t) }; count = AdBlock.ruleCount; editCustom = false }) { Text("保存") } },
            dismissButton = { TextButton({ editCustom = false }) { Text("取消") } })
    }
}

// ─────────── 站点设置 ───────────

@Composable
private fun SitesPage() {
    val ctx = LocalContext.current
    val store = ctx.app.browserStore
    var edit by remember { mutableStateOf<String?>(null) }
    var add by remember { mutableStateOf(false) }
    val hosts = (store.sites.keys + store.whitelist + store.hideRules.keys).distinct().sorted()
    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Group("站点（${hosts.size}）") {
                Row2(Icons.Rounded.Add, "添加站点", "为某个网站单独设置") { add = true }
                if (hosts.isEmpty()) Row2(null, "还没有单独设置的网站", "网页弹出权限请求时勾选「记住」也会出现在这里")
                hosts.forEach { h ->
                    val st = store.sites[h]
                    val tags = buildList {
                        st?.js?.let { add(if (it) "JS 开" else "JS 关") }
                        st?.desktop?.let { add(if (it) "桌面版" else "手机版") }
                        st?.location?.let { add("位置${if (it == "allow") "允许" else "阻止"}") }
                        st?.camera?.let { add("摄像头${if (it == "allow") "允许" else "阻止"}") }
                        st?.mic?.let { add("麦克风${if (it == "allow") "允许" else "阻止"}") }
                        st?.autoplay?.let { add("自动播放${if (it == "allow") "允许" else "阻止"}") }
                        if (store.isWhitelisted(h)) add("不拦广告")
                        store.hideRules[h]?.let { add("隐藏 ${it.size} 个元素") }
                    }
                    Row2(Icons.Rounded.Public, h, tags.joinToString(" · ").ifBlank { "跟随全局" }) { edit = h }
                }
            }
        }
    }
    if (add) {
        var t by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { add = false }, title = { Text("添加站点") },
            text = { OutlinedTextField(t, { t = it }, placeholder = { Text("example.com") }, singleLine = true) },
            confirmButton = { TextButton({
                val h = t.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/')
                if (h.contains('.')) edit = h
                add = false
            }) { Text("下一步") } },
            dismissButton = { TextButton({ add = false }) { Text("取消") } })
    }
    edit?.let { h -> SiteDialog(h) { edit = null } }
}

@Composable
private fun SiteDialog(host: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val store = ctx.app.browserStore
    var st by remember { mutableStateOf(store.sites[host] ?: SiteSetting(host)) }
    var white by remember { mutableStateOf(store.isWhitelisted(host)) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(host) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                item {
                    @Composable fun tri(label: String, v: Boolean?, on: String, off: String, f: (Boolean?) -> Unit) = Column(Modifier.padding(vertical = 4.dp)) {
                        Text(label)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(v == null, { f(null) }, label = { Text("跟随全局") })
                            FilterChip(v == true, { f(true) }, label = { Text(on) })
                            FilterChip(v == false, { f(false) }, label = { Text(off) })
                        }
                    }
                    @Composable fun perm(label: String, v: String?, f: (String?) -> Unit) = Column(Modifier.padding(vertical = 4.dp)) {
                        Text(label)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(v == null, { f(null) }, label = { Text("跟随全局") })
                            FilterChip(v == "allow", { f("allow") }, label = { Text("允许") })
                            FilterChip(v == "block", { f("block") }, label = { Text("阻止") })
                        }
                    }
                    tri("JavaScript", st.js, "开", "关") { st = st.copy(js = it) }
                    tri("桌面版", st.desktop, "桌面版", "手机版") { st = st.copy(desktop = it) }
                    perm("位置", st.location) { st = st.copy(location = it) }
                    perm("摄像头", st.camera) { st = st.copy(camera = it) }
                    perm("麦克风", st.mic) { st = st.copy(mic = it) }
                    perm("自动播放有声媒体", st.autoplay) { st = st.copy(autoplay = it) }
                    Row(Modifier.fillMaxWidth().clickable { white = !white }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("拦截广告", Modifier.weight(1f)); Switch(!white, { white = !it })
                    }
                    if (store.hideRules[host] != null) TextButton({ store.clearHideRules(host) }) { Text("恢复本站隐藏的 ${store.hideRules[host]?.size ?: 0} 个元素") }
                    TextButton({
                        runCatching { ctx.app.gecko.storageController.clearDataFromHost(host, org.mozilla.geckoview.StorageController.ClearFlags.ALL) }
                        Toast.makeText(ctx, "已清除 $host 的 Cookie 和数据", Toast.LENGTH_SHORT).show()
                    }) { Text("清除本站 Cookie 和数据", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton({
            store.setSite(st)
            if (white != store.isWhitelisted(host)) store.toggleWhitelist(host)
            onDismiss()
        }) { Text("保存") } },
        dismissButton = { TextButton({ store.setSite(SiteSetting(host)); if (store.isWhitelisted(host)) store.toggleWhitelist(host); onDismiss() }) { Text("全部重置") } },
    )
}

// ─────────── 扩展 ───────────

@Composable
private fun ExtensionsPage(browser: () -> BrowserController, onOpenInBrowser: (String) -> Unit) {
    val ctx = LocalContext.current
    val b = remember { browser() }
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { b.refreshExtensions() }
    val pickXpi = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching { File(ctx.cacheDir, "ext_${System.currentTimeMillis()}.xpi").also { o -> ctx.contentResolver.openInputStream(uri)!!.use { i -> o.outputStream().use { i.copyTo(it) } } } }.getOrNull()
            }
            if (f == null) { Toast.makeText(ctx, "读取文件失败", Toast.LENGTH_SHORT).show(); return@launch }
            busy = true
            b.installExtension("file://${f.absolutePath}") { busy = false }
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Group("安装扩展") {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("粘贴 addons.mozilla.org 的扩展页面链接或 .xpi 地址；也可以选本地 .xpi 文件。安装前会列出扩展需要的权限。火狐正式版内核只能装有 Mozilla 签名的扩展。下载扩展走云梭设置里的代理；国内网络连不上 AMO 下载地址时，可以开代理，或用电脑下载 .xpi 后「从文件安装」。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(link, { link = it }, placeholder = { Text("https://addons.mozilla.org/…/addon/…") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({
                            busy = true
                            b.installExtension(link.trim()) { ok -> busy = false; if (ok) link = "" }
                        }, enabled = !busy && link.isNotBlank()) { Text("安装") }
                        OutlinedButton({ pickXpi.launch(arrayOf("application/x-xpinstall", "application/zip", "application/octet-stream", "*/*")) }, enabled = !busy) { Text("从文件安装") }
                    }
                    TextButton({ onOpenInBrowser("https://addons.mozilla.org/zh-CN/android/") }) { Icon(Icons.Rounded.Storefront, null); Spacer(Modifier.width(6.dp)); Text("去火狐扩展商店逛逛") }
                }
            }
        }
        item {
            Group("已安装（${b.extensions.size}）") {
                if (b.extensions.isEmpty()) Row2(null, "还没有安装扩展", null)
                b.extensions.toList().forEach { e -> ExtensionRow(b, e, onOpenInBrowser) }
            }
        }
    }
}

@Composable
private fun ExtensionRow(b: BrowserController, e: WebExtension, onOpenInBrowser: (String) -> Unit) {
    val ctx = LocalContext.current
    val m = e.metaData
    val icon by produceState<Bitmap?>(null, e.id) {
        val d = CompletableDeferred<Bitmap?>()
        runCatching { m.icon.getBitmap(96).accept({ d.complete(it) }, { d.complete(null) }) }.onFailure { d.complete(null) }
        value = d.await()
    }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                icon?.let { Image(it.asImageBitmap(), null, Modifier.size(30.dp)) } ?: Icon(Icons.Rounded.Extension, null)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name ?: e.id, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("版本 ${m.version}" + (m.creatorName?.let { " · $it" } ?: ""), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(m.enabled, { on ->
                val c = b.runtime.webExtensionController
                (if (on) c.enable(e, org.mozilla.geckoview.WebExtensionController.EnableSource.USER) else c.disable(e, org.mozilla.geckoview.WebExtensionController.EnableSource.USER))
                    .accept({ b.refreshExtensions() }, { Toast.makeText(ctx, "操作失败", Toast.LENGTH_SHORT).show() })
            })
        }
        m.description?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, start = 52.dp)) }
        Row(Modifier.padding(start = 44.dp)) {
            m.optionsPageUrl?.let { u -> TextButton({ onOpenInBrowser(u) }) { Text("选项") } }
            b.extActions[e.id]?.let { a -> TextButton({ a.click(); Toast.makeText(ctx, "已点击扩展按钮", Toast.LENGTH_SHORT).show() }) { Text("扩展按钮") } }
            TextButton({ confirm = true }) { Text("卸载", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("卸载 ${m.name}？") },
        confirmButton = { TextButton({ confirm = false; b.runtime.webExtensionController.uninstall(e).accept({ b.refreshExtensions() }, { b.refreshExtensions() }) }) { Text("卸载", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}

// ─────────── 离线网页 ───────────

@Composable
private fun OfflinePage(browser: () -> BrowserController, onNav: (Screen) -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val files = remember(tick) { BrowserActions.offlineDir(ctx).listFiles { f -> f.isFile && (f.name.endsWith(".html", true) || f.name.endsWith(".htm", true) || f.name.endsWith(".pdf", true)) }.orEmpty().sortedByDescending { it.lastModified() } }
    val scope = rememberCoroutineScope()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("保存在：${BrowserActions.offlineDir(ctx).absolutePath}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (files.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.OfflinePin, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
                Text("还没有离线网页", style = MaterialTheme.typography.titleMedium)
                Text("在浏览器菜单里点「保存网页」", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(files, key = { it.absolutePath }) { f ->
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable {
                if (f.name.endsWith(".pdf", true)) openFile(ctx, f)
                else scope.launch {
                    val html = withContext(Dispatchers.IO) { runCatching { f.readText() }.getOrNull() } ?: return@launch
                    val b = browser()
                    val t = b.newTab()
                    t.title = f.nameWithoutExtension
                    b.loadHtml(t, html)
                    onNav(Screen.Browser)
                }
            }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    FileIcon(f.name, 42.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.nameWithoutExtension, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text("${com.cranecloud.yunsuo.engine.Fmt.size(f.length())} · ${SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(f.lastModified()))}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ shareFile(ctx, f) }) { Icon(Icons.Rounded.Share, "分享") }
                    IconButton({ f.delete(); tick++ }) { Icon(Icons.Rounded.Delete, "删除") }
                }
            }
        }
    }
}

// ─────────── 资源嗅探 ───────────

@Composable
private fun SnifferPage(onNav: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val act = ctx as? com.cranecloud.yunsuo.MainActivity
    LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Group("嗅探") {
                Sw(Icons.Rounded.VideoLibrary, "嗅探音视频", "通过内置扩展监听网页请求，发现 m3u8 / DASH / MP4 / WebM / FLV / 音频", s.sniffMedia) { v -> updateSettings(ctx) { it.copy(sniffMedia = v) } }
                Row2(Icons.Rounded.Info, "怎么用", "打开视频网页（最好先播放一下），右下角出现「N 个媒体」按钮，点开选择下载。m3u8 / DASH 下一步可选清晰度。")
                Row2(Icons.Rounded.Block, "不支持的网站", "YouTube（不做）、加密 DRM 视频、只用 blob 地址且没有可下载源的网站")
            }
        }
        val b = if (act?.hasBrowser() == true) act.browser() else null
        val all = b?.tabs?.flatMap { t -> t.media.map { t to it } }.orEmpty()
        item {
            Group("当前打开的标签里发现的（${all.size}）") {
                if (all.isEmpty()) Row2(null, "暂时没有", "去浏览器里打开视频网页")
                all.forEach { (t, m) ->
                    Row2(null, m.url.substringBefore('?').substringAfterLast('/').ifBlank { m.url }, "${m.type} · ${t.title.ifBlank { t.host ?: "" }}", trailing = {
                        IconButton({ copyText(ctx, m.url) }) { Icon(Icons.Rounded.ContentCopy, "复制") }
                    })
                }
            }
        }
    }
}
