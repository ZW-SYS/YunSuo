package com.cranecloud.yunsuo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.TaskKind
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Language
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.HorizontalDivider
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.engine.TaskView
import java.io.File

enum class Filter(val label: String) { ALL("全部"), ACTIVE("下载中"), DONE("已完成"), ERROR("出错") }

private fun TaskView.matches(f: Filter) = when (f) {
    Filter.ALL -> true
    Filter.ACTIVE -> status != TaskStatus.COMPLETED && status != TaskStatus.FAILED
    Filter.DONE -> status == TaskStatus.COMPLETED
    Filter.ERROR -> status == TaskStatus.FAILED
}

@Composable
fun HomeScreen(
    onOpen: (String) -> Unit, onAdd: (PendingAdd) -> Unit, onFiles: (Category) -> Unit, onNav: (com.cranecloud.yunsuo.Screen) -> Unit,
    onBrowser: () -> Unit, onTabs: () -> Unit, onExit: () -> Unit, onScanQr: () -> Unit,
) {
    val onSettings = { onNav(com.cranecloud.yunsuo.Screen.Settings()) }
    val ctx = LocalContext.current
    val m = ctx.app.manager
    val views by m.views.collectAsState()
    val settings by ctx.app.settings.state.collectAsState()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Set<String>?>(null) }
    var folderDialog by remember { mutableStateOf(false) }
    var exitConfirm by remember { mutableStateOf(false) }
    val selecting = selected.isNotEmpty()
    val shown = views.filter { it.matches(filter) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val drawer = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun closeThen(f: () -> Unit) { scope.launch { drawer.close() }; f() }
    // 打开种子文件
    val pickTorrent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            val f = File(ctx.cacheDir, "${System.currentTimeMillis()}.torrent")
            ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            onAdd(PendingAdd(torrentFile = f.absolutePath))
        }.onFailure { Toast.makeText(ctx, "读取失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    val exportTasks = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(m.exportUnfinished().toByteArray()) } }
            .onSuccess { Toast.makeText(ctx, "已导出", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }
    val importTasks = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { m.importTasks(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }) }
            .onSuccess { Toast.makeText(ctx, "导入了 $it 个任务", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }

    androidx.activity.compose.BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawer, gesturesEnabled = !selecting,
        drawerContent = {
            HomeDrawer(views, onCategory = { closeThen { onFiles(it) } }, onNav = { s -> closeThen { onNav(s) } }, onBrowser = { closeThen(onBrowser) },
                onExit = { closeThen { if (views.any { it.status.isActive || it.status == TaskStatus.QUEUED }) exitConfirm = true else onExit() } })
        },
    ) {
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text("已选 ${selected.size} 项") },
                    navigationIcon = { IconButton({ selected = emptySet() }) { Icon(Icons.Rounded.Close, "取消") } },
                    actions = {
                        IconButton({ selected = shown.map { it.id }.toSet() }) { Icon(Icons.Rounded.SelectAll, "全选") }
                        IconButton({ m.resume(selected); selected = emptySet() }) { Icon(Icons.Rounded.PlayArrow, "开始") }
                        IconButton({ m.pause(selected); selected = emptySet() }) { Icon(Icons.Rounded.Pause, "暂停") }
                        IconButton({ confirmDelete = selected }) { Icon(Icons.Rounded.Delete, "删除") }
                    },
                )
            } else {
                LargeTopAppBar(
                    title = { Text("云梭", fontWeight = FontWeight.Black) },
                    navigationIcon = { IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Rounded.Menu, "分类与工具") } },
                    actions = {
                        IconButton(onBrowser) { Icon(Icons.Rounded.Language, "浏览器") }
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "更多") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("全部开始") }, { m.startAll(); menu = false }, leadingIcon = { Icon(Icons.Rounded.PlayArrow, null) })
                            DropdownMenuItem({ Text("全部暂停") }, { m.pauseAll(); menu = false }, leadingIcon = { Icon(Icons.Rounded.Pause, null) })
                            DropdownMenuItem({ Text("清除已完成记录") }, {
                                m.remove(views.filter { it.status == TaskStatus.COMPLETED }.map { it.id }, false); menu = false
                            }, leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) })
                            DropdownMenuItem({ Text("从剪贴板导入多个链接") }, {
                                menu = false; onAdd(PendingAdd(urls = extractUrls(readClipboard(ctx)).ifEmpty { listOf("") }))
                            }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                            DropdownMenuItem({ Text("打开种子文件") }, { menu = false; pickTorrent.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) }, leadingIcon = { Icon(Icons.Rounded.Hub, null) })
                            DropdownMenuItem({ Text("扫码下载") }, { menu = false; onScanQr() }, leadingIcon = { Icon(Icons.Rounded.QrCodeScanner, null) })
                            DropdownMenuItem({ Text("管理打开的标签") }, { menu = false; onTabs() }, leadingIcon = { Icon(Icons.Rounded.Tab, null) })
                            HorizontalDivider()
                            DropdownMenuItem({ Text("电池优化") }, {
                                menu = false
                                val pm = ctx.getSystemService(android.os.PowerManager::class.java)
                                val i = if (!pm.isIgnoringBatteryOptimizations(ctx.packageName))
                                    android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${ctx.packageName}"))
                                else android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                runCatching { ctx.startActivity(i) }.onFailure { Toast.makeText(ctx, "打不开系统电池设置", Toast.LENGTH_SHORT).show() }
                            }, leadingIcon = { Icon(Icons.Rounded.BatterySaver, null) })
                            DropdownMenuItem({ Text("数据使用限制") }, { menu = false; onNav(com.cranecloud.yunsuo.Screen.Settings("流量")) }, leadingIcon = { Icon(Icons.Rounded.DataUsage, null) })
                            DropdownMenuItem({ Text("搜索设置") }, { menu = false; onNav(com.cranecloud.yunsuo.Screen.Settings(focusSearch = true)) }, leadingIcon = { Icon(Icons.Rounded.ManageSearch, null) })
                            DropdownMenuItem({ Text("授予文件夹权限") }, { menu = false; folderDialog = true }, leadingIcon = { Icon(Icons.Rounded.FolderShared, null) })
                            DropdownMenuItem({ Text("导出数据") }, { menu = false; exportTasks.launch("云梭任务.json") }, leadingIcon = { Icon(Icons.Rounded.Upload, null) })
                            DropdownMenuItem({ Text("导入数据") }, { menu = false; importTasks.launch(arrayOf("application/json", "*/*")) }, leadingIcon = { Icon(Icons.Rounded.FileOpen, null) })
                            HorizontalDivider()
                            DropdownMenuItem({ Text("设置") }, { menu = false; onSettings() }, leadingIcon = { Icon(Icons.Rounded.Settings, null) })
                            DropdownMenuItem({ Text("关于") }, { menu = false; onNav(com.cranecloud.yunsuo.Screen.About) }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                        }
                    },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.largeTopAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background),
                )
            }
        },
        floatingActionButton = {
            if (!selecting) ExtendedFloatingActionButton(
                onClick = {
                    val c = readClipboard(ctx)?.trim()
                    onAdd(PendingAdd(urls = listOf(if (c?.startsWith("magnet:", true) == true) c else extractUrls(c).firstOrNull() ?: "")))
                },
                icon = { Icon(Icons.Rounded.Add, null) },
                text = { Text("新建下载") },
                shape = RoundedCornerShape(20.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item { SpeedHero(views, settings.speedInBits) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    items(Filter.entries) { f ->
                        val c = views.count { it.matches(f) }
                        FilterChip(filter == f, { filter = f }, label = { Text(if (c > 0) "${f.label} $c" else f.label) }, shape = CircleShape)
                    }
                }
            }
            if (shown.isEmpty()) item { EmptyState(filter) }
            items(shown, key = { it.id }) { v ->
                TaskCard(
                    v, settings.speedInBits, selected = v.id in selected,
                    onClick = {
                        if (selecting) selected = if (v.id in selected) selected - v.id else selected + v.id
                        else onOpen(v.id)
                    },
                    onLongClick = { selected = selected + v.id },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }

    }

    if (folderDialog) FolderPermissionDialog { folderDialog = false }
    if (exitConfirm) AlertDialog(
        onDismissRequest = { exitConfirm = false }, title = { Text("退出云梭？") },
        text = { Text("正在进行的下载会暂停，下次打开再继续。") },
        confirmButton = { TextButton({ exitConfirm = false; onExit() }) { Text("退出") } },
        dismissButton = { TextButton({ exitConfirm = false }) { Text("取消") } },
    )
    confirmDelete?.let { ids -> DeleteDialog(ids.size, onDismiss = { confirmDelete = null }) { files ->
        m.remove(ids, files); selected = emptySet(); confirmDelete = null
    } }
}

@Composable
fun DeleteDialog(count: Int, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除 $count 个任务？") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(10.dp)).combinedClickable { files = !files }) {
                Checkbox(files, { files = it }); Text("同时删除已下载的文件")
            }
        },
        confirmButton = { TextButton({ onConfirm(files) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
private fun SpeedHero(views: List<TaskView>, bits: Boolean) {
    val running = views.filter { it.status.isActive }
    val speed = running.sumOf { it.speed }
    val queued = views.count { it.status == TaskStatus.QUEUED }
    val conns = running.sumOf { it.connections }
    // 合并各任务的速度曲线（右对齐相加）
    val len = running.maxOfOrNull { it.speedHistory.size } ?: 0
    val hist = List(len) { i -> running.sumOf { v -> v.speedHistory.getOrNull(v.speedHistory.size - len + i) ?: 0L } }
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier.background(Brush.linearGradient(listOf(scheme.primaryContainer, scheme.secondaryContainer.copy(alpha = .9f))))
                .padding(20.dp)
        ) {
            Column {
                Text(if (running.isEmpty()) "空闲中" else "总速度", style = MaterialTheme.typography.labelLarge, color = scheme.onPrimaryContainer.copy(alpha = .7f))
                Text(Fmt.speed(speed, bits), style = NumberStyle, color = scheme.onPrimaryContainer)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Stat("下载中", "${running.size}")
                    Stat("排队", "$queued")
                    Stat("连接数", "$conns")
                    Stat("已完成", "${views.count { it.status == TaskStatus.COMPLETED }}")
                }
                if (hist.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    SpeedChart(hist, Modifier.fillMaxWidth().height(56.dp))
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    val c = MaterialTheme.colorScheme.onPrimaryContainer
    Column {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = c)
        Text(label, fontSize = 11.sp, color = c.copy(alpha = .65f))
    }
}

@Composable
private fun EmptyState(f: Filter) {
    Column(Modifier.fillMaxWidth().padding(vertical = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(84.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Download, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(16.dp))
        Text(if (f == Filter.ALL) "还没有下载任务" else "这里空空的", style = MaterialTheme.typography.titleMedium)
        Text("复制一个链接，点「新建下载」试试 32 线程", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
}

@Composable
fun TaskCard(v: TaskView, bits: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val m = ctx.app.manager
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerLowest,
        tonalElevation = 0.dp, shadowElevation = 0.dp,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(Modifier.padding(14.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FileIcon(v.fileName)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(v.fileName, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(statusText(v.status), statusColor(v.status, scheme))
                        Text(sizeLine(v), fontSize = 12.sp, color = scheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                ActionButton(v, onOpen = { openFile(ctx, File(v.dir, v.fileName)) },
                    onPause = { m.pause(listOf(v.id)) }, onResume = { m.resume(listOf(v.id)) })
            }
            if (v.status != TaskStatus.COMPLETED) {
                Spacer(Modifier.height(10.dp))
                GradientProgress(v.progress, v.status, indeterminate = v.total <= 0 && v.partsTotal == 0 && v.status.isActive)
                Spacer(Modifier.height(6.dp))
                Row {
                    val left = when (v.status) {
                        TaskStatus.DOWNLOADING -> "${Fmt.speed(v.speed, bits)} · " + when (v.kind) {
                            TaskKind.MEDIA -> "分片 ${v.partsDone}/${v.partsTotal}"
                            TaskKind.TORRENT -> "${v.connections} 个用户"
                            else -> "${v.connections} 线程"
                        }
                        TaskStatus.FAILED, TaskStatus.CONNECTING -> v.error ?: statusText(v.status)
                        else -> v.error ?: if (v.total > 0 || v.partsTotal > 0) "${(v.progress * 100).toInt()}%" + (v.extra?.let { " · $it" } ?: "") else v.extra ?: ""
                    }
                    Text(left, fontSize = 12.sp, color = if (v.status == TaskStatus.FAILED) Rose else scheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (v.status == TaskStatus.DOWNLOADING) Text(
                        "${(v.progress * 100).toInt()}% · 剩 ${Fmt.duration(v.etaSeconds)}", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun sizeLine(v: TaskView) = when {
    v.status == TaskStatus.COMPLETED -> Fmt.size(v.total) + (if (v.avgSpeed > 0) " · 平均 ${Fmt.size(v.avgSpeed)}/s" else "")
    v.total > 0 -> "${Fmt.size(v.downloaded)} / ${Fmt.size(v.total)}"
    v.kind == TaskKind.MEDIA && v.downloaded > 0 -> "${Fmt.size(v.downloaded)} · ${v.partsDone}/${v.partsTotal} 片"
    v.downloaded > 0 -> Fmt.size(v.downloaded)
    else -> fileKind(v.fileName).label
}

@Composable
private fun ActionButton(v: TaskView, onOpen: () -> Unit, onPause: () -> Unit, onResume: () -> Unit) {
    val colors = IconButtonDefaults.filledTonalIconButtonColors()
    when (v.status) {
        TaskStatus.COMPLETED -> FilledTonalIconButton(onOpen, colors = colors) { Icon(Icons.Rounded.FolderOpen, "打开") }
        TaskStatus.DOWNLOADING, TaskStatus.CONNECTING, TaskStatus.QUEUED -> FilledTonalIconButton(onPause, colors = colors) { Icon(Icons.Rounded.Pause, "暂停") }
        TaskStatus.FAILED -> FilledTonalIconButton(onResume, colors = colors) { Icon(Icons.Rounded.Refresh, "重试") }
        TaskStatus.PAUSED -> FilledTonalIconButton(onResume, colors = colors) { Icon(Icons.Rounded.PlayArrow, "继续") }
        TaskStatus.VERIFYING -> FilledTonalIconButton({}, enabled = false) { Icon(Icons.Rounded.ErrorOutline, null) }
    }
}
