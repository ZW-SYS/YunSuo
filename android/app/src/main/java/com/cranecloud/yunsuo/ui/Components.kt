package com.cranecloud.yunsuo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.cranecloud.yunsuo.engine.SegmentView
import com.cranecloud.yunsuo.engine.TaskStatus
import java.io.File

data class FileKind(val label: String, val icon: ImageVector, val color: Color)

fun fileKind(name: String): FileKind {
    return when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "mkv", "webm", "avi", "mov", "flv", "m4v", "ts", "3gp" -> FileKind("视频", Icons.Rounded.Movie, Color(0xFFEC4899))
        "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus" -> FileKind("音乐", Icons.Rounded.AudioFile, Color(0xFFF59E0B))
        "jpg", "jpeg", "png", "gif", "webp", "heic", "avif", "bmp", "svg" -> FileKind("图片", Icons.Rounded.Image, Color(0xFF10B981))
        "zip", "rar", "7z", "gz", "tar", "xz", "bz2", "zst" -> FileKind("压缩包", Icons.Rounded.FolderZip, Color(0xFF8B5CF6))
        "apk", "apks", "xapk", "apkm" -> FileKind("应用", Icons.Rounded.Android, Color(0xFF22C55E))
        "pdf" -> FileKind("文档", Icons.Rounded.PictureAsPdf, Color(0xFFEF4444))
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "md", "csv" -> FileKind("文档", Icons.Rounded.Description, Color(0xFF3B82F6))
        "iso", "img", "dmg", "bin" -> FileKind("镜像", Icons.Rounded.Album, Color(0xFF06B6D4))
        "torrent" -> FileKind("种子", Icons.Rounded.Hub, Color(0xFF0EA5E9))
        "srt", "ass", "ssa", "vtt", "sub", "sbv", "lrc", "idx", "smi", "sup" -> FileKind("字幕", Icons.Rounded.Subtitles, Color(0xFFEAB308))
        else -> FileKind("其他", Icons.Rounded.InsertDriveFile, Color(0xFF64748B))
    }
}

@Composable
fun FileIcon(name: String, size: Dp = 46.dp) {
    val k = fileKind(name)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.32f))
            .background(Brush.linearGradient(listOf(k.color.copy(alpha = 0.22f), k.color.copy(alpha = 0.10f)))),
        contentAlignment = Alignment.Center,
    ) { Icon(k.icon, null, tint = k.color, modifier = Modifier.size(size * 0.52f)) }
}

fun statusColor(s: TaskStatus, scheme: androidx.compose.material3.ColorScheme): Color = when (s) {
    TaskStatus.DOWNLOADING, TaskStatus.CONNECTING -> scheme.primary
    TaskStatus.VERIFYING -> Cyan
    TaskStatus.COMPLETED -> Emerald
    TaskStatus.FAILED -> Rose
    TaskStatus.PAUSED -> Amber
    TaskStatus.QUEUED -> scheme.outline
}

fun statusText(s: TaskStatus) = when (s) {
    TaskStatus.QUEUED -> "排队中"; TaskStatus.CONNECTING -> "连接中"; TaskStatus.DOWNLOADING -> "下载中"
    TaskStatus.VERIFYING -> "校验中"; TaskStatus.PAUSED -> "已暂停"; TaskStatus.COMPLETED -> "已完成"; TaskStatus.FAILED -> "出错"
}

@Composable
fun GradientProgress(progress: Float, status: TaskStatus, modifier: Modifier = Modifier, height: Dp = 8.dp, indeterminate: Boolean = false) {
    val anim by animateFloatAsState(progress, tween(450), label = "p")
    val scheme = MaterialTheme.colorScheme
    val brush = when (status) {
        TaskStatus.COMPLETED -> Brush.horizontalGradient(listOf(Emerald, Color(0xFF34D399)))
        TaskStatus.FAILED -> Brush.horizontalGradient(listOf(Rose, Color(0xFFF87171)))
        TaskStatus.PAUSED, TaskStatus.QUEUED -> Brush.horizontalGradient(listOf(Amber.copy(alpha = .8f), Color(0xFFFCD34D)))
        else -> Brush.horizontalGradient(listOf(scheme.primary, Cyan))
    }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(scheme.surfaceContainerHighest, cornerRadius = r)
        val w = if (indeterminate) size.width * 0.3f else size.width * anim
        if (w > 0) drawRoundRect(brush, size = Size(maxOf(w, size.height), size.height), cornerRadius = r)
    }
}


