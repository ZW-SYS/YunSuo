package com.cranecloud.yunsuo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Checksum
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.TaskKind
import androidx.compose.material.icons.rounded.BugReport
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.engine.TaskView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DetailScreen(id: String, onBack: () -> Unit, onLogs: () -> Unit, onRefreshInBrowser: () -> Unit = {}) {
    val ctx = LocalContext.current
    val m = ctx.app.manager
    val views by m.views.collectAsState()
    val bits = ctx.app.settings.state.collectAsState().value.speedInBits
    val v = views.firstOrNull { it.id == id }
    var menu by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(false) }
    LaunchedEffect(v == null) { if (v == null) onBack() }
    v ?: return
    val file = File(v.dir, v.fileName)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("任务详情") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                actions = {
                    IconButton({ del = true }) { Icon(Icons.Rounded.Delete, "删除") }
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "更多") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("复制链接") }, { copyText(ctx, v.url); menu = false }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                        if (v.kind != TaskKind.TORRENT) DropdownMenuItem({ Text("刷新链接") }, { refresh = true; menu = false }, leadingIcon = { Icon(Icons.Rounded.Link, null) })
                        if (v.kind == TaskKind.HTTP && v.status != TaskStatus.COMPLETED) DropdownMenuItem({ Text("在浏览器里刷新链接") }, { menu = false; onRefreshInBrowser() },
                            leadingIcon = { Icon(Icons.Rounded.Language, null) })
                        DropdownMenuItem({ Text("诊断日志") }, { menu = false; onLogs() }, leadingIcon = { Icon(Icons.Rounded.BugReport, null) })
                        if (v.status == TaskStatus.COMPLETED) DropdownMenuItem({ Text("分享文件") }, { shareFile(ctx, file); menu = false }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                        DropdownMenuItem({ Text("复制保存路径") }, { copyText(ctx, file.absolutePath); menu = false }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) })
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = { BottomActions(v, file) },
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize(),
        ) {
            item { Header(v, bits) }
            if (v.status != TaskStatus.COMPLETED) item {
                when (v.kind) {
                    TaskKind.HTTP -> ThreadsCard(v)
                    TaskKind.MEDIA -> MediaThreadsCard(v)
                    TaskKind.TORRENT -> Card("BT") { Text(v.extra ?: "BT 任务", fontSize = 13.sp) }
                }
            }
            if (v.speedHistory.size > 1) item {
                Card("速度曲线（近 2 分钟）") { SpeedChart(v.speedHistory, Modifier.fillMaxWidth().height(140.dp)) }
            }
            item { InfoCard(v, bits) }
            item { ChecksumCard(v) }
            if (v.status != TaskStatus.COMPLETED) item { LimitCard(v) }
        }
    }

    if (del) DeleteDialog(1, { del = false }) { files -> m.remove(listOf(id), files); del = false; onBack() }
    if (refresh) RefreshDialog(v, { refresh = false })
}

@Composable
private fun Header(v: TaskView, bits: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Card(null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileIcon(v.fileName, 56.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(v.fileName, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Pill(statusText(v.status), statusColor(v.status, scheme))
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(if (v.total > 0 || v.partsTotal > 0) "${(v.progress * 100).toInt()}%" else Fmt.size(v.downloaded), style = NumberStyle, color = scheme.primary)
            Spacer(Modifier.weight(1f))
            if (v.status == TaskStatus.DOWNLOADING) Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.speed(v.speed, bits), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("剩余 ${Fmt.duration(v.etaSeconds)}", fontSize = 12.sp, color = scheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(8.dp))
        GradientProgress(v.progress, v.status, height = 10.dp, indeterminate = v.total <= 0 && v.partsTotal == 0 && v.status.isActive)
        Spacer(Modifier.height(6.dp))
        Text(if (v.total > 0) "${Fmt.size(v.downloaded)} / ${Fmt.size(v.total)}" else Fmt.size(v.downloaded) + (v.extra?.let { " · $it" } ?: ""), fontSize = 12.sp, color = scheme.onSurfaceVariant)
        v.error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = if (v.status == TaskStatus.FAILED) Rose else Amber, fontSize = 13.sp) }
    }
}

