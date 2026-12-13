package com.cranecloud.yunsuo.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.browser.AdBlock
import com.cranecloud.yunsuo.browser.BrowserController
import com.cranecloud.yunsuo.browser.Page
import com.cranecloud.yunsuo.browser.Sniffed
import com.cranecloud.yunsuo.browser.Tab

private enum class Sheet { NONE, TABS, BOOKMARKS, HISTORY, MEDIA, SHIELD }

@Composable
fun BrowserScreen(b: BrowserController, onExit: () -> Unit, onDownload: (PendingAdd) -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val settings by ctx.app.settings.state.collectAsState()
    if (b.tabs.isEmpty()) LaunchedEffect(Unit) { b.newTab() }
    val tab = b.tab ?: return
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var editing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    LaunchedEffect(Unit) { AdBlock.init(ctx, settings.adSubs) }
    DisposableEffect(Unit) { b.onResume(); onDispose { b.onPause() } }

    // 全屏视频：横屏 + 隐藏系统栏
    val custom = b.customView
    DisposableEffect(custom) {
        val ctrl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (custom != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (custom != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler {
        when {
            custom != null -> b.hideCustomView()
            b.pickMode -> b.cancelPick()
            editing -> { editing = false; focus.clearFocus() }
            tab.web?.canGoBack() == true -> tab.web?.goBack()
            tab.url.isNotBlank() -> b.goHome(tab)
            b.tabs.size > 1 -> b.closeTab(tab)
            else -> onExit()
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            AddressBar(b, tab, editing, onEditing = { editing = it }, onShield = { sheet = Sheet.SHIELD })
            if (tab.progress < 100 && tab.url.isNotBlank()) LinearProgressIndicator(
                progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp),
                trackColor = Color.Transparent, drawStopIndicator = {},
            ) else Spacer(Modifier.height(2.dp))
            b.refreshTaskId?.let { id ->
                val name = ctx.app.manager.views.collectAsState().value.firstOrNull { it.id == id }?.fileName ?: ""
                Banner("刷新链接：在网页上重新点一次下载「$name」，云梭会换上新地址续传", "取消") { b.refreshTaskId = null }
            }
            if (b.pickMode) Banner("点一下网页上想隐藏的元素", "取消") { b.cancelPick() }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val web = tab.web
                if (tab.url.isBlank() || web == null) StartPage(b, tab)
                else key(tab.id) {
                    AndroidView(factory = { (web.parent as? ViewGroup)?.removeView(web); web }, modifier = Modifier.fillMaxSize())
                }
                androidx.compose.animation.AnimatedVisibility(
                    tab.media.isNotEmpty() && tab.url.isNotBlank(), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { sheet = Sheet.MEDIA },
                        icon = { Icon(Icons.Rounded.VideoLibrary, null) },
                        text = { Text("发现 ${tab.media.size} 个媒体") },
                        shape = RoundedCornerShape(18.dp),
                        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            BottomBar(
                b, tab,
                onTabs = { sheet = Sheet.TABS },
                onMenu = { menu = true },
                menuContent = {
                    BrowserMenu(b, tab, menu, onDismiss = { menu = false }, onSheet = { sheet = it; menu = false }, onExit = onExit, onDownload = onDownload)
                },
            )
        }
        if (custom != null) AndroidView(
            factory = { (custom.parent as? ViewGroup)?.removeView(custom); custom },
            modifier = Modifier.fillMaxSize().background(Color.Black),
        )
    }

    when (sheet) {
        Sheet.TABS -> TabsSheet(b) { sheet = Sheet.NONE }
        Sheet.BOOKMARKS, Sheet.HISTORY -> LibrarySheet(b, sheet == Sheet.HISTORY) { sheet = Sheet.NONE }
        Sheet.MEDIA -> MediaSheet(tab, onDismiss = { sheet = Sheet.NONE }) { s ->
            sheet = Sheet.NONE
            onDownload(mediaRequest(s))
        }
        Sheet.SHIELD -> ShieldSheet(b, tab) { sheet = Sheet.NONE }
        Sheet.NONE -> {}
    }
    b.longPress?.let { lp -> LongPressSheet(b, lp.link, lp.image, onDismiss = { b.longPress = null }, onDownload = { u ->
        b.longPress = null
        onDownload(PendingAdd(urls = listOf(u), headers = pageHeaders(u, lp.tab.url)))
    }) }
}

fun pageHeaders(url: String, page: String?): Map<String, String> {
    val h = LinkedHashMap<String, String>()
    page?.takeIf { it.startsWith("http") }?.let { h["Referer"] = it }
    android.webkit.CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { h["Cookie"] = it }
    return h
}

private fun mediaRequest(s: Sniffed): PendingAdd {
    val base = s.title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(80)
    val ext = when (s.type) { "M3U8", "DASH", "MP4", "视频" -> "mp4"; else -> s.type.lowercase() }
    return PendingAdd(urls = listOf(s.url), headers = pageHeaders(s.url, s.referer), fileName = base.takeIf { it.isNotBlank() }?.let { "$it.$ext" })
}

@Composable
private fun Banner(text: String, action: String, onAction: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(vertical = 10.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
            TextButton(onAction) { Text(action) }
        }
    }
}

@Composable
private fun AddressBar(b: BrowserController, tab: Tab, editing: Boolean, onEditing: (Boolean) -> Unit, onShield: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    var value by remember { mutableStateOf(TextFieldValue("")) }
    LaunchedEffect(editing) {
        if (editing) { value = TextFieldValue(tab.url, TextRange(0, tab.url.length)); runCatching { focus.requestFocus() } }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.weight(1f).height(44.dp)) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val secure = tab.url.startsWith("https")
                Icon(
                    when { tab.incognito -> Icons.Rounded.VisibilityOff; editing || tab.url.isBlank() -> Icons.Rounded.Search; secure -> Icons.Rounded.Lock; else -> Icons.Rounded.Public },
                    null, Modifier.size(18.dp), tint = if (tab.incognito) Violet else scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                if (editing) {
                    androidx.compose.foundation.text.BasicTextField(
                        value, { value = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = {
                            b.load(tab, value.text); onEditing(false); fm.clearFocus()
                        }),
                        modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (!it.isFocused && editing) onEditing(false) },
                    )
                    if (value.text.isNotEmpty()) Icon(Icons.Rounded.Close, "清空", Modifier.size(20.dp).clip(CircleShape).clickable { value = TextFieldValue("") })
                } else {
                    Text(
                        if (tab.url.isBlank()) "搜索或输入网址" else tab.host ?: tab.url,
                        color = if (tab.url.isBlank()) scheme.onSurfaceVariant else scheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                        modifier = Modifier.weight(1f).clickable { onEditing(true) },
                    )
                    if (tab.url.isNotBlank()) {
                        if (tab.progress < 100) Icon(Icons.Rounded.Close, "停止", Modifier.size(22.dp).clip(CircleShape).clickable { tab.web?.stopLoading() })
                        else Icon(Icons.Rounded.Refresh, "刷新", Modifier.size(22.dp).clip(CircleShape).clickable { tab.web?.reload() })
                    }
                }
            }
        }
        if (!editing && tab.url.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            BadgedBox(badge = { if (tab.blocked > 0) Badge { Text(if (tab.blocked > 99) "99+" else "${tab.blocked}") } }) {
                IconButton(onShield) {
                    val off = !LocalContext.current.app.settings.value.adBlock || b.store.isWhitelisted(tab.host)
                    Icon(if (off) Icons.Rounded.GppMaybe else Icons.Rounded.Shield, "广告拦截", tint = if (off) scheme.outline else Emerald)
                }
            }
        }
    }
}

