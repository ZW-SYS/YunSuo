package com.cranecloud.yunsuo.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cranecloud.yunsuo.Screen
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.browser.AdBlock
import com.cranecloud.yunsuo.browser.BrowserActions
import com.cranecloud.yunsuo.browser.BrowserController
import com.cranecloud.yunsuo.browser.Favicons
import com.cranecloud.yunsuo.browser.LongPress
import com.cranecloud.yunsuo.browser.Page
import com.cranecloud.yunsuo.browser.Shortcut
import com.cranecloud.yunsuo.browser.Sniffed
import com.cranecloud.yunsuo.browser.Speaker
import com.cranecloud.yunsuo.browser.Tab
import com.cranecloud.yunsuo.engine.Fmt
import kotlinx.coroutines.launch
import java.io.File

private enum class Sheet { NONE, TABS, BOOKMARKS, HISTORY, MEDIA, SHIELD, MENU, RESOURCES, CUSTOMIZE }
private enum class Dlg { NONE, SAVE, COOKIES, CLEAR, FIRE }

@Composable
fun BrowserScreen(b: BrowserController, onExit: () -> Unit, onDownload: (PendingAdd) -> Unit, onNav: (Screen) -> Unit, onScanQr: ((String?) -> Unit) -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val settings by ctx.app.settings.state.collectAsState()
    if (b.tabs.isEmpty()) {
        LaunchedEffect(Unit) { if (!b.restoreTabs()) b.newTab() }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val tab = b.tab ?: return
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var dlg by remember { mutableStateOf(Dlg.NONE) }
    var editing by remember { mutableStateOf(false) }
    var editShortcut by remember { mutableStateOf<Shortcut?>(null) }
    var addShortcut by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(b.showTabs) { if (b.showTabs) { sheet = Sheet.TABS; b.showTabs = false } }
    DisposableEffect(Unit) { b.onResume(); onDispose { b.captureCurrentThumb(); b.onPause() } }

    // 全屏视频：横屏 + 隐藏系统栏
    val full = b.fullscreen
    DisposableEffect(full) {
        val ctrl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (full) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (full) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler {
        when {
            editing -> editing = false
            full -> b.exitFullscreen()
            b.find != null -> b.closeFind()
            b.pickMode -> b.cancelPick()
            tab.canBack -> tab.session.goBack()
            // 没有后退历史：直接回云梭下载列表（标签保留，下次进来还在）
            else -> onExit()
        }
    }

    fun download(url: String, name: String? = null, page: Tab = tab) {
        scope.launch { onDownload(PendingAdd(urls = listOf(url), headers = b.headersFor(url, page), fileName = name)) }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().then(if (full) Modifier else Modifier.statusBarsPadding())) {
                AndroidView(factory = { (b.view.parent as? ViewGroup)?.removeView(b.view); b.view }, modifier = Modifier.fillMaxSize())
                if (tab.isBlank && !full) StartPage(b, tab, onSearch = { editing = true }, onScan = {
                    onScanQr { r -> r?.let { b.load(tab, it) } }
                }, onCustomize = { sheet = Sheet.CUSTOMIZE }, onEdit = { editShortcut = it }, onAdd = { addShortcut = true })
                if (tab.crashed) CrashPane { b.reloadCrashed(tab) }
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                    b.refreshTaskId?.let { id ->
                        val name = ctx.app.manager.views.collectAsState().value.firstOrNull { it.id == id }?.fileName ?: ""
                        Banner(Icons.Rounded.Autorenew, "刷新链接：在网页上重新点一次下载「$name」，云梭会换上新地址续传", "取消") { b.refreshTaskId = null }
                    }
                    if (b.pickMode) Banner(Icons.Rounded.TouchApp, "点一下网页上想隐藏的元素", "取消") { b.cancelPick() }
                    if (Speaker.speaking) Banner(Icons.Rounded.RecordVoiceOver, "正在朗读：${Speaker.title}", "停止") { Speaker.stop() }
                }
                androidx.compose.animation.AnimatedVisibility(
                    tab.media.isNotEmpty() && !tab.isBlank && !full, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { sheet = Sheet.MEDIA },
                        icon = { Icon(Icons.Rounded.VideoLibrary, null) },
                        text = { Text("${tab.media.size} 个媒体") },
                        shape = RoundedCornerShape(20.dp),
                        containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (!full) {
                if (b.find != null) FindBar(b) else BottomBar(b, tab, onEdit = { editing = true }, onTabs = { sheet = Sheet.TABS },
                    onMenu = { sheet = Sheet.MENU }, onShield = { sheet = Sheet.SHIELD }, onDownloads = onExit)
            }
        }
        if (editing) SearchOverlay(b, tab, onClose = { editing = false }, onScan = {
            editing = false; onScanQr { r -> r?.let { b.load(tab, it) } }
        })
    }

    when (sheet) {
        Sheet.TABS -> TabsSheet(b) { sheet = Sheet.NONE }
        Sheet.BOOKMARKS, Sheet.HISTORY -> LibrarySheet(b, sheet == Sheet.HISTORY) { sheet = Sheet.NONE }
        Sheet.MEDIA -> MediaSheet(tab, b, onDismiss = { sheet = Sheet.NONE }) { s ->
            sheet = Sheet.NONE
            // 一次性 / 带签名的链接：点下载时再让页面报一遍，用最新嗅探到的地址，并带上当前的 Cookie / Referer / Origin
            scope.launch { val f = b.freshest(tab, s); download(f.url, mediaName(f)) }
        }
        Sheet.SHIELD -> ShieldSheet(b, tab, onRules = { sheet = Sheet.NONE; onNav(Screen.BrowserPage("adrules")) }) { sheet = Sheet.NONE }
        Sheet.RESOURCES -> ResourcesSheet(b, tab, onDismiss = { sheet = Sheet.NONE }) { urls ->
            sheet = Sheet.NONE
            scope.launch {
                val h = b.headersFor(urls.first(), tab).toMutableMap()
                if (urls.map { Uri.parse(it).host }.distinct().size > 1) h.remove("Cookie")
                onDownload(PendingAdd(urls = urls, headers = h, fileName = if (urls.size == 1) null else null))
            }
        }
        Sheet.CUSTOMIZE -> CustomizeSheet { sheet = Sheet.NONE }
        Sheet.MENU -> BrowserMenuSheet(
            b, tab,
            onDismiss = { sheet = Sheet.NONE },
            onSheet = { sheet = Sheet.valueOf(it.toString()) },
            onDlg = { sheet = Sheet.NONE; dlg = Dlg.valueOf(it.toString()) },
            onExit = onExit, onNav = { sheet = Sheet.NONE; onNav(it) },
            onDownloadUrl = { sheet = Sheet.NONE; download(tab.url) },
            onScan = { sheet = Sheet.NONE; onScanQr { r -> r?.let { t -> b.newTab(t, tab.incognito) } } },
        )
        Sheet.NONE -> {}
    }
    when (dlg) {
        Dlg.SAVE -> SavePageDialog(b, tab) { dlg = Dlg.NONE }
        Dlg.COOKIES -> ImportCookiesDialog(b, tab) { dlg = Dlg.NONE }
        Dlg.CLEAR -> ClearDataDialog { dlg = Dlg.NONE }
        Dlg.FIRE -> AlertDialog(
            onDismissRequest = { dlg = Dlg.NONE },
            icon = { Icon(Icons.Rounded.LocalFireDepartment, null) },
            title = { Text("一键清除") },
            text = { Text("关闭所有标签，并清空历史、Cookie、缓存、网站数据和网站权限。登录状态都会丢失，下载任务不受影响。") },
            confirmButton = { TextButton({ dlg = Dlg.NONE; b.fire() }) { Text("全部清除") } },
            dismissButton = { TextButton({ dlg = Dlg.NONE }) { Text("取消") } },
        )
        Dlg.NONE -> {}
    }
    b.longPress?.let { lp ->
        LongPressSheet(b, lp, onDismiss = { b.longPress = null }, onDownload = { u -> b.longPress = null; download(u, page = lp.tab) })
    }
    editShortcut?.let { s -> ShortcutDialog(b, s) { editShortcut = null } }
    if (addShortcut) ShortcutDialog(b, null, prefill = tab.takeIf { !it.isBlank }) { addShortcut = false }
}

private fun mediaName(s: Sniffed): String? {
    val base = s.title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(80)
    val ext = when (s.type) { "M3U8", "DASH", "MP4", "视频" -> "mp4"; else -> s.type.lowercase() }
    return base.takeIf { it.isNotBlank() }?.let { "$it.$ext" }
}

// ═══════════════════ 起始页 ═══════════════════

val WALLPAPERS = listOf(
    "g1" to listOf(Color(0xFF6366F1), Color(0xFF06B6D4)),
    "g2" to listOf(Color(0xFFF472B6), Color(0xFFFB923C)),
    "g3" to listOf(Color(0xFF10B981), Color(0xFF3B82F6)),
    "g4" to listOf(Color(0xFF0F172A), Color(0xFF334155)),
    "g5" to listOf(Color(0xFFA78BFA), Color(0xFFF0ABFC)),
    "g6" to listOf(Color(0xFFFDE68A), Color(0xFF86EFAC)),
)

private fun wallpaperFile(ctx: android.content.Context) = File(ctx.filesDir, "browser/wallpaper.jpg")

@Composable
private fun Wallpaper(mode: String, incognito: Boolean, modifier: Modifier = Modifier): Boolean {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    if (incognito) { Box(modifier.background(Brush.verticalGradient(listOf(Color(0xFF1E1B2E), Color(0xFF0F0E17))))); return true }
    when {
        mode == "image" -> {
            val f = wallpaperFile(ctx)
            val img = remember(f.lastModified()) { runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() }
            if (img != null) {
                Box(modifier) {
                    Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f)))
                }
                return true
            }
        }
        mode.startsWith("g") -> WALLPAPERS.firstOrNull { it.first == mode }?.let { (_, c) ->
            Box(modifier.background(Brush.linearGradient(c))); return mode == "g4" || mode == "g1" || mode == "g5"
        }
        mode == "none" -> { Box(modifier.background(scheme.background)); return false }
    }
    // auto：跟随 Material You 主题色的柔和渐变
    Box(modifier.background(Brush.verticalGradient(listOf(scheme.primaryContainer.copy(alpha = .75f), scheme.surface, scheme.surface))))
    return false
}

