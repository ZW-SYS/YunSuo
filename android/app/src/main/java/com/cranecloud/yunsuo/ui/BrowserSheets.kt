package com.cranecloud.yunsuo.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ChromeReaderMode
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.MainActivity
import com.cranecloud.yunsuo.Screen
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.browser.AdBlock
import com.cranecloud.yunsuo.browser.BrowserActions
import com.cranecloud.yunsuo.browser.BrowserController
import com.cranecloud.yunsuo.browser.Gecko
import com.cranecloud.yunsuo.browser.LongPress
import com.cranecloud.yunsuo.browser.Page
import com.cranecloud.yunsuo.browser.Sniffed
import com.cranecloud.yunsuo.browser.Speaker
import com.cranecloud.yunsuo.browser.Tab
import com.cranecloud.yunsuo.engine.Fmt
import kotlinx.coroutines.launch
import org.json.JSONObject

// ═══════════════════ ⋮ 菜单（对齐 1DM） ═══════════════════

@Composable
internal fun BrowserMenuSheet(
    b: BrowserController, tab: Tab, onDismiss: () -> Unit, onSheet: (Any) -> Unit, onDlg: (Any) -> Unit,
    onExit: () -> Unit, onNav: (Screen) -> Unit, onDownloadUrl: () -> Unit, onScan: () -> Unit,
) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    val page = !tab.isBlank
    val host = tab.host.orEmpty()
    fun act(f: () -> Unit) { onDismiss(); f() }
    fun needPage(f: () -> Unit) { if (!page) Toast.makeText(ctx, "先打开一个网页", Toast.LENGTH_SHORT).show() else act(f) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            // 顶部一行：后退 / 前进 / 书签星 / 刷新 / 设置
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton({ act(onExit) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("回云梭", fontSize = 13.sp)
                    }
                    IconButton({ act { tab.session.goBack() } }, enabled = tab.canBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "后退") }
                    IconButton({ act { tab.session.goForward() } }, enabled = tab.canForward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前进") }
                    val marked = page && b.store.isBookmarked(tab.url)
                    IconButton({ needPage { b.store.toggleBookmark(tab.title, tab.url); Toast.makeText(ctx, if (marked) "已取消书签" else "已加入书签", Toast.LENGTH_SHORT).show() } }) {
                        Icon(if (marked) Icons.Rounded.Star else Icons.Rounded.StarBorder, "书签", tint = if (marked) Amber else LocalContentColor.current)
                    }
                    IconButton({ act { tab.session.reload() } }, enabled = page) { Icon(Icons.Rounded.Refresh, "刷新") }
                    IconButton({ act { onNav(Screen.BrowserPage("main")) } }) { Icon(Icons.Rounded.Settings, "设置") }
                }
            }
            // 勾选项
            item {
                val white = b.store.isWhitelisted(host)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Toggle("拦截广告", Icons.Rounded.Shield, s.adBlock, Modifier.weight(1f)) { v -> updateSettings(ctx) { it.copy(adBlock = v) }; b.reloadSoon(tab) }
                        Toggle("本站禁用广告拦截", Icons.Rounded.GppMaybe, white, Modifier.weight(1f), enabled = host.isNotBlank()) { b.store.toggleWhitelist(host); b.reloadSoon(tab) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Toggle("嗅探音视频", Icons.Rounded.VideoLibrary, s.sniffMedia, Modifier.weight(1f)) { v -> updateSettings(ctx) { it.copy(sniffMedia = v) } }
                        Toggle("暗黑模式", Icons.Rounded.DarkMode, s.webDark, Modifier.weight(1f)) { v -> updateSettings(ctx) { it.copy(webDark = v) }; b.reloadSoon(tab) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Toggle("桌面版", Icons.Rounded.Computer, tab.desktop, Modifier.weight(1f)) { v -> b.setDesktop(tab, v) }
                        Toggle("启用 JavaScript", Icons.Rounded.Javascript, tab.js, Modifier.weight(1f)) { v -> b.setJs(tab, v) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Toggle("强制长按菜单", Icons.Rounded.TouchApp, s.forceContextMenu, Modifier.weight(1f)) { v -> updateSettings(ctx) { it.copy(forceContextMenu = v) }; b.reloadSoon(tab) }
                        // 普通标签不写历史（Cookie / 登录照常）；和无痕不同
                        Toggle("不记录历史", Icons.Rounded.HistoryToggleOff, s.noHistory, Modifier.weight(1f)) { v ->
                            updateSettings(ctx) { it.copy(noHistory = v) }
                            Toast.makeText(ctx, if (v) "普通标签不再记录浏览历史（登录和 Cookie 照常保留）" else "恢复记录浏览历史", Toast.LENGTH_SHORT).show()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 唯一的无痕入口：在普通标签和无痕标签之间切换（无痕 = 独立隐私会话，什么都不留）
                        Toggle("无痕模式", Icons.Rounded.VisibilityOff, tab.incognito, Modifier.weight(1f)) { _ ->
                            onDismiss()
                            if (tab.incognito) (b.tabs.lastOrNull { !it.incognito }?.let { b.select(it) } ?: b.newTab())
                            else (b.tabs.lastOrNull { it.incognito }?.let { b.select(it) } ?: b.newTab(incognito = true))
                        }
                        Toggle("防指纹", Icons.Rounded.Fingerprint, s.antiFingerprint, Modifier.weight(1f)) { v -> updateSettings(ctx) { it.copy(antiFingerprint = v) }; b.reloadSoon(tab) }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            item { MenuGroup("标签") }
            item {
                ActionGrid(listOf(
                    A("新建标签", Icons.Rounded.Add) { act { b.newTab(incognito = tab.incognito) } },
                    A("新建无痕标签", Icons.Rounded.VisibilityOff) { act { b.newTab(incognito = true) } },
                    A("克隆标签", Icons.Rounded.ContentCopy) { needPage { b.cloneTab(tab) } },
                    A("复制所有标签链接", Icons.Rounded.Link) { act { copyText(ctx, b.tabs.filter { !it.isBlank }.joinToString("\n") { it.url }, "已复制 ${b.tabs.count { !it.isBlank }} 个链接") } },
                    A("所有标签加入书签", Icons.Rounded.BookmarkAdd) { act { val n = b.store.addBookmarks(b.tabs.filter { !it.isBlank }.map { Page(it.title.ifBlank { it.url }, it.url) }); Toast.makeText(ctx, "新加 $n 个书签", Toast.LENGTH_SHORT).show() } },
                    A("打开剪贴板中所有链接", Icons.Rounded.ContentPaste) {
                        act {
                            val urls = extractUrls(readClipboard(ctx))
                            if (urls.isEmpty()) Toast.makeText(ctx, "剪贴板里没有链接", Toast.LENGTH_SHORT).show()
                            else urls.forEachIndexed { i, u -> b.newTab(u, tab.incognito, foreground = i == urls.lastIndex) }
                        }
                    },
                ))
            }
            item { MenuGroup("页面") }
            item {
                ActionGrid(listOf(
                    A("书签", Icons.Rounded.Bookmarks) { onSheet(SheetRef.BOOKMARKS) },
                    A("添加书签", Icons.Rounded.BookmarkBorder) { needPage { if (!b.store.isBookmarked(tab.url)) b.store.toggleBookmark(tab.title, tab.url); Toast.makeText(ctx, "已加入书签", Toast.LENGTH_SHORT).show() } },
                    A("历史记录", Icons.Rounded.History) { onSheet(SheetRef.HISTORY) },
                    A("查看页面资源", Icons.Rounded.Inventory2) { if (page) onSheet(SheetRef.RESOURCES) else needPage {} },
                    A("资源嗅探", Icons.Rounded.VideoLibrary) { if (page) onSheet(SheetRef.MEDIA) else needPage {} },
                    A("页内查找", Icons.Rounded.FindInPage) { needPage { b.find = com.cranecloud.yunsuo.browser.FindState("", 0, 0) } },
                    A(if (tab.translated) "显示原文" else "翻译成中文", Icons.Rounded.Translate) { needPage { b.translate(tab) } },
                    A("阅读模式", Icons.AutoMirrored.Rounded.ChromeReaderMode) { needPage { b.scope.launch { BrowserActions.reader(b, tab) } } },
                    A("朗读网页", Icons.Rounded.RecordVoiceOver) {
                        needPage {
                            b.scope.launch {
                                val j = b.pageRequest(tab, "text", 6000)
                                val text = j?.optString("text").orEmpty()
                                if (text.isBlank()) b.toast("没取到页面文字") else Speaker.speak(ctx, tab.title, text) { b.toast(it) }
                            }
                        }
                    },
                    A("查看网页源码", Icons.Rounded.Code) { needPage { b.newTab("view-source:" + tab.url, tab.incognito) } },
                    A("网页截图", Icons.Rounded.Screenshot) { needPage { b.screenshot(tab) } },
                    A("打印页面", Icons.Rounded.Print) { needPage { b.scope.launch { BrowserActions.print(b, tab) } } },
                    A("保存网页", Icons.Rounded.SaveAlt) { if (page) onDlg(DlgRef.SAVE) else needPage {} },
                    A("离线网页", Icons.Rounded.OfflinePin) { act { onNav(Screen.BrowserPage("offline")) } },
                    A("用云梭下载此网址", Icons.Rounded.Download) { if (page) onDownloadUrl() else needPage {} },
                    A("隐藏网页元素", Icons.Rounded.Deselect) { needPage { b.startPick() } },
                ))
            }
            item { MenuGroup("分享与打开") }
            item {
                ActionGrid(listOf(
                    A("复制链接", Icons.Rounded.ContentCopy) { needPage { copyText(ctx, tab.url) } },
                    A("分享链接", Icons.Rounded.Share) { needPage { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url), "分享链接")) } },
                    A("在应用中打开", Icons.Rounded.Apps) { needPage { BrowserActions.openInApp(ctx, tab.url) } },
                    A("在其他浏览器中打开", Icons.AutoMirrored.Rounded.OpenInNew) { needPage { BrowserActions.openInOtherBrowser(ctx, tab.url) } },
                    A("添加到桌面", Icons.Rounded.AddToHomeScreen) { needPage { BrowserActions.addToHome(ctx, tab.title, tab.url) } },
                    A("扫描二维码", Icons.Rounded.QrCodeScanner) { onScan() },
                ))
            }
            item { MenuGroup("工具") }
            item {
                ActionGrid(listOf(
                    A("导入 Cookies", Icons.Rounded.Cookie) { onDlg(DlgRef.COOKIES) },
                    A("清除浏览数据", Icons.Rounded.CleaningServices) { onDlg(DlgRef.CLEAR) },
                    A("一键清除", Icons.Rounded.LocalFireDepartment) { onDlg(DlgRef.FIRE) },
                    A("管理广告拦截规则", Icons.Rounded.Rule) { act { onNav(Screen.BrowserPage("adrules")) } },
                    A("站点设置列表", Icons.Rounded.Tune) { act { onNav(Screen.BrowserPage("sites")) } },
                    A("扩展", Icons.Rounded.Extension) { act { onNav(Screen.BrowserPage("extensions")) } },
                    A("设置", Icons.Rounded.Settings) { act { onNav(Screen.BrowserPage("main")) } },
                    A("关于", Icons.Rounded.Info) { act { onNav(Screen.About) } },
                ))
            }
            // 已安装扩展的按钮
            val acts = b.extensions.filter { it.metaData.enabled && b.extActions.containsKey(it.id) }
            if (acts.isNotEmpty()) {
                item { MenuGroup("扩展") }
                item {
                    ActionGrid(acts.map { e -> A(b.extActions[e.id]?.title ?: e.metaData.name ?: "扩展", Icons.Rounded.Extension) { act { b.extActions[e.id]?.click() } } })
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ act(onExit) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("返回云梭", fontSize = 13.sp) }
                    FilledTonalButton({ act { b.saveTabs(); b.closeAll(); onExit() } }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("保存标签并退出", fontSize = 13.sp) }
                    FilledTonalButton({ act { b.store.clearSavedTabs(); b.closeAll(); Speaker.stop(); onExit() } }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) { Text("退出浏览器", fontSize = 13.sp) }
                }
            }
        }
    }
}

