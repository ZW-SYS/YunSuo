package com.cranecloud.yunsuo.ui

import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.BuildConfig
import com.cranecloud.yunsuo.Screen
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
private fun SimpleScaffold(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        },
        containerColor = MaterialTheme.colorScheme.background, content = content,
    )
}

private val FAQ = listOf(
    "为什么云梭下载比别的快？" to "云梭把文件切成远多于线程数的小块排队，线程跑完一块立刻领下一块；快结束时空闲线程会把最慢那块劈开帮忙。默认强制 HTTP/1.1，让 32 个线程各走一条连接。",
    "下载到一半链接过期了怎么办？" to "打开任务详情，选「刷新链接」粘贴新地址，或「在浏览器里刷新链接」：在网页上再点一次下载，云梭会换上新地址从断点继续。",
    "浏览器里的视频怎么下载？" to "打开视频网页并播放一下，右下角会出现「N 个媒体」按钮；也可以在菜单里点「资源嗅探」或「查看页面资源」。m3u8 / DASH 会让你选清晰度，下完自动合成 MP4。云梭不支持 YouTube。",
    "广告拦截用的什么规则？" to "云梭自己的规则体系：内置常见广告与统计域名、成人网站弹窗广告规则组，加上订阅（默认 anti-AD，每周更新）和你的自定义规则。在浏览器菜单「管理广告拦截规则」里调整，也可以按网站关闭。",
    "能装火狐扩展吗？" to "可以。浏览器菜单 → 扩展，粘贴 addons.mozilla.org 的扩展链接或选择本地 .xpi。浏览器内核是 GeckoView 正式版，只能安装有 Mozilla 签名的扩展。",
    "后台下载被系统杀了？" to "主页右上角菜单 → 电池优化，把云梭设为「不优化」；部分手机还要在系统设置里允许自启动和后台运行。",
    "能下载到 SD 卡或其他文件夹吗？" to "主页右上角菜单 → 授予文件夹权限，选择文件夹；Android 11 起写入公共目录（下载以外）还需要「所有文件访问权限」。",
    "电量低时停止下载怎么用？" to "左上角抽屉 → 选项 → 电量低时停止下载，选一个百分比。电量低于它且没充电时会暂停下载，插上电或电量回升 3% 后自动继续。",
    "为什么关不掉 Wi-Fi？" to "Android 10 起系统不允许应用直接开关 Wi-Fi。开了「所有下载完成后关闭 Wi-Fi」后，云梭会弹出系统 Wi-Fi 面板（在后台时发通知），点一下即可关闭。",
    "其他 App 怎么调用云梭下载？" to "网页可以用 yunsuo://download?url=…；App 可以发 com.cranecloud.yunsuo.DOWNLOAD 意图（兼容 1DM 的 extras）；Tasker / adb 可以发 START_ALL、PAUSE_ALL、ADD 广播。",
    "云梭收费吗？有广告吗？" to "完全免费、开源（GPL-3.0），没有广告，也不收集数据。",
)