@Composable
private fun StartPage(b: BrowserController, tab: Tab, onSearch: () -> Unit, onScan: () -> Unit, onCustomize: () -> Unit, onEdit: (Shortcut) -> Unit, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        val onImage = Wallpaper(s.startWallpaper, tab.incognito, Modifier.fillMaxSize())
        val fg = if (onImage) Color.White else scheme.onSurface
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(72.dp))
            if (s.startLogo || tab.incognito) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(Indigo, Cyan))), contentAlignment = Alignment.Center) {
                        Icon(if (tab.incognito) Icons.Rounded.VisibilityOff else Icons.Rounded.Bolt, null, tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(if (tab.incognito) "无痕浏览" else "云梭", fontSize = 34.sp, fontWeight = FontWeight.Black, color = fg)
                }
                if (tab.incognito) Text("不记录历史、Cookie 和缓存；关掉所有无痕标签后自动清除", fontSize = 12.sp, color = fg.copy(alpha = .7f),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(28.dp))
            } else Spacer(Modifier.height(24.dp))
            // 唯一的搜索入口
            Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerLowest, shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(28.dp)).clickable(onClick = onSearch)) {
                Row(Modifier.padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = scheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text("搜索或输入网址", color = scheme.onSurfaceVariant, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    IconButton(onScan) { Icon(Icons.Rounded.QrCodeScanner, "扫码", tint = scheme.onSurfaceVariant) }
                }
            }
            Spacer(Modifier.height(28.dp))
            // 快捷方式网格
            val list = b.store.shortcuts.toList()
            val cells: List<Shortcut?> = list + listOf(null)
            cells.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    row.forEach { sc ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                            if (sc == null) AddTile(fg, onAdd) else ShortcutTile(sc, fg, onClick = { b.load(tab, sc.url) }, onLongClick = { onEdit(sc) })
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            val recent = if (tab.incognito || !s.startRecent) emptyList() else b.store.history.take(5)
            if (recent.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Surface(shape = RoundedCornerShape(24.dp), color = scheme.surfaceContainerLowest.copy(alpha = .92f), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 8.dp, horizontal = 8.dp)) {
                        Text("最近访问", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 10.dp, top = 4.dp, bottom = 4.dp))
                        recent.forEach { p -> PageRow(p, onClick = { b.load(tab, p.url) }) }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
        IconButton(onCustomize, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Icon(Icons.Rounded.Tune, "自定义起始页", tint = fg.copy(alpha = .8f))
        }
    }
}

