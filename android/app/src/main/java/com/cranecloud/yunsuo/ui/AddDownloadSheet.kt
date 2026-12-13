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

@Composable
fun AddDownloadSheet(initialUrls: List<String>, referer: String?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.app
    val s = app.settings.value
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val batch = initialUrls.size > 1

    var url by remember { mutableStateOf(initialUrls.firstOrNull().orEmpty()) }
    var name by remember { mutableStateOf("") }
    var dir by remember { mutableStateOf(s.downloadDir) }
    var threads by remember { mutableFloatStateOf(s.engine.threads.toFloat()) }
    var advanced by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf(referer?.let { "Referer: $it" } ?: "") }
    var limitKb by remember { mutableStateOf("") }
    var checksum by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<ProbeResult?>(null) }
    var probing by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }

    // 输入链接后自动探测（防抖 600ms）
    LaunchedEffect(url, headers) {
        probe = null; probeError = null
        if (batch || !url.trim().matches(Regex("(?i)https?://\\S+"))) return@LaunchedEffect
        delay(600)
        probing = true
        val r = withContext(Dispatchers.IO) {
            runCatching { Http.probe(app.manager.env.client(), url.trim(), parseHeaders(headers), app.manager.env.settings) }
        }
        probing = false
        r.onSuccess { probe = it; name = it.fileName }.onFailure { probeError = TaskRunner.describe(it) }
    }

    fun submit(start: Boolean) {
        val h = parseHeaders(headers)
        val limit = (limitKb.toLongOrNull() ?: 0) * 1024
        val urls = if (batch) initialUrls else listOf(url.trim())
        urls.filter { it.isNotBlank() }.forEach { u ->
            app.manager.add(
                NewDownload(
                    url = u, fileName = if (batch) null else name.ifBlank { null }, dir = dir.trim(),
                    threads = threads.toInt(), headers = h, speedLimit = limit,
                    checksumExpected = checksum.ifBlank { null }, startNow = start,
                    probe = if (batch) null else probe?.takeIf { it.finalUrl.isNotBlank() },
                )
            )
        }
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (batch) "批量添加 ${initialUrls.size} 个链接" else "新建下载", style = MaterialTheme.typography.titleLarge)

            if (batch) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp).fillMaxWidth()) {
                        initialUrls.take(8).forEach { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                        if (initialUrls.size > 8) Text("…还有 ${initialUrls.size - 8} 个", fontSize = 12.sp)
                    }
                }
            } else {
                OutlinedTextField(
                    url, { url = it }, label = { Text("下载链接") }, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp), maxLines = 3,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    trailingIcon = {
                        IconButton({ extractUrls(readClipboard(ctx)).firstOrNull()?.let { url = it } }) { Icon(Icons.Rounded.ContentPaste, "粘贴") }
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
                ProbeCard(probing, probe, probeError)
                OutlinedTextField(name, { name = it }, label = { Text("文件名") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)
            }

            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("线程数", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("${threads.toInt()}", fontWeight = FontWeight.Black, fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
                }
                Slider(threads, { threads = it }, valueRange = 1f..32f, steps = 30)
                if (probe != null && probe?.resumable == false) Text("服务器不支持分段，只能单线程下载，也无法断点续传", fontSize = 12.sp, color = Amber)
            }

            OutlinedTextField(dir, { dir = it }, label = { Text("保存到") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)

            TextButton({ advanced = !advanced }) {
                Text("高级选项"); Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            AnimatedVisibility(advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(headers, { headers = it }, label = { Text("请求头（每行 名称: 值）") },
                        placeholder = { Text("Referer: https://…\nCookie: a=b") }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp), minLines = 3)
                    OutlinedTextField(limitKb, { limitKb = it.filter(Char::isDigit) }, label = { Text("限速 KB/s（空 = 不限）") },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(checksum, { checksum = it.trim() }, label = { Text("校验和 MD5 / SHA-1 / SHA-256（可选）") },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                OutlinedButton({ submit(false) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("稍后下载") }
                Button({ submit(true) }, Modifier.weight(1.4f).height(52.dp), shape = RoundedCornerShape(16.dp),
                    enabled = batch || url.isNotBlank()) { Text("开始下载", fontWeight = FontWeight.Bold) }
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
                        Text(Fmt.size(probe.size), fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(if (probe.resumable) "可续传 · 多线程" else "不可续传", if (probe.resumable) Emerald else Amber)
                            Pill(probe.httpVersion.uppercase(), MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                else -> Text("连接失败：$error（仍可直接添加，下载时会自动重试）", color = Rose, fontSize = 13.sp)
            }
        }
    }
}
