package com.cranecloud.yunsuo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.Http
import com.cranecloud.yunsuo.engine.NewDownload
import com.cranecloud.yunsuo.engine.ProbeResult
import com.cranecloud.yunsuo.engine.TaskRunner
import com.cranecloud.yunsuo.engine.TaskKind
import com.cranecloud.yunsuo.engine.MediaChoice
import com.cranecloud.yunsuo.engine.MediaInfo
import com.cranecloud.yunsuo.engine.MediaParser
import com.cranecloud.yunsuo.bt.TorrentEngine
import com.cranecloud.yunsuo.bt.TorrentMeta
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.rounded.Schedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 测速用的公开大文件（都支持分段）。 */
val SPEED_TEST_FILES = listOf(
    "清华镜像 Ubuntu 3.1GB" to "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-releases/24.04/ubuntu-24.04.3-live-server-amd64.iso",
    "Hetzner 1GB" to "https://ash-speed.hetzner.com/1GB.bin",
)

fun parseHeaders(text: String): Map<String, String> = text.lines().mapNotNull { l ->
    val i = l.indexOf(':')
    if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
}.filter { it.first.isNotBlank() }.toMap()

/** 一次待添加的请求（来自分享 / 外部 App / 剪贴板 / 手动）。 */
data class PendingAdd(
    val urls: List<String> = listOf(""),
    val headers: Map<String, String> = emptyMap(),
    val fileName: String? = null,
    val torrentFile: String? = null,
    val mediaKey: String? = null,
)

private enum class Mode { HTTP, MEDIA, TORRENT }