/** 菜单里引用底部面板 / 对话框（BrowserScreen 里的私有枚举通过名字转换） */
internal object SheetRef { const val BOOKMARKS = "BOOKMARKS"; const val HISTORY = "HISTORY"; const val RESOURCES = "RESOURCES"; const val MEDIA = "MEDIA" }
internal object DlgRef { const val SAVE = "SAVE"; const val COOKIES = "COOKIES"; const val CLEAR = "CLEAR"; const val FIRE = "FIRE" }

private data class A(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
private fun MenuGroup(t: String) {
    Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp))
}

@Composable
private fun ActionGrid(items: List<A>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { a ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(onClick = a.onClick).padding(vertical = 8.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            Icon(a.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(a.label, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 2, lineHeight = 13.sp, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, icon: ImageVector, checked: Boolean, modifier: Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = if (checked) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        modifier = modifier.height(48.dp).clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled) { onChange(!checked) }) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (checked) scheme.onSecondaryContainer else scheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(label, fontSize = 13.sp, maxLines = 2, lineHeight = 15.sp, modifier = Modifier.weight(1f),
                color = if (enabled) LocalContentColor.current else scheme.outline)
            Checkbox(checked, null, enabled = enabled, modifier = Modifier.size(20.dp))
        }
    }
}

// ═══════════════════ 标签 ═══════════════════