@Composable
private fun ThreadsCard(v: TaskView) {
    val ctx = LocalContext.current
    var threads by remember(v.id) { mutableFloatStateOf(v.threads.toFloat()) }
    val scheme = MaterialTheme.colorScheme
    Card("分块与线程") {
        Text(
            "${v.connections} 条连接在跑 · 共 ${v.segments.size} 块" +
                (if (v.allowedThreads < v.threads && v.status == TaskStatus.DOWNLOADING) " · 服务器限流，已自动降到 ${v.allowedThreads}" else ""),
            fontSize = 12.sp, color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        SegmentMap(v.segments, v.total, Modifier.fillMaxWidth().height(26.dp))
        Spacer(Modifier.height(12.dp))
        if (v.resumable) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("线程数", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text("${threads.toInt()}", fontWeight = FontWeight.Black, fontSize = 20.sp, color = scheme.primary)
            }
            Slider(threads, { threads = it }, valueRange = 1f..32f, steps = 30,
                onValueChangeFinished = { ctx.app.manager.setThreads(v.id, threads.toInt()) })
        } else Text("此服务器不支持分段，单线程下载", fontSize = 12.sp, color = Amber)
        // 每线程进度
        val active = v.segments.filter { it.active }.sortedBy { it.start }
        if (active.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            val maxSpeed = active.maxOf { it.speed }.coerceAtLeast(1)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                active.forEachIndexed { i, s ->
                    val p = ((s.done - s.start).toFloat() / (s.end - s.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                    Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerHigh) {
                        Column(Modifier.width(70.dp).padding(7.dp)) {
                            Text("#${i + 1}", fontSize = 10.sp, color = scheme.onSurfaceVariant)
                            Text(Fmt.size(s.speed) + "/s", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator({ p }, Modifier.fillMaxWidth().height(3.dp),
                                color = if (s.speed * 3 < maxSpeed) Amber else scheme.primary, drawStopIndicator = {})
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaThreadsCard(v: TaskView) {
    val ctx = LocalContext.current
    var threads by remember(v.id) { mutableFloatStateOf(v.threads.toFloat()) }
    val scheme = MaterialTheme.colorScheme
    Card("分片") {
        Text(v.extra ?: "流媒体", fontSize = 12.sp, color = scheme.onSurfaceVariant)
        Text("${v.connections} 个分片正在下载", fontSize = 12.sp, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("同时下载分片数", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("${threads.toInt()}", fontWeight = FontWeight.Black, fontSize = 20.sp, color = scheme.primary)
        }
        Slider(threads, { threads = it }, valueRange = 1f..32f, steps = 30,
            onValueChangeFinished = { ctx.app.manager.setThreads(v.id, threads.toInt()) })
    }
}

@Composable
private fun InfoCard(v: TaskView, bits: Boolean) {
    val ctx = LocalContext.current
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA) }
    Card("属性") {
        InfoRow("大小", Fmt.size(v.total))
        InfoRow("平均速度", if (v.avgSpeed > 0) Fmt.speed(v.avgSpeed, bits) else "--")
        InfoRow("峰值速度", if (v.peakSpeed > 0) Fmt.speed(v.peakSpeed, bits) else "--")
        InfoRow("下载用时", Fmt.duration(v.activeMillis / 1000))
        InfoRow("可续传", when {
            v.kind == TaskKind.TORRENT -> "是（按分片校验续传）"
            v.kind == TaskKind.MEDIA -> "是（按分片续传）"
            v.live -> "是（直播断线自动续录）"
            v.resumable -> "是"
            else -> "否"
        })
        InfoRow("重试次数", "${v.retries}")
        InfoRow("类型", when (v.kind) { TaskKind.MEDIA -> "流媒体（${v.extra?.substringBefore(" ·") ?: "M3U8"}）"; TaskKind.TORRENT -> "BT"; else -> if (v.live) "直播录制（${v.mime ?: "FLV"}）" else v.mime ?: fileKind(v.fileName).label })
        InfoRow("创建", df.format(Date(v.createdAt)))
        if (v.finishedAt > 0) InfoRow("完成", df.format(Date(v.finishedAt)))
        InfoRow("位置", v.dir)
        Spacer(Modifier.height(6.dp))
        Text(v.url, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp))
        TextButton({ copyText(ctx, v.url) }) { Text("复制链接") }
    }
}

@Composable
private fun InfoRow(k: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(k, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.width(84.dp))
        Text(value, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ChecksumCard(v: TaskView) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var algo by remember(v.id) { mutableStateOf(v.checksumAlgo ?: "SHA-256") }
    var progress by remember { mutableStateOf<Float?>(null) }
    var expected by remember(v.id) { mutableStateOf(v.checksumExpected.orEmpty()) }
    Card("校验和") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checksum.ALGOS.forEach { a -> FilterChip(algo == a, { algo = a }, label = { Text(a) }) }
        }
        OutlinedTextField(expected, { expected = it.trim() }, label = { Text("期望值（可粘贴官网给的值）") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            TextButton({ readClipboard(ctx)?.trim()?.let { c -> expected = c; Checksum.guessAlgo(c)?.let { algo = it } } }) { Text("从剪贴板比对") }
            if (v.status == TaskStatus.COMPLETED) FilledTonalButton(
                enabled = progress == null,
                onClick = {
                    ctx.app.manager.setChecksum(v.id, algo, expected)
                    scope.launch {
                        progress = 0f
                        withContext(Dispatchers.IO) { ctx.app.manager.computeChecksum(v.id, algo) { p -> progress = p } }
                        progress = null
                    }
                },
            ) { Text("计算") } else TextButton({ ctx.app.manager.setChecksum(v.id, algo, expected) }) { Text("下完自动校验") }
        }
        progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth()) }
        v.checksumActual?.let { h ->
            Spacer(Modifier.height(6.dp))
            Text("${v.checksumAlgo}：", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(h, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            val match = if (expected.isBlank()) null else expected.equals(h, ignoreCase = true)
            match?.let { Spacer(Modifier.height(4.dp)); Pill(if (it) "✓ 一致，文件完整" else "✗ 不一致，文件可能损坏", if (it) Emerald else Rose) }
            TextButton({ copyText(ctx, h) }) { Text("复制") }
        }
    }
}

@Composable
private fun LimitCard(v: TaskView) {
    val ctx = LocalContext.current
    var kb by remember(v.id) { mutableStateOf(if (v.speedLimit > 0) (v.speedLimit / 1024).toString() else "") }
    Card("本任务限速") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(kb, { kb = it.filter(Char::isDigit) }, label = { Text("KB/s，空 = 不限") }, singleLine = true,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.width(8.dp))
            FilledTonalButton({ ctx.app.manager.setSpeedLimit(v.id, (kb.toLongOrNull() ?: 0) * 1024) }) { Text("应用") }
        }
    }
}

@Composable
private fun BottomActions(v: TaskView, file: File) {
    val ctx = LocalContext.current
    val m = ctx.app.manager
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (v.live && v.status != TaskStatus.COMPLETED) {
                // 直播录制：暂停 / 继续录 + 停止并保存
                val running = v.status == TaskStatus.DOWNLOADING || v.status == TaskStatus.CONNECTING || v.status == TaskStatus.QUEUED
                FilledTonalButton({ if (running) m.pause(listOf(v.id)) else m.resume(listOf(v.id)) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (running) "暂停录制" else "继续录制")
                }
                Button({ m.finishLive(v.id) }, Modifier.weight(1.4f).height(52.dp), shape = RoundedCornerShape(16.dp), enabled = v.downloaded > 0) {
                    Icon(Icons.Rounded.SaveAlt, null); Spacer(Modifier.width(6.dp)); Text("停止并保存")
                }
                return@Row
            }
            when (v.status) {
                TaskStatus.COMPLETED -> {
                    FilledTonalButton({ shareFile(ctx, file) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
                        Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(6.dp)); Text("分享")
                    }
                    Button({ openFile(ctx, file) }, Modifier.weight(1.4f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
                        Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("打开")
                    }
                }
                TaskStatus.DOWNLOADING, TaskStatus.CONNECTING, TaskStatus.QUEUED, TaskStatus.VERIFYING ->
                    Button({ m.pause(listOf(v.id)) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                        Icon(Icons.Rounded.Pause, null); Spacer(Modifier.width(6.dp)); Text("暂停")
                    }
                else -> Button({ m.resume(listOf(v.id)) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (v.status == TaskStatus.FAILED) "重试" else "继续")
                }
            }
        }
    }
}

@Composable
private fun RefreshDialog(v: TaskView, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(extractUrls(readClipboard(ctx)).firstOrNull() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("刷新链接") },
        text = {
            Column {
                Text("链接过期时，换上新地址从断点继续（必须是同一个文件）。", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(url, { url = it }, label = { Text("新链接") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
            }
        },
        confirmButton = {
            TextButton({
                if (url.isNotBlank()) { ctx.app.manager.refreshUrl(v.id, url); ctx.app.manager.resume(listOf(v.id)) }
                onDismiss()
            }) { Text("更新并继续") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
fun Card(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}