/** 网站图标：缓存里有就显示，没有就下载；失败显示首字 */
@Composable
fun SiteIcon(url: String, title: String, size: Dp, corner: Dp = size / 3, fetch: Boolean = true) {
    val host = remember(url) { Favicons.hostOf(url) }
    val ver = host?.let { Favicons.version[it] } ?: 0
    val bmp = remember(host, ver) { host?.let { Favicons.get(it) }?.asImageBitmap() }
    // fetch=false：无痕标签不去下载、不往磁盘缓存图标（否则会留下访问过哪些网站的痕迹）
    LaunchedEffect(host) { if (fetch && host != null && bmp == null) Favicons.ensure(url) }
    if (bmp != null) Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(Color.White), contentAlignment = Alignment.Center) {
        Image(bmp, null, modifier = Modifier.size(size * 0.62f))
    } else LetterIcon(title.ifBlank { host ?: "?" }, colorFor(url), size, corner)
}

private val TILE_COLORS = listOf(Indigo, Pink, Emerald, Amber, Cyan, Violet, Rose, Color(0xFF0EA5E9))
private fun colorFor(key: String) = TILE_COLORS[(key.hashCode() and 0x7fffffff) % TILE_COLORS.size]

@Composable
private fun LetterIcon(text: String, color: Color, size: Dp, corner: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(color), contentAlignment = Alignment.Center) {
        Text(text.take(2).let { if (it.length == 2 && it.all { c -> c.code < 128 }) it.take(1) else it }.uppercase(),
            color = Color.White, fontWeight = FontWeight.Black, fontSize = (size.value * 0.38f).sp, maxLines = 1)
    }
}