@Composable
internal fun TabsSheet(b: BrowserController, onDismiss: () -> Unit) {
    var priv by remember { mutableStateOf(b.tab?.incognito == true) }
    val list = b.tabs.filter { it.incognito == priv }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    SegmentedButton(!priv, { priv = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("标签 ${b.tabs.count { !it.incognito }}") }
                    SegmentedButton(priv, { priv = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("无痕 ${b.tabs.count { it.incognito }}") }
                }
                Spacer(Modifier.width(8.dp))
                IconButton({ list.toList().forEach { b.closeTab(it) }; if (b.tabs.isEmpty()) { b.newTab(); onDismiss() } }) { Icon(Icons.Rounded.DeleteSweep, "全部关闭") }
                FilledIconButton({ b.newTab(incognito = priv); onDismiss() }) { Icon(Icons.Rounded.Add, "新标签") }
            }
            Spacer(Modifier.height(12.dp))
            if (list.isEmpty()) Text(if (priv) "没有无痕标签，点 + 新建" else "没有标签", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(32.dp).align(Alignment.CenterHorizontally))
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.heightIn(max = 560.dp)) {
                items(list, key = { it.id }) { t ->
                    val sel = b.tab === t
                    Surface(shape = RoundedCornerShape(20.dp), color = if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable { b.select(t); onDismiss() }) {
                        Column(Modifier.padding(6.dp)) {
                            Row(Modifier.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (t.isBlank) Icon(Icons.Rounded.Home, null, Modifier.size(16.dp)) else SiteIcon(t.url, t.title, 16.dp, 4.dp, fetch = !t.incognito)
                                Spacer(Modifier.width(6.dp))
                                Text(t.title.ifBlank { if (t.isBlank) "起始页" else t.host ?: t.url }, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Icon(Icons.Rounded.Close, "关闭", Modifier.size(28.dp).clip(CircleShape).clickable {
                                    b.closeTab(t); if (b.tabs.isEmpty()) { b.newTab(); onDismiss() }
                                }.padding(5.dp))
                            }
                            Box(Modifier.fillMaxWidth().aspectRatio(0.82f).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest),
                                contentAlignment = Alignment.Center) {
                                val th = t.thumb
                                if (th != null) Image(th.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                                else if (t.isBlank) Icon(Icons.Rounded.Bolt, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = .5f))
                                else SiteIcon(t.url, t.title, 44.dp, fetch = !t.incognito)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ═══════════════════ 书签 / 历史 ═══════════════════

@Composable
internal fun LibrarySheet(b: BrowserController, history: Boolean, onDismiss: () -> Unit) {
    var showHistory by remember { mutableStateOf(history) }
    var q by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<Page?>(null) }
    val tab = b.tab
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(!showHistory, { showHistory = false }, label = { Text("书签 ${b.store.bookmarks.size}") }, shape = CircleShape)
                FilterChip(showHistory, { showHistory = true }, label = { Text("历史") }, shape = CircleShape)
                Spacer(Modifier.weight(1f))
                if (showHistory && b.store.history.isNotEmpty()) TextButton({ b.store.clearHistory() }) { Text("清空历史") }
            }
            OutlinedTextField(q, { q = it }, placeholder = { Text("搜索") }, singleLine = true, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            val list = (if (showHistory) b.store.history else b.store.bookmarks).filter { q.isBlank() || it.title.contains(q, true) || it.url.contains(q, true) }
            if (list.isEmpty()) Text(if (showHistory) "还没有历史记录" else "还没有书签（长按可编辑）", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(list.take(400)) { p ->
                    PageRow(p, onClick = { tab?.let { b.load(it, p.url) }; onDismiss() },
                        onDelete = { if (showHistory) b.store.removeHistory(p) else b.store.removeBookmark(p) },
                        onLongClick = if (showHistory) null else ({ edit = p }))
                }
            }
        }
    }
    edit?.let { p ->
        var t by remember(p) { mutableStateOf(p.title) }
        var u by remember(p) { mutableStateOf(p.url) }
        AlertDialog(onDismissRequest = { edit = null }, title = { Text("编辑书签") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t, { t = it }, label = { Text("名称") }, singleLine = true)
                OutlinedTextField(u, { u = it }, label = { Text("网址") }, singleLine = true)
            } },
            confirmButton = { TextButton({ b.store.renameBookmark(p, t, u); edit = null }) { Text("保存") } },
            dismissButton = { TextButton({ edit = null }) { Text("取消") } })
    }
}