@Composable
private fun BottomBar(b: BrowserController, tab: Tab, onTabs: () -> Unit, onMenu: () -> Unit, menuContent: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.navigationBarsPadding().height(54.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton({ tab.web?.goBack() }, enabled = tab.canBack && tab.url.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "后退") }
            IconButton({ tab.web?.goForward() }, enabled = tab.canForward && tab.url.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前进") }
            IconButton({ b.goHome(tab) }) { Icon(Icons.Rounded.Home, "主页") }
            IconButton(onTabs) {
                Box(Modifier.size(24.dp).border(2.dp, LocalContentColor.current, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                    Text("${b.tabs.size}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Box {
                IconButton(onMenu) { Icon(Icons.Rounded.MoreVert, "菜单") }
                menuContent()
            }
        }
    }
}

@Composable
private fun BrowserMenu(b: BrowserController, tab: Tab, open: Boolean, onDismiss: () -> Unit, onSheet: (Sheet) -> Unit, onExit: () -> Unit, onDownload: (PendingAdd) -> Unit) {
    val ctx = LocalContext.current
    DropdownMenu(open, onDismiss) {
        DropdownMenuItem({ Text("新建标签") }, { onDismiss(); b.newTab() }, leadingIcon = { Icon(Icons.Rounded.Add, null) })
        DropdownMenuItem({ Text("新建无痕标签") }, { onDismiss(); b.newTab(incognito = true) }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) })
        DropdownMenuItem({ Text("书签") }, { onSheet(Sheet.BOOKMARKS) }, leadingIcon = { Icon(Icons.Rounded.Bookmarks, null) })
        DropdownMenuItem({ Text("历史记录") }, { onSheet(Sheet.HISTORY) }, leadingIcon = { Icon(Icons.Rounded.History, null) })
        if (tab.url.isNotBlank()) {
            val marked = b.store.isBookmarked(tab.url)
            DropdownMenuItem({ Text(if (marked) "取消书签" else "加入书签") }, { onDismiss(); b.store.toggleBookmark(tab.title, tab.url) },
                leadingIcon = { Icon(if (marked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, null) })
            DropdownMenuItem({ Text("电脑版网页") }, { onDismiss(); b.setDesktop(tab, !tab.desktop) },
                leadingIcon = { Icon(Icons.Rounded.Computer, null) }, trailingIcon = { Checkbox(tab.desktop, null) })
            DropdownMenuItem({ Text("隐藏网页元素") }, { onDismiss(); b.startPick() }, leadingIcon = { Icon(Icons.Rounded.Deselect, null) })
            DropdownMenuItem({ Text("用云梭下载这个网址") }, { onDismiss(); onDownload(PendingAdd(urls = listOf(tab.url), headers = pageHeaders(tab.url, null))) },
                leadingIcon = { Icon(Icons.Rounded.Download, null) })
            DropdownMenuItem({ Text("复制链接") }, { onDismiss(); copyText(ctx, tab.url) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
            DropdownMenuItem({ Text("分享") }, {
                onDismiss()
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url), "分享链接"))
            }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
            DropdownMenuItem({ Text("用其他浏览器打开") }, {
                onDismiss()
                runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(tab.url)), "打开方式")) }
            }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) })
        }
        HorizontalDivider()
        DropdownMenuItem({ Text("回到下载列表") }, { onDismiss(); onExit() }, leadingIcon = { Icon(Icons.Rounded.DownloadDone, null) })
    }
}