@Composable
fun AddDownloadSheet(req: PendingAdd, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.app
    val s = app.settings.value
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initialUrls = req.urls.filter { it.isNotBlank() }
    val batch = initialUrls.size > 1

    var url by remember { mutableStateOf(req.torrentFile ?: initialUrls.firstOrNull().orEmpty()) }
    var name by remember { mutableStateOf(req.fileName.orEmpty()) }
    var dir by remember { mutableStateOf(s.downloadDir) }
    var threads by remember { mutableFloatStateOf((s.engine.threadsFor(url) ?: s.engine.threads).toFloat()) }
    var advanced by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf(req.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }) }
    var limitKb by remember { mutableStateOf("") }
    var checksum by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<ProbeResult?>(null) }
    var probing by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }
    // 流媒体
    var mediaInfo by remember { mutableStateOf<MediaInfo?>(null) }
    var variant by remember { mutableStateOf(0) }
    var mediaKey by remember { mutableStateOf(req.mediaKey.orEmpty()) }
    // BT
    var meta by remember { mutableStateOf<TorrentMeta?>(null) }
    var selected by remember { mutableStateOf(setOf<Int>()) }

    val isTorrent = req.torrentFile != null || url.trim().startsWith("magnet:", true)
    val mode = when {
        isTorrent -> Mode.TORRENT
        mediaInfo != null || (!batch && MediaParser.looksLikeMedia(url.trim(), probe?.mime) != null) -> Mode.MEDIA
        else -> Mode.HTTP
    }

    // 输入链接后自动探测（防抖 600ms）
    LaunchedEffect(url, headers) {
        probe = null; probeError = null; mediaInfo = null; meta = null
        if (batch) return@LaunchedEffect
        val u = url.trim()
        if (isTorrent) {
            if (app.settings.value.disableBt) { probeError = "BT 已禁用（左上角抽屉 → 选项 → 禁用 BT）"; return@LaunchedEffect }
            probing = true
            val r = withContext(Dispatchers.IO) { runCatching { TorrentEngine.resolve(u) } }
            probing = false
            r.onSuccess { m -> meta = m; selected = m.files.indices.toSet(); if (name.isBlank()) name = m.name }
                .onFailure { probeError = it.message ?: "无法解析种子" }
            return@LaunchedEffect
        }
        if (!u.matches(Regex("(?i)https?://\\S+"))) return@LaunchedEffect
        delay(600)
        probing = true
        val env = app.manager.env
        val h = parseHeaders(headers)
        val r = withContext(Dispatchers.IO) {
            runCatching {
                if (MediaParser.looksLikeMedia(u) != null) null to MediaParser.inspect(env.client(), u, h, env.settings)
                else {
                    val p = Http.probe(env.client(), u, h, env.settings)
                    // 有的 m3u8 地址没有扩展名，靠 Content-Type 识别
                    if (MediaParser.looksLikeMedia(p.finalUrl, p.mime) != null) p to MediaParser.inspect(env.client(), p.finalUrl, h, env.settings) else p to null
                }
            }
        }
        probing = false
        r.onSuccess { (p, mi) ->
            probe = p
            mediaInfo = mi
            variant = 0
            if (mi != null) {
                if (req.fileName == null) name = Http.nameFromUrl(u).substringBeforeLast('.').let { if (it.isBlank() || it == "index" || it == "playlist" || it == "master") "视频_" + System.currentTimeMillis() / 1000 else it } + ".mp4"
            } else if (p != null && req.fileName == null) name = p.fileName
        }.onFailure { probeError = TaskRunner.describe(it) }
    }

    fun submit(start: Boolean, scheduled: Boolean = false) {
        val h = parseHeaders(headers)
        val limit = (limitKb.toLongOrNull() ?: 0) * 1024
        when {
            mode == Mode.TORRENT -> {
                val m = meta
                app.addDownload(NewDownload(
                    url = url.trim(), fileName = name.ifBlank { m?.name ?: "BT 任务" }, dir = dir.trim(), kind = TaskKind.TORRENT,
                    torrentSource = m?.torrentFile?.absolutePath ?: url.trim(), torrentFiles = m?.files.orEmpty(),
                    torrentSelected = if (m == null || selected.size == m.files.size) null else selected.sorted(),
                    totalSize = m?.files?.filterIndexed { i, _ -> i in selected }?.sumOf { it.size } ?: -1,
                    speedLimit = limit, startNow = start,
                ), scheduled)
            }
            mode == Mode.MEDIA -> {
                val mi = mediaInfo
                val choice = mi?.variants?.getOrNull(variant)?.choice
                    ?: MediaChoice(MediaParser.looksLikeMedia(url.trim(), probe?.mime) ?: "hls", url.trim())
                val key = mediaKey.trim().takeIf { it.isNotEmpty() }
                app.addDownload(NewDownload(
                    url = url.trim(), fileName = name.ifBlank { "视频.mp4" }, dir = dir.trim(), threads = threads.toInt(), headers = h,
                    speedLimit = limit, startNow = start, kind = TaskKind.MEDIA,
                    mediaChoice = choice.copy(keyHex = key ?: choice.keyHex),
                ), scheduled)
            }
            else -> {
                val urls = if (batch) initialUrls else listOf(url.trim())
                urls.filter { it.isNotBlank() }.forEach { u ->
                    val media = MediaParser.looksLikeMedia(u)
                    app.addDownload(
                        NewDownload(
                            url = u, fileName = if (batch) null else name.ifBlank { null }, dir = dir.trim(),
                            threads = if (batch) null else threads.toInt(), headers = h, speedLimit = limit,
                            checksumExpected = checksum.ifBlank { null }, startNow = start,
                            probe = if (batch) null else probe?.takeIf { it.finalUrl.isNotBlank() },
                            kind = if (batch && u.startsWith("magnet:", true)) TaskKind.TORRENT else if (batch && media != null) TaskKind.MEDIA else TaskKind.HTTP,
                            torrentSource = if (u.startsWith("magnet:", true)) u else null,
                        ), scheduled,
                    )
                }
            }
        }
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (batch) "批量添加 ${initialUrls.size} 个链接" else "新建下载", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                when (mode) {
                    Mode.MEDIA -> Pill("流媒体", Pink)
                    Mode.TORRENT -> Pill("BT", Violet)
                    else -> {}
                }
            }

            if (batch) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp).fillMaxWidth()) {
                        initialUrls.take(8).forEach { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                        if (initialUrls.size > 8) Text("…还有 ${initialUrls.size - 8} 个", fontSize = 12.sp)
                    }
                }
            } else {
                if (req.torrentFile == null) OutlinedTextField(
                    url, { url = it }, label = { Text("下载链接 / 磁力链接") }, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp), maxLines = 3,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    trailingIcon = {
                        IconButton({ readClipboard(ctx)?.trim()?.let { c -> url = if (c.startsWith("magnet:", true)) c else extractUrls(c).firstOrNull() ?: url } }) { Icon(Icons.Rounded.ContentPaste, "粘贴") }
                    },
                )
                if (url.isBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Speed, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("测速文件", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SPEED_TEST_FILES.forEach { (label, u) -> AssistChip({ url = u }, label = { Text(label) }) }
                    }
                }
                when (mode) {
                    Mode.TORRENT -> TorrentCard(probing, meta, probeError, selected) { selected = it }
                    Mode.MEDIA -> MediaCard(probing, mediaInfo, probeError, variant) { variant = it }
                    Mode.HTTP -> ProbeCard(probing, probe, probeError)
                }
                OutlinedTextField(name, { name = it }, label = { Text(if (mode == Mode.TORRENT) "任务名" else "文件名") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)
            }

            if (mode != Mode.TORRENT) Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (mode == Mode.MEDIA) "同时下载分片数" else "线程数", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("${threads.toInt()}", fontWeight = FontWeight.Black, fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
                }
                Slider(threads, { threads = it }, valueRange = 1f..32f, steps = 30)
                if (mode == Mode.HTTP && probe != null && probe?.resumable == false) Text("服务器不支持分段，只能单线程下载，也无法断点续传", fontSize = 12.sp, color = Amber)
            }

            OutlinedTextField(dir, { dir = it }, label = { Text("保存到") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true,
                supportingText = if (s.categorize) ({ Text("已开启按类型分文件夹，会存到对应子文件夹") }) else null)

            TextButton({ advanced = !advanced }) {
                Text("高级选项"); Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            AnimatedVisibility(advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (mode != Mode.TORRENT) OutlinedTextField(headers, { headers = it }, label = { Text("请求头（每行 名称: 值）") },
                        placeholder = { Text("Referer: https://…\nCookie: a=b") }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp), minLines = 3)
                    if (mode == Mode.MEDIA) OutlinedTextField(mediaKey, { mediaKey = it.trim() }, label = { Text("AES-128 密钥（可选，十六进制或 base64）") },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)
                    OutlinedTextField(limitKb, { limitKb = it.filter(Char::isDigit) }, label = { Text("限速 KB/s（空 = 不限）") },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (mode == Mode.HTTP) OutlinedTextField(checksum, { checksum = it.trim() }, label = { Text("校验和 MD5 / SHA-1 / SHA-256（可选）") },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)
                }
            }

            val canSubmit = batch || (url.isNotBlank() && (mode != Mode.TORRENT || (meta != null && selected.isNotEmpty())))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                OutlinedButton({ submit(false) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp), enabled = canSubmit) { Text("稍后") }
                Button({ submit(true) }, Modifier.weight(1.6f).height(52.dp), shape = RoundedCornerShape(16.dp),
                    enabled = canSubmit) { Text("开始下载", fontWeight = FontWeight.Bold) }
            }
            TextButton({ submit(false, scheduled = true) }, enabled = canSubmit, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp)) {
                Icon(Icons.Rounded.Schedule, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(if (s.schedule.enabled) "加入计划（${s.schedule.start} 开始）" else "加入计划（到设置里开启定时器）")
            }
        }
    }
}

