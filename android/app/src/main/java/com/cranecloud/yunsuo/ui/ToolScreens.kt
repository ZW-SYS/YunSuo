package com.cranecloud.yunsuo.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Batch
import com.cranecloud.yunsuo.engine.Grabber
import com.cranecloud.yunsuo.engine.MediaParser
import com.cranecloud.yunsuo.engine.NewDownload
import com.cranecloud.yunsuo.engine.TaskKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun ToolScaffold(title: String, onBack: () -> Unit, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = bottom,
        containerColor = MaterialTheme.colorScheme.background,
        content = content,
    )
}

// ───────────────────────── 批量下载 ─────────────────────────

@Composable
fun BatchScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.app
    var pattern by remember { mutableStateOf(extractUrls(readClipboard(ctx)).firstOrNull() ?: "") }
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf("10") }
    var width by remember { mutableStateOf("") }
    var step by remember { mutableStateOf("1") }
    var dir by remember { mutableStateOf(app.settings.value.downloadDir) }
    val list = remember(pattern, from, to, width, step) {
        runCatching {
            if ('*' in pattern) Batch.expandStar(pattern, from, to, width.toIntOrNull() ?: 0, step.toIntOrNull() ?: 1)
            else Batch.expand(pattern)
        }.getOrDefault(emptyList()).filter { it.isNotBlank() }
    }
    ToolScaffold("批量下载", onBack, bottom = {
        Surface(color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({
                    list.forEach { u -> app.addDownload(NewDownload(u, dir = dir, startNow = false, kind = if (MediaParser.looksLikeMedia(u) != null) TaskKind.MEDIA else TaskKind.HTTP)) }
                    Toast.makeText(ctx, "已添加 ${list.size} 个（暂停）", Toast.LENGTH_SHORT).show(); onBack()
                }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp), enabled = list.size > 1) { Text("稍后") }
                Button({
                    list.forEach { u -> app.addDownload(NewDownload(u, dir = dir, kind = if (MediaParser.looksLikeMedia(u) != null) TaskKind.MEDIA else TaskKind.HTTP)) }
                    Toast.makeText(ctx, "已添加 ${list.size} 个任务", Toast.LENGTH_SHORT).show(); onBack()
                }, Modifier.weight(1.6f).height(52.dp), shape = RoundedCornerShape(16.dp), enabled = list.size > 1) {
                    Text("下载 ${list.size} 个", fontWeight = FontWeight.Bold)
                }
            }
        }
    }) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Card(null) {
                    OutlinedTextField(pattern, { pattern = it.trim() }, label = { Text("地址模板") }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp), maxLines = 3,
                        trailingIcon = { IconButton({ extractUrls(readClipboard(ctx)).firstOrNull()?.let { pattern = it } }) { Icon(Icons.Rounded.ContentPaste, "粘贴") } })
                    Spacer(Modifier.height(6.dp))
                    Text("两种写法：\n• 方括号：pic[001-120].jpg、[a-z]、[0-100:5]（步长）、[mp4,mkv]，可写多个\n• 星号：pic*.jpg，再填下面的起止和位数",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if ('*' in pattern) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallField("从", from, Modifier.weight(1f)) { from = it }
                            SmallField("到", to, Modifier.weight(1f)) { to = it }
                            SmallField("位数", width, Modifier.weight(1f), true) { width = it }
                            SmallField("步长", step, Modifier.weight(1f), true) { step = it }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(dir, { dir = it }, label = { Text("保存到") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), singleLine = true)
                }
            }
            item { Text("预览 · 共 ${list.size} 个" + if (list.size >= Batch.MAX) "（已到上限）" else "", style = MaterialTheme.typography.titleSmall) }
            items(list.take(300)) { u -> Text(u, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, fontFamily = FontFamily.Monospace) }
            if (list.size > 300) item { Text("…", fontSize = 12.sp) }
        }
    }
}

@Composable
private fun SmallField(label: String, v: String, modifier: Modifier, digits: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(v, { onChange(if (digits) it.filter(Char::isDigit) else it.trim()) }, label = { Text(label) }, singleLine = true,
        modifier = modifier, shape = RoundedCornerShape(12.dp),
        keyboardOptions = if (digits) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default)
}

// ───────────────────────── 网站抓取器 ─────────────────────────

private val PRESETS = listOf(
    "图片" to "jpg,jpeg,png,gif,webp,avif",
    "视频" to "mp4,mkv,webm,mov,m3u8,flv,avi",
    "音乐" to "mp3,flac,m4a,aac,ogg,wav",
    "文档" to "pdf,doc,docx,xls,xlsx,ppt,pptx,epub,txt",
    "压缩包" to "zip,rar,7z,gz,tar,xz",
    "安装包" to "apk,apks,xapk,exe,msi,dmg,iso",
)

