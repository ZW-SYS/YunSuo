package com.cranecloud.yunsuo.engine

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * 直播流（抖音 / 快手 / 虎牙 / B 站等解析出来的 FLV、TS 直链）：没有长度、不支持 Range，
 * 只能一直往下读。云梭把它当「录制」：断线就重连接着往文件末尾追加，用户点「停止录制」才收尾。
 */
object Live {
    private val LIVE_MIME = setOf("video/x-flv", "video/flv", "flv-application/octet-stream", "video/mp2t", "audio/aac", "audio/x-flv")
    private val LIVE_HOST_HINT = Regex("(^|[.-])(pull|live|stream|flv|hls)[.-]|douyincdn|kwaicdn|huya|douyu|bilivideo|live-", RegexOption.IGNORE_CASE)

    /** 探测结果看起来像直播流：长度未知、不支持分段，且是 FLV / TS 或直播 CDN。 */
    fun looks(url: String, mime: String?, size: Long, resumable: Boolean): Boolean {
        if (size > 0 || resumable) return false
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("").lowercase(Locale.ROOT)
        val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
        val m = mime?.lowercase(Locale.ROOT)
        return path.endsWith(".flv") || m in LIVE_MIME || (path.endsWith(".ts") && LIVE_HOST_HINT.containsMatchIn(host)) ||
            (LIVE_HOST_HINT.containsMatchIn(host) && (m == null || m.startsWith("video/") || m == "application/octet-stream"))
    }
}

/**
 * FLV 续录：每次重连服务器都会从头发一个新的 FLV 头，时间戳也从 0（或别的值）重新开始。
 * 直接拼在一起播放器会卡在接缝处。这里逐个 Tag 解析：去掉重连后的文件头，把时间戳平移接到上一段后面。
 * 不是 FLV（例如 TS）就原样透传。
 */
class FlvRebaser(
    /** 已写入文件里最后一个 Tag 的时间戳（毫秒）；-1 表示文件还是空的 */
    var lastTs: Long,
) {
    private val pending = ByteArrayOutputStream()
    private var mode = 0 // 0 = 还没判断，1 = FLV，2 = 透传
    private var headerLeft = 0
    private var offset = Long.MIN_VALUE
    private var bytesIn = 0L

    /** 新连接开始：下一批数据是新连接的开头。 */
    fun newConnection() {
        pending.reset(); mode = 0; headerLeft = 0; offset = Long.MIN_VALUE; bytesIn = 0
    }

    /** 输入一段网络数据，返回要写进文件的数据（可能为空：在攒不完整的 Tag）。 */
    fun feed(buf: ByteArray, off: Int, len: Int, fileEmpty: Boolean): ByteArray {
        if (mode == 2) return buf.copyOfRange(off, off + len)
        pending.write(buf, off, len)
        bytesIn += len
        var data = pending.toByteArray()
        var p = 0
        val out = ByteArrayOutputStream(data.size + 64)
        if (mode == 0) {
            if (data.size < 13) return ByteArray(0)
            if (data[0] == 'F'.code.toByte() && data[1] == 'L'.code.toByte() && data[2] == 'V'.code.toByte()) {
                mode = 1
                val hdrLen = ((data[5].toInt() and 0xff) shl 24) or ((data[6].toInt() and 0xff) shl 16) or ((data[7].toInt() and 0xff) shl 8) or (data[8].toInt() and 0xff)
                val skip = hdrLen + 4 // 文件头 + PreviousTagSize0
                if (data.size < skip) return ByteArray(0)
                // 文件还空：保留文件头；续录：丢掉新的文件头
                if (fileEmpty) out.write(data, 0, skip)
                p = skip
            } else {
                mode = 2
                pending.reset()
                return data
            }
        }
        // 逐个完整 Tag：11 字节头 + 数据 + 4 字节 PreviousTagSize
        while (data.size - p >= 11) {
            val type = data[p].toInt() and 0x1f
            val size = ((data[p + 1].toInt() and 0xff) shl 16) or ((data[p + 2].toInt() and 0xff) shl 8) or (data[p + 3].toInt() and 0xff)
            val total = 11 + size + 4
            if (type != 8 && type != 9 && type != 18) { // 不认识的字节：放弃解析，后面原样写
                mode = 2
                out.write(data, p, data.size - p)
                p = data.size
                break
            }
            if (data.size - p < total) break
            val ts = (((data[p + 7].toInt() and 0xff).toLong() shl 24) or ((data[p + 4].toInt() and 0xff).toLong() shl 16) or
                ((data[p + 5].toInt() and 0xff).toLong() shl 8) or (data[p + 6].toInt() and 0xff).toLong())
            if (offset == Long.MIN_VALUE && type != 18) {
                // 这次连接的第一个音视频 Tag：接到上一段后面（留 40ms 间隔）
                offset = if (lastTs < 0) 0 else lastTs + 40 - ts
            }
            val off2 = if (offset == Long.MIN_VALUE) 0 else offset
            val nts = (ts + off2).coerceAtLeast(0)
            data[p + 4] = ((nts shr 16) and 0xff).toByte()
            data[p + 5] = ((nts shr 8) and 0xff).toByte()
            data[p + 6] = (nts and 0xff).toByte()
            data[p + 7] = ((nts shr 24) and 0xff).toByte()
            if (type != 18 && nts > lastTs) lastTs = nts
            out.write(data, p, total)
            p += total
        }
        pending.reset()
        if (p < data.size) pending.write(data, p, data.size - p)
        data = out.toByteArray()
        return data
    }
}
