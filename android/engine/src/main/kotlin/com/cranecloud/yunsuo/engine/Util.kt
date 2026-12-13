package com.cranecloud.yunsuo.engine

import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

/** 令牌桶限速；bytesPerSec ≤ 0 表示不限。允许 1 秒突发。 */
class RateLimiter(@Volatile var bytesPerSec: Long = 0) {
    private var tokens = 0.0
    private var last = System.nanoTime()

    fun acquire(n: Int) {
        val rate = bytesPerSec
        if (rate <= 0) return
        val waitNs: Long
        synchronized(this) {
            val now = System.nanoTime()
            tokens = minOf(rate.toDouble(), tokens + (now - last) / 1e9 * rate)
            last = now
            tokens -= n
            waitNs = if (tokens < 0) (-tokens / rate * 1e9).toLong() else 0
        }
        if (waitNs > 0) Thread.sleep(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
    }
}

/** 预分配文件空间。Android 端会换成 posix_fallocate 实现真正占位。 */
fun interface FileAllocator {
    fun allocate(raf: RandomAccessFile, size: Long)

    companion object {
        val Default = FileAllocator { raf, size -> raf.setLength(size) }
    }
}

object Checksum {
    val ALGOS = listOf("MD5", "SHA-1", "SHA-256")

    fun of(file: File, algo: String, onProgress: (Float) -> Unit = {}): String {
        val md = MessageDigest.getInstance(algo)
        val total = file.length().coerceAtLeast(1)
        var read = 0L
        file.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                read += n
                onProgress(read.toFloat() / total)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 根据长度猜算法：32=MD5 40=SHA-1 64=SHA-256 */
    fun guessAlgo(hex: String): String? = when (hex.trim().length) {
        32 -> "MD5"; 40 -> "SHA-1"; 64 -> "SHA-256"; else -> null
    }
}

/** 任务持久化：每个任务一个 JSON 文件，原子写入。 */
class TaskStore(private val dir: File) {
    companion object { val json = Json { ignoreUnknownKeys = true; encodeDefaults = true } }

    fun saveMeta(name: String, text: String) = runCatching { File(dir, "_$name.meta").writeText(text) }
    fun loadMeta(name: String): String? = runCatching { File(dir, "_$name.meta").takeIf { it.exists() }?.readText() }.getOrNull()

    init { dir.mkdirs() }

    fun loadAll(): List<DownloadTask> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        runCatching { json.decodeFromString(DownloadTask.serializer(), f.readText()) }.getOrNull()
    }.sortedBy { it.createdAt }

    @Synchronized
    fun save(t: DownloadTask) {
        val text = json.encodeToString(DownloadTask.serializer(), t)
        val tmp = File(dir, "${t.id}.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, "${t.id}.json"))) {
            File(dir, "${t.id}.json").writeText(text); tmp.delete()
        }
    }

    @Synchronized
    fun delete(id: String) { File(dir, "$id.json").delete() }
}

object Fmt {
    fun size(b: Long): String {
        if (b < 0) return "未知"
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format(Locale.US, if (v >= 100) "%.0f %s" else if (v >= 10) "%.1f %s" else "%.2f %s", v, units[i])
    }

    fun speed(bps: Long, bits: Boolean = false): String {
        if (!bits) return size(bps) + "/s"
        val b = bps * 8.0
        return when {
            b >= 1e9 -> String.format(Locale.US, "%.2f Gbps", b / 1e9)
            b >= 1e6 -> String.format(Locale.US, "%.1f Mbps", b / 1e6)
            b >= 1e3 -> String.format(Locale.US, "%.0f Kbps", b / 1e3)
            else -> String.format(Locale.US, "%.0f bps", b)
        }
    }

    fun duration(sec: Long): String {
        if (sec < 0) return "--"
        val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return when {
            h > 99 -> "很久"
            h > 0 -> "${h}时${m}分"
            m > 0 -> "${m}分${s}秒"
            else -> "${s}秒"
        }
    }
}
