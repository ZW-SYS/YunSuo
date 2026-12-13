package com.cranecloud.yunsuo.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.TaskKind
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.engine.TaskView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Category(val label: String, val icon: ImageVector, val color: Color) {
    ALL("全部文件", Icons.Rounded.FolderCopy, Color(0xFF6366F1)),
    VIDEO("视频", Icons.Rounded.Movie, Color(0xFFEC4899)),
    MUSIC("音乐", Icons.Rounded.MusicNote, Color(0xFFF59E0B)),
    IMAGE("图片", Icons.Rounded.Image, Color(0xFF10B981)),
    DOC("文档", Icons.Rounded.Description, Color(0xFF3B82F6)),
    ARCHIVE("压缩包", Icons.Rounded.FolderZip, Color(0xFF8B5CF6)),
    APP("应用", Icons.Rounded.Android, Color(0xFF22C55E)),
    BT("BT", Icons.Rounded.Hub, Color(0xFF06B6D4)),
    OTHER("其他", Icons.Rounded.InsertDriveFile, Color(0xFF64748B)),
}

fun TaskView.category(): Category = if (kind == TaskKind.TORRENT) Category.BT else when (fileKind(fileName).label) {
    "视频" -> Category.VIDEO; "音乐" -> Category.MUSIC; "图片" -> Category.IMAGE; "文档" -> Category.DOC
    "压缩包" -> Category.ARCHIVE; "应用" -> Category.APP; else -> Category.OTHER
}

fun TaskView.file() = File(dir, fileName)

/** 已下完、文件还在的记录 */
fun downloadedFiles(views: List<TaskView>) = views.filter { it.status == TaskStatus.COMPLETED && it.file().exists() }

private enum class Sort(val label: String) { TIME("最近下载"), SIZE("大小"), NAME("名称") }

// ─────────────── 左侧抽屉 ───────────────

@Composable
fun HomeDrawer(views: List<TaskView>, onCategory: (Category) -> Unit, onBrowser: () -> Unit, onBatch: () -> Unit, onGrabber: () -> Unit, onSettings: () -> Unit) {
    val files = remember(views) { downloadedFiles(views) }
    val scheme = MaterialTheme.colorScheme
    ModalDrawerSheet(drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)) {
        LazyColumn(contentPadding = PaddingValues(12.dp)) {
            item {
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                        .background(Brush.linearGradient(listOf(scheme.primaryContainer, scheme.secondaryContainer))).padding(20.dp)
                ) {
                    Column {
                        Text("云梭", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = scheme.onPrimaryContainer)
                        Spacer(Modifier.height(4.dp))
                        Text("已下载 ${files.size} 个文件 · ${Fmt.size(files.sumOf { it.total.coerceAtLeast(0) })}", fontSize = 13.sp,
                            color = scheme.onPrimaryContainer.copy(alpha = .75f))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("文件分类", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp))
            }
            items(Category.entries) { c ->
                val list = if (c == Category.ALL) files else files.filter { it.category() == c }
                if (c == Category.ALL || list.isNotEmpty() || c in setOf(Category.VIDEO, Category.MUSIC, Category.DOC, Category.APP)) NavigationDrawerItem(
                    label = { Text(c.label) },
                    icon = {
                        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.color.copy(alpha = .15f)), contentAlignment = Alignment.Center) {
                            Icon(c.icon, null, tint = c.color, modifier = Modifier.size(18.dp))
                        }
                    },
                    badge = {
                        if (list.isNotEmpty()) Column(horizontalAlignment = Alignment.End) {
                            Text("${list.size}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(Fmt.size(list.sumOf { it.total.coerceAtLeast(0) }), fontSize = 10.sp, color = scheme.onSurfaceVariant)
                        }
                    },
                    selected = false, onClick = { onCategory(c) },
                )
            }
            item {
                HorizontalDivider(Modifier.padding(vertical = 10.dp, horizontal = 16.dp))
                Text("工具", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp))
                NavigationDrawerItem(label = { Text("浏览器") }, icon = { Icon(Icons.Rounded.Language, null) }, selected = false, onClick = onBrowser,
                    badge = { Text("嗅探 · 去广告", fontSize = 11.sp, color = scheme.primary) })
                NavigationDrawerItem(label = { Text("批量下载") }, icon = { Icon(Icons.Rounded.DynamicFeed, null) }, selected = false, onClick = onBatch)
                NavigationDrawerItem(label = { Text("网站抓取器") }, icon = { Icon(Icons.Rounded.TravelExplore, null) }, selected = false, onClick = onGrabber)
                NavigationDrawerItem(label = { Text("设置") }, icon = { Icon(Icons.Rounded.Settings, null) }, selected = false, onClick = onSettings)
            }
        }
    }
}