@Composable
private fun ShortcutIcon(sc: Shortcut, size: Dp) {
    val corner = size / 3
    when {
        sc.icon.startsWith("text:") -> {
            val parts = sc.icon.split(':')
            val txt = parts.getOrNull(1).orEmpty().ifBlank { sc.title }
            val col = runCatching { Color(android.graphics.Color.parseColor(parts.getOrNull(2))) }.getOrDefault(colorFor(sc.url))
            LetterIcon(txt, col, size, corner)
        }
        sc.icon.startsWith("file:") -> {
            val path = sc.icon.removePrefix("file:")
            val img = remember(path, File(path).lastModified()) { runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull() }
            if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(RoundedCornerShape(corner)))
            else SiteIcon(sc.url, sc.title, size, corner)
        }
        else -> SiteIcon(sc.url, sc.title, size, corner)
    }
}

@Composable
private fun ShortcutTile(sc: Shortcut, fg: Color, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(Modifier.width(76.dp).clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.shadow(3.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp))) { ShortcutIcon(sc, 54.dp) }
        Spacer(Modifier.height(6.dp))
        Text(sc.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = fg)
    }
}

@Composable
private fun AddTile(fg: Color, onClick: () -> Unit) {
    Column(Modifier.width(76.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(18.dp)).border(1.5.dp, fg.copy(alpha = .35f), RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Add, null, tint = fg.copy(alpha = .8f))
        }
        Spacer(Modifier.height(6.dp))
        Text("添加", fontSize = 12.sp, color = fg.copy(alpha = .8f))
    }
}

