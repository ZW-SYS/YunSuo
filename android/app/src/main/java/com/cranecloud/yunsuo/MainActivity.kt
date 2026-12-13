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
import com.cranecloud.yunsuo.ui.extractUrls
import com.cranecloud.yunsuo.ui.readClipboard
import kotlinx.coroutines.delay
import java.io.File

sealed class Screen {
    data object Home : Screen()
    data class Detail(val id: String) : Screen()
    data object Settings : Screen()
    data object Batch : Screen()
    data object Grabber : Screen()
    data class Logs(val id: String) : Screen()
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Home)
    /** 待添加（来自分享 / 外部打开 / 剪贴板 / 其他 App 接管） */
    private var pending by mutableStateOf<PendingAdd?>(null)
    /** 智能下载：剪贴板里发现的新链接 */
    private var clipOffer by mutableStateOf<String?>(null)
    private var wantClipboard = false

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
        i.getStringExtra(EXTRA_TASK)?.let { screen = Screen.Detail(it); return }
        if (i.getBooleanExtra(EXTRA_CLIPBOARD, false)) { wantClipboard = true; screen = Screen.Home; return }
        val data = i.data
        // 种子文件（content:// 或 file://）
        if (i.action == Intent.ACTION_VIEW && data != null && data.scheme in setOf("content", "file")) {
            val mime = i.type ?: contentResolver.getType(data) ?: ""
            if (mime.contains("bittorrent") || data.toString().endsWith(".torrent", true)) {
                copyToCache(data, "open.torrent")?.let { pending = PendingAdd(torrentFile = it.absolutePath); screen = Screen.Home }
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
        screen = Screen.Home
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
        BackHandler(enabled = screen != Screen.Home) {
            screen = (screen as? Screen.Logs)?.let { Screen.Detail(it.id) } ?: Screen.Home
        }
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
                        onOpen = { screen = Screen.Detail(it) },
                        onSettings = { screen = Screen.Settings },
                        onAdd = { p -> pending = p },
                        onBatch = { screen = Screen.Batch },
                        onGrabber = { screen = Screen.Grabber },
                    )
                    is Screen.Detail -> DetailScreen(sc.id, onBack = { screen = Screen.Home }, onLogs = { screen = Screen.Logs(sc.id) })
                    is Screen.Logs -> LogScreen(sc.id, onBack = { screen = Screen.Detail(sc.id) })
                    Screen.Settings -> SettingsScreen(onBack = { screen = Screen.Home })
                    Screen.Batch -> BatchScreen(onBack = { screen = Screen.Home })
                    Screen.Grabber -> GrabberScreen(onBack = { screen = Screen.Home })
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
    }
}