@Composable
private fun MediaCard(probing: Boolean, info: MediaInfo?, error: String?, selected: Int, onSelect: (Int) -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            when {
                probing -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text("正在读取清单…")
                }
                info != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (info.source == "hls") "M3U8 视频" else "DASH 视频", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (info.duration > 0) Text("时长 ${Fmt.duration(info.duration.toLong())}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("选择清晰度", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        info.variants.forEachIndexed { i, v -> FilterChip(selected == i, { onSelect(i) }, label = { Text(v.label) }) }
                    }
                    if (info.variants.getOrNull(selected)?.choice?.audio != null)
                        Text("音视频分离，下完自动合并成 MP4", fontSize = 12.sp, color = Emerald)
                }
                else -> Text(if (error != null) "读取失败：$error（仍可添加，下载时会重试）" else "流媒体清单", color = if (error != null) Rose else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun TorrentCard(probing: Boolean, meta: TorrentMeta?, error: String?, selected: Set<Int>, onChange: (Set<Int>) -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            when {
                probing -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text("正在获取种子信息…（磁力链接可能要几十秒）")
                }
                meta != null -> {
                    Text(meta.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val total = meta.files.filterIndexed { i, _ -> i in selected }.sumOf { it.size }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${selected.size}/${meta.files.size} 个 · ${Fmt.size(total)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton({ onChange(if (selected.size == meta.files.size) emptySet() else meta.files.indices.toSet()) }) {
                            Text(if (selected.size == meta.files.size) "全不选" else "全选")
                        }
                    }
                    meta.files.withIndex().take(200).forEach { (i, f) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(i in selected, { onChange(if (it) selected + i else selected - i) })
                            Text(f.path.substringAfterLast('/'), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(Fmt.size(f.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (meta.files.size > 200) Text("…共 ${meta.files.size} 个文件（只列出前 200 个）", fontSize = 12.sp)
                }
                else -> Text("解析失败：${error ?: "未知错误"}", color = Rose, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ProbeCard(probing: Boolean, probe: ProbeResult?, error: String?) {
    if (!probing && probe == null && error == null) return
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                probing -> {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp)); Text("正在连接…")
                }
                probe != null -> {
                    FileIcon(probe.fileName, 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(if (probe.live) "直播流 · 大小未知" else Fmt.size(probe.size), fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(when { probe.live -> "直播录制 · 断线续录"; probe.resumable -> "可续传 · 多线程"; else -> "不可续传" }, if (probe.resumable || probe.live) Emerald else Amber)
                            Pill(probe.httpVersion.uppercase(), MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                else -> Text("连接失败：$error（仍可直接添加，下载时会自动重试）", color = Rose, fontSize = 13.sp)
            }
        }
    }
}