// ═══════════════════ 嗅探到的媒体 ═══════════════════

@Composable
internal fun MediaSheet(tab: Tab, b: BrowserController? = null, onDismiss: () -> Unit, onPick: (Sniffed) -> Unit) {
    // 打开时让页面再报一遍加载过的媒体（后退回来的页面、Service Worker 取的资源也能补上）
    if (b != null) LaunchedEffect(tab.id) { b.rescanMedia(tab) }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Text("资源嗅探", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("m3u8 / DASH 下一步选清晰度；播放过的视频更容易被发现", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            if (tab.media.isEmpty()) Text("还没发现音视频，试试先播放一下", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 480.dp)) {
                // 最新嗅探到的排最前（一次性链接旧的可能已经失效）
                items(tab.media.toList().sortedWith(compareBy<Sniffed> { order(it.type) }.thenByDescending { it.time })) { s ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pill(s.type, if (s.type in setOf("MP3", "M4A", "AAC", "FLAC", "WAV", "OGG", "OPUS")) Amber else Pink)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.url.substringBefore('?').substringAfterLast('/').ifBlank { s.url }, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, fontSize = 14.sp)
                                val ago = ((System.currentTimeMillis() - s.time) / 1000).coerceAtLeast(0)
                                Text(Uri.parse(s.url).host.orEmpty() + (if (s.size > 0) " · ${Fmt.size(s.size)}" else "") + " · " + (if (ago < 60) "${ago} 秒前" else "${ago / 60} 分钟前"),
                                    maxLines = 1, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val ctx = LocalContext.current
                            IconButton({ copyText(ctx, s.url) }) { Icon(Icons.Rounded.ContentCopy, "复制", Modifier.size(18.dp)) }
                            FilledTonalButton({ onPick(s) }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("下载") }
                        }
                    }
                }
            }
        }
    }
}

