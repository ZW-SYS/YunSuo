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
) {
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
)

data class ProbeResult(
    val finalUrl: String,
    val size: Long,
    val resumable: Boolean,
    val fileName: String,
    val mime: String?,
    val etag: String?,
    val lastModified: String?,
    val httpVersion: String,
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
) {
    val progress: Float get() = if (total > 0) (downloaded.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
    val etaSeconds: Long get() = if (speed > 0 && total > 0) (total - downloaded) / speed else -1
    val checksumMatch: Boolean? get() =
        if (checksumExpected.isNullOrBlank() || checksumActual == null) null
        else checksumExpected.trim().equals(checksumActual, ignoreCase = true)
}

sealed class EngineEvent {
    data class Completed(val id: String, val fileName: String, val path: String) : EngineEvent()
    data class Failed(val id: String, val fileName: String, val reason: String) : EngineEvent()
}
