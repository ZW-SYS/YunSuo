package com.cranecloud.yunsuo.engine

import kotlinx.serialization.Serializable

@Serializable
enum class TaskStatus { QUEUED, CONNECTING, DOWNLOADING, VERIFYING, PAUSED, COMPLETED, FAILED;
    val isActive get() = this == CONNECTING || this == DOWNLOADING || this == VERIFYING
}

/** 持久化的分块：[start, end) 区间，done = 已落盘的位置（start ≤ done ≤ end）。 */
@Serializable
data class SegmentState(val start: Long, val end: Long, val done: Long)

@Serializable
enum class TaskKind { HTTP, MEDIA, TORRENT }

@Serializable
enum class ProxyType { NONE, HTTP, SOCKS }

@Serializable
data class ProxyConfig(
    val type: ProxyType = ProxyType.NONE,
    val host: String = "",
    val port: Int = 0,
    val user: String = "",
    val password: String = "",
)

/** 引擎全局设置。 */
data class EngineSettings(
    val threads: Int = 32,
    val maxConcurrent: Int = 3,
    /** 1DM 的「高级下载法」：初始切出 threads × partsPerThread 个小块排队。 */
    val advancedMethod: Boolean = true,
    val partsPerThread: Int = 3,
    /** 末尾动态劈块：空闲线程把最慢块的剩余部分对半劈走。 */
    val workStealing: Boolean = true,
    val minSplitBytes: Long = 256 * 1024,
    val globalSpeedLimit: Long = 0,
    val maxRetries: Int = -1,           // -1 = 无限重试
    val retryDelayMs: Long = 2000,
    val connectTimeoutMs: Long = 15_000,
    val stallTimeoutMs: Long = 20_000,
    val forceHttp11: Boolean = true,
    val preallocate: Boolean = true,
    val bufferBytes: Int = 512 * 1024,
    val autoRename: Boolean = true,
    val adaptiveThreads: Boolean = true,
    val userAgent: String = UA_MOBILE,
    val proxy: ProxyConfig = ProxyConfig(),
    val trustAllCerts: Boolean = false,
    /** 每日流量上限（字节），0 = 不限。 */
    val dailyLimitBytes: Long = 0,
    /** 按域名设置线程数，例如 "pan.example.com" to 8。匹配域名本身及其子域名。 */
    val domainThreads: Map<String, Int> = emptyMap(),
    /** m3u8 下完把 TS 转成 MP4（需要平台提供 MediaMuxerHook）。 */
    val mediaToMp4: Boolean = true,
    /** 顺序下载：按添加顺序一个接一个下（同时只下 1 个）。 */
    val sequential: Boolean = false,
    /** 优先下载：新加的任务排到队列最前面。 */
    val newFirst: Boolean = false,
) {
    fun threadsFor(url: String): Int? {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return null
        return domainThreads.entries.firstOrNull { (d, _) -> val k = d.trim().lowercase(); k.isNotEmpty() && (host == k || host.endsWith(".$k")) }?.value
    }

    companion object {
        const val UA_MOBILE = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}

/** 一个下载任务的持久化记录。字段由 TaskRunner 在锁内修改。 */
@Serializable
class DownloadTask(
    val id: String,
    var url: String,
    var originalUrl: String = url,
    var fileName: String,
    var dir: String,
    var totalSize: Long = -1,
    var resumable: Boolean = false,
    var etag: String? = null,
    var lastModified: String? = null,
    var mime: String? = null,
    var status: TaskStatus = TaskStatus.QUEUED,
    var error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    var finishedAt: Long = 0,
    var threads: Int = 32,
    var headers: Map<String, String> = emptyMap(),
    var speedLimit: Long = 0,
    var checksumAlgo: String? = null,
    var checksumExpected: String? = null,
    var checksumActual: String? = null,
    var segments: List<SegmentState> = emptyList(),
    var downloaded: Long = 0,
    var activeMillis: Long = 0,
    var retries: Int = 0,
    var peakSpeed: Long = 0,
    var probed: Boolean = false,
    /** 用户手动指定了文件名，探测时不覆盖 */
    var nameFixed: Boolean = false,
    var kind: TaskKind = TaskKind.HTTP,
    /** 流媒体：用户选的清晰度（构建计划用）与解析出的分片计划 */
    var mediaChoice: MediaChoice? = null,
    var media: MediaPlan? = null,
    /** 每个分片是否完成，'1' / '0'，按全局分片序号 */
    var mediaDone: String = "",
    /** BT：磁力链接或 .torrent 文件路径；选中的文件序号（null = 全部） */
    var torrentSource: String? = null,
    var torrentFiles: List<TorrentFileInfo> = emptyList(),
    var torrentSelected: List<Int>? = null,
    var torrentInfoHash: String? = null,
    /** 直播流录制：断线续录、手动停止才完成 */
    var live: Boolean = false,
    /** 直播 FLV 已写入的最后时间戳（续录时接上） */
    var liveLastTs: Long = -1,
) {
    val tempFileName get() = "$fileName.yunsuo"
}

/** 新建下载的请求。 */
data class NewDownload(
    val url: String,
    val fileName: String? = null,
    val dir: String,
    val threads: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val speedLimit: Long = 0,
    val checksumAlgo: String? = null,
    val checksumExpected: String? = null,
    val startNow: Boolean = true,
    val probe: ProbeResult? = null,
    val kind: TaskKind = TaskKind.HTTP,
    val mediaChoice: MediaChoice? = null,
    val torrentSource: String? = null,
    val torrentFiles: List<TorrentFileInfo> = emptyList(),
    val torrentSelected: List<Int>? = null,
    val totalSize: Long = -1,
)

@Serializable
data class TorrentFileInfo(val path: String, val size: Long)

data class ProbeResult(
    val finalUrl: String,
    val size: Long,
    val resumable: Boolean,
    val fileName: String,
    val mime: String?,
    val etag: String?,
    val lastModified: String?,
    val httpVersion: String,
    /** 看起来是直播流（FLV / TS，长度未知、不能分段） */
    val live: Boolean = false,
)

/** 给界面用的不可变快照。 */
data class SegmentView(val start: Long, val end: Long, val done: Long, val active: Boolean, val speed: Long)

data class TaskView(
    val id: String,
    val fileName: String,
    val url: String,
    val dir: String,
    val status: TaskStatus,
    val total: Long,
    val downloaded: Long,
    val speed: Long,
    val avgSpeed: Long,
    val peakSpeed: Long,
    val connections: Int,
    val threads: Int,
    val allowedThreads: Int,
    val resumable: Boolean,
    val error: String?,
    val createdAt: Long,
    val finishedAt: Long,
    val activeMillis: Long,
    val retries: Int,
    val segments: List<SegmentView>,
    val speedHistory: List<Long>,
    val speedLimit: Long,
    val mime: String?,
    val checksumAlgo: String?,
    val checksumExpected: String?,
    val checksumActual: String?,
    val kind: TaskKind = TaskKind.HTTP,
    /** 流媒体分片数 / BT 分块数，0 表示不适用 */
    val partsTotal: Int = 0,
    val partsDone: Int = 0,
    /** 额外状态一行，例如「做种 3 · 用户 12」 */
    val extra: String? = null,
    val live: Boolean = false,
) {
    val progress: Float get() = if (partsTotal > 0 && total <= 0) (partsDone.toFloat() / partsTotal).coerceIn(0f, 1f) else if (total > 0) (downloaded.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
    val etaSeconds: Long get() = when {
        speed > 0 && total > 0 -> (total - downloaded) / speed
        speed > 0 && partsTotal > 0 && partsDone > 0 -> (downloaded.toDouble() / partsDone * (partsTotal - partsDone) / speed).toLong()
        else -> -1
    }
    val checksumMatch: Boolean? get() =
        if (checksumExpected.isNullOrBlank() || checksumActual == null) null
        else checksumExpected.trim().equals(checksumActual, ignoreCase = true)
}

sealed class EngineEvent {
    data class Completed(val id: String, val fileName: String, val path: String) : EngineEvent()
    data class Failed(val id: String, val fileName: String, val reason: String) : EngineEvent()
    data object AllDone : EngineEvent()
    data class TrafficLimit(val bytes: Long) : EngineEvent()
}