// ─────────────── 分类文件列表 ───────────────

@Composable
fun FilesScreen(category: Category, onBack: () -> Unit, onDetail: (String) -> Unit) {
    val ctx = LocalContext.current
    val m = ctx.app.manager
    val views by m.views.collectAsState()
    var sort by remember { mutableStateOf(Sort.TIME) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirm by remember { mutableStateOf<Set<String>?>(null) }
    val all = remember(views) { downloadedFiles(views) }
    val list = remember(all, category, sort, query) {
        all.filter { (category == Category.ALL || it.category() == category) && (query.isBlank() || it.fileName.contains(query, true)) }
            .let { l ->
                when (sort) {
                    Sort.TIME -> l.sortedByDescending { it.finishedAt.takeIf { t -> t > 0 } ?: it.createdAt }
                    Sort.SIZE -> l.sortedByDescending { it.total }
                    Sort.NAME -> l.sortedBy { it.fileName.lowercase() }
                }
            }
    }
    val selecting = selected.isNotEmpty()
    androidx.activity.compose.BackHandler(selecting || searching) { if (selecting) selected = emptySet() else { searching = false; query = "" } }

    Scaffold(
        topBar = {
            if (selecting) TopAppBar(
                title = { Text("已选 ${selected.size} 项") },
                navigationIcon = { IconButton({ selected = emptySet() }) { Icon(Icons.Rounded.Close, "取消") } },
                actions = {
                    IconButton({ selected = list.map { it.id }.toSet() }) { Icon(Icons.Rounded.SelectAll, "全选") }
                    IconButton({ shareMany(ctx, list.filter { it.id in selected }.map { it.file() }) }) { Icon(Icons.Rounded.Share, "分享") }
                    IconButton({ confirm = selected }) { Icon(Icons.Rounded.Delete, "删除") }
                },
            ) else TopAppBar(
                title = {
                    if (searching) TextField(query, { query = it }, placeholder = { Text("搜索文件名") }, singleLine = true,
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth())
                    else Text(category.label)
                },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") } },
                actions = {
                    IconButton({ searching = !searching; if (!searching) query = "" }) { Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "搜索") }
                    Box {
                        IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "排序") }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            Sort.entries.forEach { s ->
                                DropdownMenuItem({ Text(s.label) }, { sort = s; sortMenu = false },
                                    trailingIcon = { if (s == sort) Icon(Icons.Rounded.Check, null) })
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text("${list.size} 个文件 · ${Fmt.size(list.sumOf { it.total.coerceAtLeast(0) })}",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            if (list.isEmpty()) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(84.dp).clip(CircleShape).background(category.color.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                        Icon(category.icon, null, Modifier.size(40.dp), tint = category.color)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(if (query.isBlank()) "还没有下载过${if (category == Category.ALL) "文件" else category.label}" else "没找到", style = MaterialTheme.typography.titleMedium)
                }
                return@Column
            }
            fun click(v: TaskView) {
                if (selecting) selected = if (v.id in selected) selected - v.id else selected + v.id
                else if (v.file().isDirectory) onDetail(v.id)
                else openFile(ctx, v.file())
            }
            if (category == Category.IMAGE) {
                LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(list, key = { it.id }) { v ->
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                            .combinedClickable(onClick = { click(v) }, onLongClick = { selected = selected + v.id })) {
                            Thumb(v, Modifier.fillMaxSize(), 110.dp)
                            if (v.id in selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(list, key = { it.id }) { v ->
                        FileRow(v, v.id in selected, onClick = { click(v) }, onLongClick = { selected = selected + v.id },
                            onDetail = { onDetail(v.id) }, onDelete = { confirm = setOf(v.id) }, modifier = Modifier.animateItem())
                    }
                }
            }
        }
    }

    confirm?.let { ids ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("删除 ${ids.size} 个文件？") },
            text = { Text("文件会从手机上删掉，下载记录也一起清除。") },
            confirmButton = { TextButton({ m.remove(ids, true); selected = emptySet(); confirm = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun FileRow(v: TaskView, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onDetail: () -> Unit, onDelete: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(18.dp), color = if (selected) scheme.primaryContainer else scheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(v, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)), 52.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(v.fileName, maxLines = 2, overflow = TextOverflow.MiddleEllipsis, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                val t = v.finishedAt.takeIf { it > 0 } ?: v.createdAt
                Text("${Fmt.size(v.total)} · ${SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(t))}", fontSize = 12.sp, color = scheme.onSurfaceVariant)
            }
            if (v.category() == Category.APP) FilledTonalButton(onClick, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("安装") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "更多") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("打开") }, { menu = false; openFile(ctx, v.file()) }, leadingIcon = { Icon(Icons.Rounded.FileOpen, null) })
                    DropdownMenuItem({ Text("分享") }, { menu = false; shareFile(ctx, v.file()) }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                    DropdownMenuItem({ Text("下载详情") }, { menu = false; onDetail() }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
                    DropdownMenuItem({ Text("复制路径") }, { menu = false; copyText(ctx, v.file().absolutePath) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                    DropdownMenuItem({ Text("删除", color = scheme.error) }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = scheme.error) })
                }
            }
        }
    }
}

private fun shareMany(ctx: Context, files: List<File>) {
    val uris = ArrayList(files.filter { it.isFile }.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) })
    if (uris.isEmpty()) return
    val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ─────────────── 缩略图 ───────────────

private object Thumbs {
    val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    val missing = HashSet<String>()

    fun load(ctx: Context, v: TaskView, px: Int): ImageBitmap? {
        val f = v.file()
        val key = f.absolutePath + ":" + f.lastModified()
        cache.get(key)?.let { return it }
        synchronized(missing) { if (key in missing) return null }
        val bmp = runCatching {
            when (v.category()) {
                Category.IMAGE -> {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.path, o)
                    var s = 1
                    while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
                    BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
                }
                Category.VIDEO -> if (Build.VERSION.SDK_INT >= 29) ThumbnailUtils.createVideoThumbnail(f, Size(px, px), null)
                    else @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(f.path, android.provider.MediaStore.Video.Thumbnails.MINI_KIND)
                Category.MUSIC -> MediaMetadataRetriever().run {
                    try { setDataSource(f.path); embeddedPicture?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 2 }) } }
                    finally { release() }
                }
                Category.APP -> {
                    val pm = ctx.packageManager
                    pm.getPackageArchiveInfo(f.path, 0)?.applicationInfo?.let { ai ->
                        ai.sourceDir = f.path; ai.publicSourceDir = f.path
                        ai.loadIcon(pm).toBitmap(px, px)
                    }
                }
                else -> null
            }
        }.getOrNull()
        if (bmp == null) { synchronized(missing) { missing += key }; return null }
        return bmp.asImageBitmap().also { cache.put(key, it) }
    }
}

@Composable
private fun Thumb(v: TaskView, modifier: Modifier, size: Dp) {
    val ctx = LocalContext.current
    val cat = v.category()
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }.coerceAtMost(320)
    val wants = cat in setOf(Category.IMAGE, Category.VIDEO, Category.MUSIC, Category.APP)
    val img by produceState<ImageBitmap?>(null, v.id, v.fileName) {
        if (wants) value = withContext(Dispatchers.IO) { Thumbs.load(ctx, v, px) }
    }
    Box(modifier.background(cat.color.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
        val b = img
        if (b != null) Image(b, null, contentScale = if (cat == Category.APP) ContentScale.Fit else ContentScale.Crop,
            modifier = if (cat == Category.APP) Modifier.fillMaxSize().padding(6.dp) else Modifier.fillMaxSize())
        else Icon(fileKind(v.fileName).icon.takeIf { cat != Category.BT } ?: Icons.Rounded.Hub, null, tint = cat.color, modifier = Modifier.size(size * 0.45f))
        if (cat == Category.VIDEO && b != null) Box(Modifier.size(22.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}
