package com.cranecloud.yunsuo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.ui.AddDownloadSheet
import com.cranecloud.yunsuo.ui.BatchScreen
import com.cranecloud.yunsuo.ui.DetailScreen
import com.cranecloud.yunsuo.ui.GrabberScreen
import com.cranecloud.yunsuo.ui.HomeScreen
import com.cranecloud.yunsuo.ui.LogScreen
import com.cranecloud.yunsuo.ui.PendingAdd
import com.cranecloud.yunsuo.ui.SettingsScreen
import com.cranecloud.yunsuo.ui.YunsuoTheme
import com.cranecloud.yunsuo.ui.BrowserScreen
import com.cranecloud.yunsuo.ui.Category
import com.cranecloud.yunsuo.ui.FilesScreen
import com.cranecloud.yunsuo.browser.BrowserCallbacks
import com.cranecloud.yunsuo.browser.BrowserController
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import com.cranecloud.yunsuo.ui.extractUrls
import com.cranecloud.yunsuo.ui.readClipboard
import kotlinx.coroutines.delay
import java.io.File

sealed class Screen {
    data object Home : Screen()
    data class Detail(val id: String) : Screen()
    data class Settings(val query: String = "", val focusSearch: Boolean = false) : Screen()
    /** 浏览器设置及其子页面：main / adrules / sites / extensions / offline / sniffer */
    data class BrowserPage(val page: String) : Screen()
    data object Faq : Screen()
    data object Storage : Screen()
    data object About : Screen()
    data object Batch : Screen()
    data object Grabber : Screen()
    data class Logs(val id: String) : Screen()
    data object Browser : Screen()
    data class Files(val category: Category) : Screen()
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Home)
    /** 简单的返回栈 */
    private val backStack = ArrayList<Screen>()
    fun go(s: Screen) { if (s == screen) return; if (s == Screen.Home) backStack.clear() else backStack.add(screen); screen = s }
    fun back() { screen = if (backStack.isEmpty()) Screen.Home else backStack.removeAt(backStack.lastIndex) }
    /** 待添加（来自分享 / 外部打开 / 剪贴板 / 其他 App 接管） */
    private var pending by mutableStateOf<PendingAdd?>(null)
    /** 智能下载：剪贴板里发现的新链接 */
    private var clipOffer by mutableStateOf<String?>(null)
    private var wantClipboard = false
    /** 浏览器第一次打开时才创建（WebView 比较重） */
    private var browser: BrowserController? = null
    /** 浏览器下载时正好在刷新某个任务的链接：问一下要不要换上新地址 */
    private var refreshOffer by mutableStateOf<Pair<String, PendingAdd>?>(null)
    private var fileCallback: ((Array<Uri>?) -> Unit)? = null
    private val fileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        val uris: Array<Uri>? = if (r.resultCode != RESULT_OK || d == null) null else {
            val clip = d.clipData
            if (clip != null && clip.itemCount > 0) Array(clip.itemCount) { clip.getItemAt(it).uri } else d.data?.let { arrayOf(it) }
        }
        fileCallback?.invoke(uris); fileCallback = null
    }
    private var permCallback: ((Boolean) -> Unit)? = null
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permCallback?.invoke(r.values.all { it }); permCallback = null
    }
    private var qrCallback: ((String?) -> Unit)? = null
    private val qrLauncher = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        qrCallback?.invoke(r.contents); qrCallback = null
    }

    /** 扫描二维码 */
    fun scanQr(done: (String?) -> Unit) {
        qrCallback = done
        qrLauncher.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt("把二维码放进框里").setBeepEnabled(false).setOrientationLocked(false))
    }

    fun requestPerms(perms: Array<String>, done: (Boolean) -> Unit) {
        val need = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) { done(true); return }
        permCallback?.invoke(false)
        permCallback = done
        permLauncher.launch(need.toTypedArray())
    }

    fun hasBrowser() = browser != null

    fun browser(): BrowserController = browser ?: BrowserController(this, app.browserStore, object : BrowserCallbacks {
        override fun onDownload(url: String, headers: Map<String, String>, fileName: String?) {
            val p = PendingAdd(urls = listOf(url), headers = headers, fileName = fileName)
            val rid = browser?.refreshTaskId
            if (rid != null && !url.startsWith("magnet:")) refreshOffer = rid to p else pending = p
        }
        override fun chooseFile(mimeTypes: Array<String>, multiple: Boolean, done: (Array<Uri>?) -> Unit) {
            fileCallback?.invoke(null)
            fileCallback = done
            val types = mimeTypes.map { it.trim() }.filter { it.contains('/') }.ifEmpty { listOf("*/*") }
            val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if (types.size == 1) types[0] else "*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            if (types.size > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            runCatching { fileLauncher.launch(Intent.createChooser(i, "选择文件")) }.onFailure { fileCallback = null; done(null) }
        }
        override fun requestAndroidPermissions(perms: Array<String>, done: (Boolean) -> Unit) = requestPerms(perms, done)
    }).also { browser = it }

    /** 退出云梭：暂停全部下载、停服务、结束进程 */
    fun exitApp() {
        browser?.let { if (app.settings.value.restoreTabs) it.saveTabs(); it.destroy() }
        browser = null
        app.manager.pauseAll()
        stopService(Intent(this, com.cranecloud.yunsuo.service.DownloadService::class.java))
        finishAndRemoveTask()
        android.os.Handler(mainLooper).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 800)
    }

    /** 详情页「在浏览器里刷新链接」 */
    fun openBrowserForRefresh(taskId: String) {
        val t = app.manager.task(taskId) ?: return
        val b = browser()
        b.refreshTaskId = taskId
        val page = t.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: t.url
        b.newTab(page)
        go(Screen.Browser)
    }

    override fun onDestroy() {
        browser?.destroy(); browser = null
        super.onDestroy()
    }

    override fun onResume() { super.onResume(); app.foreground = true }
    override fun onPause() { super.onPause(); app.foreground = false }
    /** 全屏看视频时按 Home 回桌面：进画中画小窗（参考 FOSS Browser / Brave） */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val b = browser ?: return
        if (app.settings.value.pip && b.wantsPip && !isInPictureInPictureMode) {
            runCatching {
                enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9)).build())
            }
        }
    }

    private var pausedForBg = false

    override fun onStart() {
        super.onStart()
        if (pausedForBg) { pausedForBg = false; browser?.onResume() }
    }

    override fun onStop() {
        super.onStop()
        // 关掉「后台播放」时：离开前台就让网页暂停（画中画不算离开）
        if (!app.settings.value.bgPlay && !isInPictureInPictureMode && browser != null) { browser?.onPause(); pausedForBg = true }
        // 进程可能被系统回收：随时保存标签
        if (app.settings.value.restoreTabs) browser?.saveTabs()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (com.cranecloud.yunsuo.browser.Gecko.ready) runCatching { app.gecko.configurationChanged(newConfig) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestPermissions()
        handleIntent(intent)
        setContent {
            val s by app.settings.state.collectAsState()
            YunsuoTheme(s.theme, s.dynamicColor) { Root() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Android 10+ 只有前台且拿到焦点时才能读剪贴板，所以放这里。 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val clip = readClipboard(this)
        if (wantClipboard) {
            wantClipboard = false
            pending = PendingAdd(urls = extractUrls(clip).ifEmpty { listOf(clip?.trim()?.takeIf { it.startsWith("magnet:", true) } ?: "") })
            return
        }
        if (!app.settings.value.clipboardPrompt || pending != null) return
        val url = clip?.trim()?.let { c -> if (c.startsWith("magnet:", true)) c.substringBefore(' ') else extractUrls(c).firstOrNull() } ?: return
        if (url == app.lastClipPrompt) return
        if (app.manager.views.value.any { it.url == url }) return
        app.lastClipPrompt = url
        clipOffer = url
    }

    private fun handleIntent(i: Intent?) {
        i ?: return
        i.getStringExtra(EXTRA_TASK)?.let { go(Screen.Detail(it)); return }
        if (i.getBooleanExtra(EXTRA_CLIPBOARD, false)) { wantClipboard = true; go(Screen.Home); return }
        if (i.action == ACTION_OPEN_URL) {
            i.getStringExtra("url")?.let { u -> browser().newTab(u); go(Screen.Browser) }
            return
        }
        val data = i.data
        // 种子文件（content:// 或 file://）
        if (i.action == Intent.ACTION_VIEW && data != null && data.scheme in setOf("content", "file")) {
            val mime = i.type ?: contentResolver.getType(data) ?: ""
            if (mime.contains("bittorrent") || data.toString().endsWith(".torrent", true)) {
                copyToCache(data, "open.torrent")?.let { pending = PendingAdd(torrentFile = it.absolutePath); go(Screen.Home) }
                return
            }
        }
        val urls = ArrayList<String>()
        when (i.action) {
            Intent.ACTION_SEND -> {
                val text = i.getStringExtra(Intent.EXTRA_TEXT)
                if (text?.trim()?.startsWith("magnet:", true) == true) urls += text.trim() else urls += extractUrls(text)
            }
            Intent.ACTION_VIEW, ACTION_DOWNLOAD -> {
                val d = i.dataString
                when {
                    d == null -> {}
                    d.startsWith("yunsuo:") -> {
                        // yunsuo://download?url=…&name=…&referer=…  或  yunsuo://<编码后的链接>
                        val u = Uri.parse(d)
                        u.getQueryParameter("url")?.let { urls += it } ?: urls.addAll(extractUrls(java.net.URLDecoder.decode(d.removePrefix("yunsuo://").removePrefix("yunsuo:"), "UTF-8")))
                    }
                    d.startsWith("magnet:", true) -> urls += d
                    else -> urls += d
                }
            }
        }
        // 1DM / ADM 兼容的 extras
        (i.getStringArrayListExtra("url_list") ?: i.getStringArrayListExtra("extra_url_list"))?.let { urls += it }
        i.getStringExtra("url")?.let { if (it !in urls) urls += it }
        if (urls.isEmpty()) return
        val headers = LinkedHashMap<String, String>()
        fun extra(vararg keys: String) = keys.firstNotNullOfOrNull { k -> i.getStringExtra(k)?.takeIf { it.isNotBlank() } }
        extra("extra_referer", "referer", "Referer", Intent.EXTRA_REFERRER)?.let { headers["Referer"] = it }
        val ys = i.dataString?.takeIf { it.startsWith("yunsuo:") }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        ys?.getQueryParameter("referer")?.let { headers["Referer"] = it }
        ys?.getQueryParameter("cookie")?.let { headers["Cookie"] = it }
        extra("extra_cookies", "cookies", "cookie", "Cookie")?.let { headers["Cookie"] = it }
        extra("extra_useragent", "useragent", "user_agent", "User-Agent")?.let { headers["User-Agent"] = it }
        (i.getBundleExtra("headers") ?: i.getBundleExtra("extra_headers") ?: i.getBundleExtra(android.provider.Browser.EXTRA_HEADERS))?.let { b ->
            b.keySet().forEach { k -> b.getString(k)?.let { headers[k] = it } }
        }
        extra("headers_text", "extra_headers_text")?.lines()?.forEach { l -> val p = l.indexOf(':'); if (p > 0) headers[l.substring(0, p).trim()] = l.substring(p + 1).trim() }
        pending = PendingAdd(
            urls = urls.distinct(), headers = headers,
            fileName = extra("extra_filename", "filename", "title", "name") ?: ys?.getQueryParameter("name"),
            mediaKey = extra("m3u8_key_base64", "extra_m3u8_key", "key"),
        )
        if (screen != Screen.Browser) go(Screen.Home)
    }

    private fun copyToCache(uri: Uri, name: String): File? = runCatching {
        val f = File(cacheDir, "${System.currentTimeMillis()}_$name")
        contentResolver.openInputStream(uri)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
        f
    }.getOrNull()

    private fun requestPermissions() {
        val need = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    @Composable
    private fun Root() {
        BackHandler(enabled = screen != Screen.Home && screen != Screen.Browser) { back() }
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    if (targetState != Screen.Home) (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (fadeOut())
                    else fadeIn() togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
                },
                label = "nav",
            ) { sc ->
                when (sc) {
                    Screen.Home -> HomeScreen(
                        onOpen = { go(Screen.Detail(it)) },
                        onAdd = { p -> pending = p },
                        onFiles = { go(Screen.Files(it)) },
                        onNav = { go(it) },
                        onBrowser = { browser(); go(Screen.Browser) },
                        onTabs = { browser().showTabs = true; go(Screen.Browser) },
                        onExit = { exitApp() },
                        onScanQr = { scanQr { r -> r?.let { t -> pending = PendingAdd(urls = extractUrls(t).ifEmpty { listOf(t) }) } } },
                    )
                    Screen.Browser -> BrowserScreen(browser(), onExit = { go(Screen.Home) }, onDownload = { p -> pending = p }, onNav = { go(it) },
                        onScanQr = { done -> scanQr(done) })
                    is Screen.Files -> FilesScreen(sc.category, onBack = { back() }, onDetail = { go(Screen.Detail(it)) })
                    is Screen.Detail -> DetailScreen(sc.id, onBack = { back() }, onLogs = { go(Screen.Logs(sc.id)) },
                        onRefreshInBrowser = { openBrowserForRefresh(sc.id) })
                    is Screen.Logs -> LogScreen(sc.id, onBack = { back() })
                    is Screen.Settings -> SettingsScreen(onBack = { back() }, initialQuery = sc.query, focusSearch = sc.focusSearch, onNav = { go(it) })
                    Screen.Batch -> BatchScreen(onBack = { back() })
                    Screen.Grabber -> GrabberScreen(onBack = { back() })
                    is Screen.BrowserPage -> com.cranecloud.yunsuo.ui.BrowserSettingsScreen(sc.page, onBack = { back() }, onNav = { go(it) },
                        browser = { browser() }, onOpenInBrowser = { u -> browser().newTab(u); go(Screen.Browser) })
                    Screen.Faq -> com.cranecloud.yunsuo.ui.FaqScreen(onBack = { back() })
                    Screen.Storage -> com.cranecloud.yunsuo.ui.StorageScreen(onBack = { back() }, onNav = { go(it) })
                    Screen.About -> com.cranecloud.yunsuo.ui.AboutScreen(onBack = { back() })
                }
            }
            AnimatedVisibility(
                clipOffer != null && pending == null,
                enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) { ClipOffer(clipOffer.orEmpty()) }
        }
        LaunchedEffect(clipOffer) { if (clipOffer != null) { delay(9000); clipOffer = null } }
        pending?.let { p -> AddDownloadSheet(p, onDismiss = { pending = null }) }
        refreshOffer?.let { (id, p) ->
            val name = app.manager.task(id)?.fileName ?: ""
            AlertDialog(
                onDismissRequest = { refreshOffer = null },
                title = { Text("换上新链接？") },
                text = { Text("用刚点的下载地址继续「$name」，从断点接着下（必须是同一个文件）。") },
                confirmButton = {
                    TextButton({
                        app.manager.refreshUrl(id, p.urls.first(), p.headers.ifEmpty { null })
                        app.manager.resume(listOf(id))
                        browser?.refreshTaskId = null; refreshOffer = null
                        go(Screen.Detail(id))
                    }) { Text("续传") }
                },
                dismissButton = { TextButton({ pending = p; refreshOffer = null }) { Text("当新任务下载") } },
            )
        }
    }

    @Composable
    private fun ClipOffer(url: String) {
        Surface(
            shape = RoundedCornerShape(22.dp), tonalElevation = 6.dp, shadowElevation = 8.dp,
            color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
        ) {
            Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ContentPaste, null, tint = MaterialTheme.colorScheme.inversePrimary)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("复制了一个链接", color = MaterialTheme.colorScheme.inverseOnSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(url, color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = .7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton({ pending = PendingAdd(urls = listOf(url)); clipOffer = null }) {
                    Text("下载", color = MaterialTheme.colorScheme.inversePrimary, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    companion object {
        const val EXTRA_TASK = "task_id"
        const val EXTRA_CLIPBOARD = "from_clipboard"
        const val ACTION_DOWNLOAD = "com.cranecloud.yunsuo.DOWNLOAD"
        const val ACTION_OPEN_URL = "com.cranecloud.yunsuo.OPEN_URL"
    }
}