@Composable
private fun StartPage(b: BrowserController, tab: Tab) {
    val scheme = MaterialTheme.colorScheme
    var q by remember { mutableStateOf("") }
    val fm = LocalFocusManager.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Spacer(Modifier.height(36.dp))
            Text(
                if (tab.incognito) "无痕模式" else "云梭",
                style = MaterialTheme.typography.displayMedium.copy(brush = Brush.linearGradient(listOf(scheme.primary, Cyan))),
                fontWeight = FontWeight.Black,
            )
            if (tab.incognito) Text("不记历史、不留缓存（Cookie 与普通标签共用）", fontSize = 12.sp, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                q, { q = it }, placeholder = { Text("搜索或输入网址") }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (q.isNotBlank()) { b.load(tab, q); fm.clearFocus() } }),
                shape = RoundedCornerShape(26.dp), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(28.dp))
        }
        item {
            val marks = b.store.bookmarks.take(8)
            LazyVerticalGrid(GridCells.Fixed(4), Modifier.fillMaxWidth().heightIn(max = 260.dp), userScrollEnabled = false,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(marks) { p -> SiteTile(p) { b.load(tab, p.url) } }
            }
        }
        val recent = if (tab.incognito) emptyList() else b.store.history.take(6)
        if (recent.isNotEmpty()) {
            item {
                Text("最近访问", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp))
            }
            items(recent) { p -> PageRow(p, onClick = { b.load(tab, p.url) }) }
        }
    }
}