@Composable
private fun ShortcutDialog(b: BrowserController, sc: Shortcut?, prefill: Tab? = null, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var title by remember { mutableStateOf(sc?.title ?: prefill?.title.orEmpty()) }
    var url by remember { mutableStateOf(sc?.url ?: prefill?.url.orEmpty()) }
    var icon by remember { mutableStateOf(sc?.icon ?: "auto") }
    var text by remember { mutableStateOf(icon.split(':').getOrNull(1).orEmpty()) }
    var color by remember { mutableStateOf(icon.split(':').getOrNull(2) ?: "#4F46E5") }
    val id = remember { sc?.id ?: System.currentTimeMillis() }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val src = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            val side = minOf(src.width, src.height)
            val sq = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val out = android.graphics.Bitmap.createScaledBitmap(sq, 192, 192, true)
            val f = File(b.store.iconDir, "$id.png")
            f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            icon = "file:${f.absolutePath}"
        }.onFailure { Toast.makeText(ctx, "图片读取失败", Toast.LENGTH_SHORT).show() }
    }
    val preview = Shortcut(id, title, url.ifBlank { "https://example.com" }, if (icon.startsWith("text:")) "text:$text:$color" else icon)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (sc == null) "添加快捷方式" else "编辑快捷方式") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ShortcutIcon(preview, 56.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        OutlinedTextField(title, { title = it }, label = { Text("名称") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    }
                }
                OutlinedTextField(url, { url = it }, label = { Text("网址") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Text("图标", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(icon == "auto", { icon = "auto" }, label = { Text("网站图标") })
                    FilterChip(icon.startsWith("text:"), { icon = "text:$text:$color"; if (text.isBlank()) text = title.take(1) }, label = { Text("文字") })
                    FilterChip(icon.startsWith("file:"), { pick.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }, label = { Text("相册") })
                }
                if (icon.startsWith("text:")) {
                    OutlinedTextField(text, { text = it.take(2) }, label = { Text("图标文字（1～2 个字）") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("#4F46E5", "#EC4899", "#10B981", "#F59E0B", "#06B6D4", "#8B5CF6", "#EF4444", "#111827").forEach { c ->
                            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(android.graphics.Color.parseColor(c)))
                                .then(if (c == color) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                .clickable { color = c })
                        }
                    }
                }
                if (sc != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ b.store.moveShortcut(sc, -1) }) { Icon(Icons.Rounded.ChevronLeft, null); Text("前移") }
                    OutlinedButton({ b.store.moveShortcut(sc, 1) }) { Text("后移"); Icon(Icons.Rounded.ChevronRight, null) }
                }
                if (sc != null) TextButton({ b.store.removeShortcut(sc); onDismiss() }) {
                    Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(6.dp)); Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton({
                val u = b.toUrl(url) ?: return@TextButton
                val ic = if (icon.startsWith("text:")) "text:${text.ifBlank { title.take(1) }}:$color" else icon
                if (sc == null) b.store.shortcuts.add(Shortcut(id, title.ifBlank { Uri.parse(u).host ?: u }, u, ic)).also { b.store.saveShortcuts() }
                else b.store.updateShortcut(sc.copy(title = title.ifBlank { sc.title }, url = u, icon = ic))
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
private fun CustomizeSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val bmp = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            val scale = minOf(1f, 1600f / maxOf(bmp.width, bmp.height))
            val out = android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            val f = wallpaperFile(ctx).apply { parentFile?.mkdirs() }
            f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
            updateSettings(ctx) { it.copy(startWallpaper = "image") }
        }.onFailure { Toast.makeText(ctx, "图片读取失败", Toast.LENGTH_SHORT).show() }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("自定义起始页", style = MaterialTheme.typography.titleMedium)
            Text("壁纸", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val scheme = MaterialTheme.colorScheme
                WallChip("跟随主题", s.startWallpaper == "auto", Brush.verticalGradient(listOf(scheme.primaryContainer, scheme.surface))) { updateSettings(ctx) { it.copy(startWallpaper = "auto") } }
                WALLPAPERS.forEach { (k, c) -> WallChip(null, s.startWallpaper == k, Brush.linearGradient(c)) { updateSettings(ctx) { it.copy(startWallpaper = k) } } }
                WallChip("纯色", s.startWallpaper == "none", SolidColor(scheme.background)) { updateSettings(ctx) { it.copy(startWallpaper = "none") } }
                WallChip("相册", s.startWallpaper == "image", SolidColor(scheme.surfaceContainerHighest)) {
                    pick.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
            SwitchLine("显示 Logo", s.startLogo) { v -> updateSettings(ctx) { it.copy(startLogo = v) } }
            SwitchLine("显示最近访问", s.startRecent) { v -> updateSettings(ctx) { it.copy(startRecent = v) } }
            Text("长按快捷方式可以改名、换图标、排序或删除。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WallChip(label: String?, selected: Boolean, brush: Brush, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(width = 56.dp, height = 84.dp).clip(RoundedCornerShape(14.dp)).background(brush)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            if (label == "相册") Icon(Icons.Rounded.AddPhotoAlternate, null)
            if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp))
        }
        if (label != null) Text(label, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun SwitchLine(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f)); Switch(checked, onChange)
    }
}

@Composable
private fun CrashPane(onReload: () -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Rounded.SentimentDissatisfied, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(12.dp))
        Text("这个页面崩溃了", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        FilledTonalButton(onReload) { Text("重新加载") }
    }
}

@Composable
private fun Banner(icon: ImageVector, text: String, action: String, onAction: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp), shadowElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(10.dp))
            Text(text, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(vertical = 10.dp), color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton(onAction) { Text(action) }
        }
    }
}

// ═══════════════════ 底部栏（地址栏在底部） ═══════════════════