/** 速度曲线：最近 2 分钟，每秒一个点，渐变填充。 */
@Composable
fun SpeedChart(history: List<Long>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier) {
        val pts = if (history.size < 2) listOf(0L, 0L) else history
        val max = (pts.maxOrNull() ?: 1L).coerceAtLeast(1L) * 1.15f
        val n = 120
        val dx = size.width / (n - 1)
        val startX = size.width - dx * (pts.size - 1)
        // 网格
        for (i in 1..3) {
            val y = size.height * i / 4
            drawLine(scheme.outlineVariant.copy(alpha = .35f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        val line = Path()
        pts.forEachIndexed { i, v ->
            val x = startX + i * dx
            val y = size.height - (v / max) * size.height
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        val fill = Path().apply {
            addPath(line); lineTo(size.width, size.height); lineTo(startX, size.height); close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(scheme.primary.copy(alpha = .35f), Color.Transparent)))
        drawPath(line, Brush.horizontalGradient(listOf(scheme.primary, Cyan)), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        val lx = startX + (pts.size - 1) * dx
        val ly = size.height - (pts.last() / max) * size.height
        drawCircle(Cyan, 4.dp.toPx(), Offset(lx, ly))
        drawCircle(Color.White, 2.dp.toPx(), Offset(lx, ly))
    }
}

/** 分块地图：整条文件，每个分块画出已下部分，正在下载的块高亮。 */
@Composable
fun SegmentMap(segments: List<SegmentView>, total: Long, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier.clip(RoundedCornerShape(8.dp))) {
        drawRect(scheme.surfaceContainerHighest)
        val t = if (total > 0) total.toFloat() else (segments.maxOfOrNull { it.end } ?: 1L).toFloat()
        segments.forEach { s ->
            val x0 = s.start / t * size.width
            val x1 = s.done / t * size.width
            if (x1 > x0) drawRect(
                if (s.active) Brush.horizontalGradient(listOf(scheme.primary, Cyan)) else Brush.horizontalGradient(listOf(scheme.primary.copy(alpha = .55f), scheme.primary.copy(alpha = .55f))),
                topLeft = Offset(x0, 0f), size = Size(maxOf(x1 - x0, 1f), size.height),
            )
            if (s.active) drawRect(Color.White.copy(alpha = .9f), topLeft = Offset(x1 - 1.dp.toPx(), 0f), size = Size(2.dp.toPx(), size.height))
            // 分块边界
            drawRect(scheme.surface.copy(alpha = .6f), topLeft = Offset(x0, 0f), size = Size(1f, size.height))
        }
    }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).background(color.copy(alpha = .14f)).padding(horizontal = 9.dp, vertical = 3.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ───────────── 系统交互 ─────────────

fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "*/*"

fun openFile(ctx: Context, f: File) {
    if (!f.exists()) { Toast.makeText(ctx, "文件不存在", Toast.LENGTH_SHORT).show(); return }
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(f.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(Intent.createChooser(i, "打开方式").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(ctx, "没有能打开这个文件的应用", Toast.LENGTH_SHORT).show() }
}

fun shareFile(ctx: Context, f: File) {
    if (!f.exists()) return
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    val i = Intent(Intent.ACTION_SEND).setType(mimeOf(f.name)).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun copyText(ctx: Context, text: String, toast: String = "已复制") {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", text))
    Toast.makeText(ctx, toast, Toast.LENGTH_SHORT).show()
}

fun readClipboard(ctx: Context): String? = runCatching {
    ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
}.getOrNull()

val URL_REGEX = Regex("(https?|ftp)://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
fun extractUrls(text: String?): List<String> = text?.let { URL_REGEX.findAll(it).map { m -> m.value.trimEnd('.', ',', ')', '。', '，') }.distinct().toList() } ?: emptyList()