@Composable
private fun SiteTile(p: Page, onClick: () -> Unit) {
    val colors = listOf(Indigo, Pink, Emerald, Amber, Cyan, Violet, Rose)
    val c = colors[(p.url.hashCode() and 0x7fffffff) % colors.size]
    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(50.dp).clip(RoundedCornerShape(16.dp)).background(c.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
            Text(p.title.take(1).uppercase(), color = c, fontWeight = FontWeight.Black, fontSize = 20.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(p.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PageRow(p: Page, onClick: () -> Unit, onDelete: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Public, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            Text(p.url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onDelete != null) IconButton(onDelete) { Icon(Icons.Rounded.Close, "删除", Modifier.size(18.dp)) }
    }
}

@Composable
private fun TabsSheet(b: BrowserController, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${b.tabs.size} 个标签", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton({ b.closeAll(); b.newTab(); onDismiss() }) { Text("全部关闭") }
                FilledTonalButton({ b.newTab(); onDismiss() }) { Icon(Icons.Rounded.Add, null); Text("新标签") }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 480.dp)) {
                items(b.tabs.toList(), key = { it.id }) { t ->
                    val sel = b.tab === t
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { b.select(t); onDismiss() },
                    ) {
                        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (t.incognito) Icons.Rounded.VisibilityOff else Icons.Rounded.Tab, null, tint = if (t.incognito) Violet else LocalContentColor.current)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title.ifBlank { if (t.url.isBlank()) "起始页" else t.url }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                if (t.url.isNotBlank()) Text(t.host ?: t.url, fontSize = 12.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton({ b.closeTab(t); if (b.tabs.isEmpty()) { b.newTab(); onDismiss() } }) { Icon(Icons.Rounded.Close, "关闭") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarySheet(b: BrowserController, history: Boolean, onDismiss: () -> Unit) {
    var showHistory by remember { mutableStateOf(history) }
    var q by remember { mutableStateOf("") }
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
            if (list.isEmpty()) Text(if (showHistory) "还没有历史记录" else "还没有书签", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(list.take(300)) { p ->
                    PageRow(p, onClick = { tab?.let { b.load(it, p.url) }; onDismiss() },
                        onDelete = { if (showHistory) b.store.removeHistory(p) else b.store.removeBookmark(p) })
                }
            }
        }
    }
}

@Composable
private fun MediaSheet(tab: Tab, onDismiss: () -> Unit, onPick: (Sniffed) -> Unit) {
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Text("这个网页里的媒体", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("m3u8 / DASH 会在下一步选清晰度；播放过的视频更容易被发现", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 480.dp)) {
                items(tab.media.toList().sortedBy { order(it.type) }) { s ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pill(s.type, if (s.type in setOf("MP3", "M4A", "AAC", "FLAC", "WAV")) Amber else Pink)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.url.substringBefore('?').substringAfterLast('/').ifBlank { s.url }, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, fontSize = 14.sp)
                                Text(Uri.parse(s.url).host.orEmpty(), maxLines = 1, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun ShieldSheet(b: BrowserController, tab: Tab, onDismiss: () -> Unit) {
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
                    Text("弹窗拦了 ${tab.popupsBlocked} 个 · 规则 ${AdBlock.ruleCount} 条", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("广告拦截", Modifier.weight(1f)); Switch(s.adBlock, { v -> ctx.app.settings.update { it.copy(adBlock = v) } })
            }
            if (host.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("在 $host 上拦截"); Text("关掉后把这个网站加入白名单", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Switch(!white, { b.store.toggleWhitelist(host); tab.web?.reload() })
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton({ onDismiss(); b.startPick() }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.Deselect, null); Spacer(Modifier.width(6.dp)); Text("点选隐藏网页元素") }
            val rules = b.store.hideRules[host].orEmpty()
            if (rules.isNotEmpty()) TextButton({ b.store.clearHideRules(host); tab.web?.reload() }, Modifier.fillMaxWidth()) {
                Text("恢复本站隐藏的 ${rules.size} 个元素")
            }
            if (s.blockPopups.not()) Text("弹窗拦截已在设置里关闭", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LongPressSheet(b: BrowserController, link: String?, image: String?, onDismiss: () -> Unit, onDownload: (String) -> Unit) {
    val ctx = LocalContext.current
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            Text(link ?: image.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp, start = 8.dp, end = 8.dp))
            @Composable fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
                ListItem(headlineContent = { Text(text) }, leadingContent = { Icon(icon, null) },
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            if (link != null && link.startsWith("http")) {
                item("用云梭下载链接", Icons.Rounded.Download) { onDownload(link) }
                item("在新标签打开", Icons.Rounded.Tab) { onDismiss(); b.newTab(link, b.tab?.incognito == true) }
                item("在后台标签打开", Icons.Rounded.Layers) {
                    onDismiss(); b.newTab(link, b.tab?.incognito == true, foreground = false)
                    Toast.makeText(ctx, "已在后台打开", Toast.LENGTH_SHORT).show()
                }
                item("复制链接", Icons.Rounded.ContentCopy) { onDismiss(); copyText(ctx, link) }
            }
            if (image != null && image.startsWith("http")) {
                item("下载图片", Icons.Rounded.Image) { onDownload(image) }
                item("复制图片地址", Icons.Rounded.Link) { onDismiss(); copyText(ctx, image) }
            }
        }
    }
}