@Composable
private fun BottomBar(b: BrowserController, tab: Tab, onEdit: () -> Unit, onTabs: () -> Unit, onMenu: () -> Unit, onShield: () -> Unit, onDownloads: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val views by ctx.app.manager.views.collectAsState()
    val active = views.count { it.status.isActive }
    Surface(color = scheme.surfaceContainer, shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp), shadowElevation = 10.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding()) {
            if (tab.progress < 100 && !tab.isBlank) LinearProgressIndicator(
                progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp).padding(horizontal = 24.dp),
                trackColor = Color.Transparent, drawStopIndicator = {},
            ) else Spacer(Modifier.height(2.dp))
            if (!tab.isBlank) {
                // 地址栏
                Surface(shape = RoundedCornerShape(24.dp), color = scheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp).height(46.dp)) {
                    Row(Modifier.padding(start = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        val off = !s.adBlock || b.store.isWhitelisted(tab.host)
                        Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onShield), contentAlignment = Alignment.Center) {
                            BadgedBox(badge = { if (tab.blocked > 0 && !off) Badge(containerColor = Emerald) { Text(if (tab.blocked > 99) "99+" else "${tab.blocked}", fontSize = 9.sp) } }) {
                                Icon(when { tab.incognito -> Icons.Rounded.VisibilityOff; off -> Icons.Rounded.GppMaybe; else -> Icons.Rounded.Shield }, "广告拦截",
                                    Modifier.size(20.dp), tint = when { tab.incognito -> Violet; off -> scheme.outline; else -> Emerald })
                            }
                        }
                        if (tab.secure) Icon(Icons.Rounded.Lock, null, Modifier.size(14.dp), tint = scheme.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                        Text(if (tab.url.startsWith("data:")) tab.title.ifBlank { "本地页面" } else tab.host?.removePrefix("www.") ?: tab.url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                            modifier = Modifier.weight(1f).clickable(onClick = onEdit).padding(vertical = 12.dp))
                        if (tab.progress < 100) IconButton({ tab.session.stop() }, Modifier.size(38.dp)) { Icon(Icons.Rounded.Close, "停止", Modifier.size(20.dp)) }
                        else IconButton({ tab.session.reload() }, Modifier.size(38.dp)) { Icon(Icons.Rounded.Refresh, "刷新", Modifier.size(20.dp)) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton({ tab.session.goBack() }, enabled = tab.canBack && !tab.isBlank) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "后退") }
                IconButton({ tab.session.goForward() }, enabled = tab.canForward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前进") }
                FilledTonalIconButton({ if (tab.isBlank) b.newTab(incognito = tab.incognito) else b.goHome(tab) }, Modifier.size(width = 56.dp, height = 40.dp)) {
                    Icon(if (tab.isBlank) Icons.Rounded.Add else Icons.Rounded.Home, if (tab.isBlank) "新建标签" else "起始页")
                }
                IconButton(onTabs) {
                    Box(Modifier.size(24.dp).border(2.dp, LocalContentColor.current, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                        Text(if (b.tabs.size > 99) ":)" else "${b.tabs.size}", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                // 常驻「下载」：一点回到云梭下载列表，角标是正在下载的任务数
                IconButton(onDownloads) {
                    BadgedBox(badge = { if (active > 0) Badge(containerColor = scheme.primary, contentColor = scheme.onPrimary) { Text(if (active > 99) "99+" else "$active", fontSize = 9.sp) } }) {
                        Icon(Icons.Rounded.Download, "下载列表")
                    }
                }
                IconButton(onMenu) { Icon(Icons.Rounded.MoreVert, "菜单") }
            }
        }
    }
}

@Composable
private fun FindBar(b: BrowserController) {
    var q by remember { mutableStateOf(b.find?.query.orEmpty()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val f = b.find
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 10.dp, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.weight(1f).height(44.dp)) {
                Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(q, { q = it; b.findInPage(it) }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { b.findInPage(q) }),
                        modifier = Modifier.weight(1f).focusRequester(focus),
                        decorationBox = { inner -> if (q.isEmpty()) Text("页内查找", color = MaterialTheme.colorScheme.onSurfaceVariant); inner() })
                    if (f != null && f.query.isNotEmpty()) Text(if (f.total > 0) "${f.current}/${f.total}" else "无结果", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton({ b.findInPage(q, backwards = true) }) { Icon(Icons.Rounded.KeyboardArrowUp, "上一个") }
            IconButton({ b.findInPage(q) }) { Icon(Icons.Rounded.KeyboardArrowDown, "下一个") }
            IconButton({ b.closeFind() }) { Icon(Icons.Rounded.Close, "关闭") }
        }
    }
}

// ═══════════════════ 搜索 / 输入网址 ═══════════════════

@Composable
private fun SearchOverlay(b: BrowserController, tab: Tab, onClose: () -> Unit, onScan: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val s by ctx.app.settings.state.collectAsState()
    val initial = if (tab.isBlank) "" else tab.url
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun go(text: String) { if (text.isNotBlank()) { b.load(tab, text); fm.clearFocus(); onClose() } }
    val q = value.text.trim()
    val clip = remember { readClipboard(ctx)?.trim()?.takeIf { it.isNotBlank() && it.length < 2000 } }
    Column(Modifier.fillMaxSize().background(scheme.surface).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
            Text(if (tab.incognito) "无痕搜索" else "搜索或输入网址", style = MaterialTheme.typography.titleMedium)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            if (q.isEmpty()) {
                if (clip != null) item { SuggestRow(Icons.Rounded.ContentPaste, "粘贴并前往", clip) { go(clip) } }
                if (!tab.isBlank) item { SuggestRow(Icons.Rounded.ContentCopy, "复制当前链接", tab.url) { copyText(ctx, tab.url); onClose() } }
                item { SuggestRow(Icons.Rounded.QrCodeScanner, "扫描二维码", null, onScan) }
                if (!tab.incognito) items(b.store.history.take(8)) { p -> SuggestRow(Icons.Rounded.History, p.title, p.url) { go(p.url) } }
            } else {
                item { SuggestRow(Icons.Rounded.Search, "搜索「$q」", engineName(s.searchEngine)) { b.load(tab, b.searchUrl(q)); onClose() } }
                b.toUrl(q)?.takeIf { it.startsWith("http") && !it.startsWith(b.searchUrl("")) }?.let { u -> item { SuggestRow(Icons.Rounded.Public, "打开 $u", null) { go(u) } } }
                val marks = b.store.bookmarks.filter { it.title.contains(q, true) || it.url.contains(q, true) }.take(5)
                val hist = if (tab.incognito) emptyList() else b.store.history.filter { (it.title.contains(q, true) || it.url.contains(q, true)) && marks.none { m -> m.url == it.url } }.take(10)
                items(marks) { p -> SuggestRow(Icons.Rounded.Bookmark, p.title, p.url) { go(p.url) } }
                items(hist) { p -> SuggestRow(Icons.Rounded.History, p.title, p.url) { go(p.url) } }
            }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("bing" to "必应", "baidu" to "百度", "google" to "谷歌", "sogou" to "搜狗").forEach { (k, l) ->
                FilterChip(s.searchEngine == k, { updateSettings(ctx) { it.copy(searchEngine = k) } }, label = { Text(l, fontSize = 12.sp) }, shape = CircleShape)
            }
        }
        Surface(shape = RoundedCornerShape(26.dp), color = scheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp).height(52.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (tab.incognito) Icons.Rounded.VisibilityOff else Icons.Rounded.Search, null, tint = if (tab.incognito) Violet else scheme.primary)
                Spacer(Modifier.width(10.dp))
                BasicTextField(value, { value = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go(value.text) }),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    decorationBox = { inner -> if (value.text.isEmpty()) Text("搜索或输入网址", color = scheme.onSurfaceVariant); inner() })
                if (value.text.isNotEmpty()) IconButton({ value = TextFieldValue("") }) { Icon(Icons.Rounded.Cancel, "清空", tint = scheme.onSurfaceVariant) }
                FilledIconButton({ go(value.text) }, enabled = value.text.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前往") }
            }
        }
    }
}

private fun engineName(k: String) = when (k) { "baidu" -> "百度"; "google" -> "谷歌"; "sogou" -> "搜狗"; else -> "必应" }

@Composable
private fun SuggestRow(icon: ImageVector, title: String, sub: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            sub?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
fun PageRow(p: Page, onClick: () -> Unit, onDelete: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 8.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SiteIcon(p.url, p.title, 28.dp, 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            Text(p.url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onDelete != null) IconButton(onDelete) { Icon(Icons.Rounded.Close, "删除", Modifier.size(18.dp)) }
    }
}