private fun order(type: String) = when (type) { "M3U8" -> 0; "DASH" -> 1; "MP4" -> 2; "视频" -> 3; else -> 4 }

// ═══════════════════ 页面资源 ═══════════════════

private data class Res(val url: String, val label: String, val kind: String)

@Composable
internal fun ResourcesSheet(b: BrowserController, tab: Tab, onDismiss: () -> Unit, onDownload: (List<String>) -> Unit) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    var kind by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    var sel by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(tab.id) { data = b.pageRequest(tab, "resources", 8000); loading = false }
    fun arr(name: String, k: String, label: (JSONObject) -> String): List<Res> {
        val a = data?.optJSONArray(name) ?: return emptyList()
        return List(a.length()) { a.getJSONObject(it) }.map { Res(it.optString("url"), label(it), k) }
    }
    val media = (tab.media.map { Res(it.url, it.type, "media") } + arr("media", "media") { it.optString("kind").let { k -> if (k == "audio") "音频" else "视频" } })
        .distinctBy { it.url.substringBefore('?') }.filter { !it.url.startsWith("blob:") }
    val images = arr("images", "image") { it.optString("alt") }
    val links = arr("links", "link") { it.optString("text") }
    val lists = listOf(media, images, links)
    val shown = lists[kind].filter { q.isBlank() || it.url.contains(q, true) || it.label.contains(q, true) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("页面资源", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("媒体", "图片", "链接").forEachIndexed { i, l -> FilterChip(kind == i, { kind = i; sel = emptySet() }, label = { Text("$l ${lists[i].size}") }, shape = CircleShape) }
            }
            OutlinedTextField(q, { q = it }, placeholder = { Text("筛选（例如 .zip、.mp4）") }, singleLine = true, leadingIcon = { Icon(Icons.Rounded.FilterList, null) },
                shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!loading && data == null && media.isEmpty()) Text("没读到页面内容（页面还在加载或不允许脚本）", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ sel = if (sel.size == shown.size) emptySet() else shown.map { it.url }.toSet() }) { Text(if (sel.size == shown.size && shown.isNotEmpty()) "全不选" else "全选") }
                Spacer(Modifier.weight(1f))
                Button({ onDownload(sel.toList()) }, enabled = sel.isNotEmpty()) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(4.dp)); Text("下载 ${sel.size}") }
            }
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(shown.take(800), key = { it.url }) { r ->
                    val ctx = LocalContext.current
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { sel = if (r.url in sel) sel - r.url else sel + r.url }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(r.url in sel, { sel = if (it) sel + r.url else sel - r.url })
                        Column(Modifier.weight(1f)) {
                            Text(r.label.ifBlank { r.url.substringBefore('?').substringAfterLast('/').ifBlank { r.url } }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                            Text(r.url, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ copyText(ctx, r.url) }) { Icon(Icons.Rounded.ContentCopy, "复制", Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }
}

// ═══════════════════ 广告拦截 ═══════════════════

@Composable
internal fun ShieldSheet(b: BrowserController, tab: Tab, onRules: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val host = tab.host.orEmpty()
    val white = b.store.isWhitelisted(host)
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shield, null, tint = Emerald, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("这个页面拦了 ${tab.blocked} 个广告请求", fontWeight = FontWeight.Bold)
                    Text("弹窗 / 跳转拦了 ${tab.popupsBlocked} 个 · 规则 ${AdBlock.ruleCount} 条", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("广告拦截", Modifier.weight(1f)); Switch(s.adBlock, { v -> updateSettings(ctx) { it.copy(adBlock = v) }; b.reloadSoon(tab) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("成人网站弹窗广告规则"); Text("拦截 popunder、点击跳转、透明遮罩", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Switch(s.adultAdBlock, { v -> updateSettings(ctx) { it.copy(adultAdBlock = v) }; b.reloadSoon(tab) })
            }
            if (host.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("在 $host 上拦截"); Text("关掉后本站不拦广告（白名单）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Switch(!white, { b.store.toggleWhitelist(host); b.reloadSoon(tab) })
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton({ onDismiss(); b.startPick() }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.Deselect, null); Spacer(Modifier.width(6.dp)); Text("点选隐藏网页元素") }
            val rules = b.store.hideRules[host].orEmpty()
            if (rules.isNotEmpty()) TextButton({ b.store.clearHideRules(host); b.reloadSoon(tab) }, Modifier.fillMaxWidth()) { Text("恢复本站隐藏的 ${rules.size} 个元素") }
            TextButton(onRules, Modifier.fillMaxWidth()) { Text("管理广告拦截规则") }
            if (!s.blockPopups) Text("弹窗拦截已在设置里关闭", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ═══════════════════ 长按 ═══════════════════

@Composable
internal fun LongPressSheet(b: BrowserController, lp: LongPress, onDismiss: () -> Unit, onDownload: (String) -> Unit) {
    val ctx = LocalContext.current
    val link = lp.link; val image = lp.image; val media = lp.media
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp).verticalScroll(rememberScrollState())) {
            Text(lp.linkText?.takeIf { it.isNotBlank() } ?: link ?: image ?: media.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp, start = 8.dp, end = 8.dp))
            @Composable fun item(text: String, icon: ImageVector, onClick: () -> Unit) =
                ListItem(headlineContent = { Text(text) }, leadingContent = { Icon(icon, null) },
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            if (link != null && link.startsWith("http")) {
                item("用云梭下载链接", Icons.Rounded.Download) { onDownload(link) }
                item("在新标签打开", Icons.Rounded.Tab) { onDismiss(); b.newTab(link, lp.tab.incognito) }
                item("在后台标签打开", Icons.Rounded.Layers) { onDismiss(); b.newTab(link, lp.tab.incognito, foreground = false); Toast.makeText(ctx, "已在后台打开", Toast.LENGTH_SHORT).show() }
                item("在无痕标签打开", Icons.Rounded.VisibilityOff) { onDismiss(); b.newTab(link, true) }
                item("复制链接", Icons.Rounded.ContentCopy) { onDismiss(); copyText(ctx, link) }
                lp.linkText?.takeIf { it.isNotBlank() }?.let { t -> item("复制链接文字", Icons.Rounded.TextFields) { onDismiss(); copyText(ctx, t) } }
                item("分享链接", Icons.Rounded.Share) { onDismiss(); ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "分享")) }
            } else if (link != null) {
                item("复制链接", Icons.Rounded.ContentCopy) { onDismiss(); copyText(ctx, link) }
            }
            if (image != null && image.startsWith("http")) {
                item("下载图片", Icons.Rounded.Image) { onDownload(image) }
                item("在新标签打开图片", Icons.Rounded.OpenInBrowser) { onDismiss(); b.newTab(image, lp.tab.incognito) }
                item("复制图片地址", Icons.Rounded.Link) { onDismiss(); copyText(ctx, image) }
            }
            if (media != null && media.startsWith("http")) {
                item("下载这个视频 / 音频", Icons.Rounded.VideoFile) { onDownload(media) }
                item("复制媒体地址", Icons.Rounded.Link) { onDismiss(); copyText(ctx, media) }
            }
        }
    }
}

// ═══════════════════ 对话框 ═══════════════════

@Composable
internal fun SavePageDialog(b: BrowserController, tab: Tab, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(pdf: Boolean) {
        busy = true
        scope.launch {
            val f = BrowserActions.savePage(b, tab, pdf)
            busy = false
            Toast.makeText(ctx, if (f != null) "已保存到 离线网页/${f.name}" else "保存失败", Toast.LENGTH_LONG).show()
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Rounded.SaveAlt, null) },
        title = { Text("保存网页") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("保存到下载目录的「离线网页」文件夹，可在「离线网页」里查看。GeckoView 不支持 MHTML，提供单文件 HTML 和 PDF 两种格式。", fontSize = 13.sp)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                FilledTonalButton({ save(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("HTML（离线网页，可再次打开）") }
                FilledTonalButton({ save(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("PDF（排版保留，适合分享）") }
            }
        },
        confirmButton = { TextButton(onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
internal fun ImportCookiesDialog(b: BrowserController, tab: Tab, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Rounded.Cookie, null) },
        title = { Text("导入 Cookies") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("支持 cookies.txt（Netscape 格式）、扩展导出的 JSON，或「a=1; b=2」（写入当前网站 ${tab.host ?: ""}）。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(text, { text = it }, minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth())
                TextButton({ text = readClipboard(ctx).orEmpty() }) { Text("从剪贴板粘贴") }
            }
        },
        confirmButton = {
            TextButton({
                val list = BrowserActions.parseCookies(text, tab.host)
                if (list.isEmpty()) { Toast.makeText(ctx, "没认出 Cookie", Toast.LENGTH_SHORT).show(); return@TextButton }
                busy = true
                scope.launch {
                    val n = BrowserActions.importCookies(list, tab.incognito)
                    busy = false
                    Toast.makeText(ctx, "导入了 $n 个 Cookie", Toast.LENGTH_SHORT).show()
                    if (n > 0 && !tab.isBlank) tab.session.reload()
                    onDismiss()
                }
            }, enabled = !busy && text.isNotBlank()) { Text("导入") }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
internal fun ClearDataDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var history by remember { mutableStateOf(true) }
    var cookies by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(true) }
    var perms by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.CleaningServices, null) },
        title = { Text("清除浏览数据") },
        text = {
            Column {
                @Composable fun line(t: String, v: Boolean, f: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clickable { f(!v) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(v, f); Text(t) }
                line("浏览历史", history) { history = it }
                line("Cookie 和网站数据（会退出登录）", cookies) { cookies = it }
                line("缓存的图片和文件", cache) { cache = it }
                line("网站权限和站点设置", perms) { perms = it }
            }
        },
        confirmButton = {
            TextButton({
                BrowserActions.clear(ctx, history, cookies, cache, perms)
                Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show(); onDismiss()
            }) { Text("清除", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