@Composable
fun FaqScreen(onBack: () -> Unit) {
    SimpleScaffold("常见问题", onBack) { pad ->
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(FAQ) { (q, a) ->
                var open by remember { mutableStateOf(false) }
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { open = !open }) {
                    Column(Modifier.padding(16.dp).animateContentSize()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(q, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                        }
                        if (open) Text(a, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

private fun dirSize(f: File): Long = if (!f.exists()) 0 else if (f.isFile) f.length() else f.listFiles().orEmpty().sumOf { dirSize(it) }

@Composable
fun StorageScreen(onBack: () -> Unit, onNav: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val s by ctx.app.settings.state.collectAsState()
    val views by ctx.app.manager.views.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val info by produceState<List<Pair<String, Long>>?>(null, tick) {
        value = withContext(Dispatchers.IO) {
            listOf(
                "浏览器数据" to dirSize(File(ctx.filesDir.parentFile, "files/mozilla")) + dirSize(File(ctx.filesDir, "browser")) + dirSize(File(ctx.filesDir, "favicons")),
                "缓存" to dirSize(ctx.cacheDir),
                "广告规则" to dirSize(File(ctx.filesDir, "adblock")),
                "BT 种子信息" to dirSize(File(ctx.filesDir, "torrents")),
                "任务记录" to dirSize(File(ctx.filesDir, "tasks")),
            )
        }
    }
    val stat = remember(s.downloadDir, tick) {
        runCatching { var d = File(s.downloadDir); while (!d.exists()) d = d.parentFile ?: break; StatFs(d.path) }.getOrNull()
    }
    val files = downloadedFiles(views)
    SimpleScaffold("存储信息", onBack) { pad ->
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                val total = stat?.totalBytes ?: 0; val free = stat?.availableBytes ?: 0
                Surface(shape = RoundedCornerShape(26.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.secondaryContainer))).padding(20.dp)) {
                        Text("下载位置所在存储", color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .7f), fontSize = 13.sp)
                        Text("剩余 ${Fmt.size(free)}", style = NumberStyle.copy(fontSize = 30.sp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { if (total > 0) 1f - free.toFloat() / total else 0f }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                        Spacer(Modifier.height(6.dp))
                        Text("共 ${Fmt.size(total)} · ${s.downloadDir}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .7f))
                    }
                }
            }
            item {
                Card("已下载文件") {
                    Category.entries.drop(1).forEach { c ->
                        val l = files.filter { it.category() == c }
                        if (l.isNotEmpty()) Row(Modifier.fillMaxWidth().clickable { onNav(Screen.Files(c)) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(c.icon, null, tint = c.color, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(12.dp))
                            Text(c.label, Modifier.weight(1f)); Text("${l.size} 个 · ${Fmt.size(l.sumOf { it.total.coerceAtLeast(0) })}", fontSize = 13.sp)
                        }
                    }
                    if (files.isEmpty()) Text("还没有下载完成的文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Card("云梭占用") {
                    val list = info
                    if (list == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else list.forEach { (k, v) -> Row(Modifier.padding(vertical = 4.dp)) { Text(k, Modifier.weight(1f)); Text(Fmt.size(v), fontSize = 13.sp) } }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton({
                            ctx.cacheDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
                            Toast.makeText(ctx, "已清除缓存", Toast.LENGTH_SHORT).show(); tick++
                        }) { Text("清除缓存") }
                        OutlinedButton({
                            runCatching { ctx.app.gecko.storageController.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL_CACHES) }
                            Toast.makeText(ctx, "已清除浏览器缓存", Toast.LENGTH_SHORT).show(); tick++
                        }) { Text("清除浏览器缓存") }
                    }
                }
            }
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    SimpleScaffold("关于", onBack) { pad ->
        Column(Modifier.padding(top = pad.calculateTopPadding()).fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Box(Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(listOf(Indigo, Cyan))), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Bolt, null, tint = Color.White, modifier = Modifier.size(48.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text("云梭 YunSuo", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text("免费 32 线程 · 动态分块 · 末尾劈块 · M3U8 / DASH / BT\n内置 GeckoView 浏览器：去广告、视频嗅探、火狐扩展", fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Card(null) {
                Row(Modifier.padding(vertical = 4.dp)) { Text("作者", Modifier.weight(1f)); Text("张云安（@ZW-SYS）") }
                Row(Modifier.padding(vertical = 4.dp)) { Text("许可证", Modifier.weight(1f)); Text("GPL-3.0") }
                Row(Modifier.padding(vertical = 4.dp)) { Text("浏览器内核", Modifier.weight(1f)); Text("GeckoView ${org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION}") }
            }
            Spacer(Modifier.height(16.dp))
            FilledTonalButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ZW-SYS/YunSuo"))) } }) {
                Icon(Icons.Rounded.Code, null); Spacer(Modifier.width(6.dp)); Text("GitHub 源码与更新")
            }
        }
    }
}