@Composable
fun GrabberScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.app
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(extractUrls(readClipboard(ctx)).firstOrNull() ?: "") }
    var exts by remember { mutableStateOf(PRESETS[0].second) }
    var depth by remember { mutableFloatStateOf(1f) }
    var sameHost by remember { mutableStateOf(true) }
    var include by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val found = remember { mutableStateListOf<Grabber.Found>() }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var grabber by remember { mutableStateOf<Grabber?>(null) }
    DisposableEffect(Unit) { onDispose { grabber?.cancel() } }

    fun start() {
        found.clear(); picked = emptySet(); running = true; status = "开始…"
        val g = Grabber(app.manager.env.client(), app.manager.env.settings)
        grabber = g
        val opts = Grabber.Options(
            depth = depth.toInt(), sameHost = sameHost,
            extensions = exts.split(',', ' ', '，').map { it.trim().lowercase().removePrefix(".") }.filter { it.isNotEmpty() }.toSet(),
            include = include.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() },
        )
        scope.launch {
            withContext(Dispatchers.IO) {
                g.crawl(url.trim(), opts, { p, f, cur -> status = "已扫描 $p 页 · 找到 $f 个 · $cur" }) { item ->
                    scope.launch { found += item; picked = picked + item.url }
                }
            }
            delay(200)
            running = false
            status = "完成：找到 ${found.size} 个文件"
        }
    }

    ToolScaffold("网站抓取器", onBack, bottom = {
        if (found.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ copyText(ctx, found.filter { it.url in picked }.joinToString("\n") { it.url }, "已复制 ${picked.size} 个链接") },
                    Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Rounded.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("导出") }
                Button({
                    val s = app.settings.value
                    found.filter { it.url in picked }.forEach { f ->
                        app.addDownload(NewDownload(f.url, dir = s.downloadDir, headers = mapOf("Referer" to f.page),
                            kind = if (f.ext == "m3u8") TaskKind.MEDIA else TaskKind.HTTP))
                    }
                    Toast.makeText(ctx, "已添加 ${picked.size} 个任务", Toast.LENGTH_SHORT).show(); onBack()
                }, Modifier.weight(1.6f).height(52.dp), shape = RoundedCornerShape(16.dp), enabled = picked.isNotEmpty()) {
                    Text("下载 ${picked.size} 个", fontWeight = FontWeight.Bold)
                }
            }
        }
    }) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Card(null) {
                    OutlinedTextField(url, { url = it.trim() }, label = { Text("起始网页") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), singleLine = true)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PRESETS.forEach { (label, e) -> FilterChip(exts == e, { exts = e }, label = { Text(label) }) }
                    }
                    OutlinedTextField(exts, { exts = it }, label = { Text("扩展名（逗号分隔，空 = 全部文件）") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), singleLine = true)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(include, { include = it }, label = { Text("链接需包含（正则，可空）") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), singleLine = true)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("爬取层数", Modifier.weight(1f)); Text("${depth.toInt()}", fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(depth, { depth = it }, valueRange = 0f..4f, steps = 3)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("只爬本站网页", Modifier.weight(1f)); Switch(sameHost, { sameHost = it })
                    }
                    Spacer(Modifier.height(8.dp))
                    Button({ if (running) { grabber?.cancel(); running = false } else start() }, Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp), enabled = url.startsWith("http")) { Text(if (running) "停止" else "开始抓取") }
                }
            }
            if (status.isNotEmpty()) item {
                Column {
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(status, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (found.isNotEmpty()) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("结果 ${found.size} 个，已选 ${picked.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton({ picked = if (picked.size == found.size) emptySet() else found.map { it.url }.toSet() }) {
                        Text(if (picked.size == found.size) "全不选" else "全选")
                    }
                }
            }
            items(found, key = { it.url }) { f ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable {
                    picked = if (f.url in picked) picked - f.url else picked + f.url
                }) {
                    Checkbox(f.url in picked, { picked = if (it) picked + f.url else picked - f.url })
                    FileIcon(f.name, 34.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(f.url, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    }
                }
            }
        }
    }
}

// ───────────────────────── 诊断日志 ─────────────────────────

@Composable
fun LogScreen(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var lines by remember { mutableStateOf(ctx.app.manager.logs(id)) }
    LaunchedEffect(id) { while (true) { delay(1000); lines = ctx.app.manager.logs(id) } }
    val name = ctx.app.manager.task(id)?.fileName.orEmpty()
    ToolScaffold("诊断日志", onBack) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    androidx.compose.material3.TextButton({ copyText(ctx, "$name\n" + lines.joinToString("\n"), "日志已复制") }) { Text("复制全部") }
                }
                if (lines.isEmpty()) Text("本次启动后还没有日志（日志只保存在内存里，开始下载后会出现）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(lines) { l -> Text(l, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp) }
        }
    }
}
