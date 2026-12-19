package com.cranecloud.yunsuo.engine

import okhttp3.Call
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean

/** 引擎共享环境：设置、HTTP 客户端、全局限速、文件预分配。 */
class EngineEnv(
    @Volatile var settings: EngineSettings,
    val allocator: FileAllocator = FileAllocator.Default,
) {
    val clients = HttpClients()
    val globalLimiter = RateLimiter(settings.globalSpeedLimit)
    val logs = TaskLogs()
    @Volatile var muxer: MediaMuxerHook? = null
    fun client() = clients.get(settings)
    fun log(id: String, msg: String) = logs.log(id, msg)
}

/**
 * 一个任务的执行器。核心算法：
 *  1. 高级下载法：文件切成 threads × partsPerThread 个小块排队，线程跑完一块立即领下一块；
 *  2. 队列空了以后 work stealing：空闲线程找「预计最晚完成」的块，把它剩余部分对半劈走；
 *  3. 每个线程独立 TCP 连接（强制 HTTP/1.1），大缓冲 + pwrite 位置写，同一 FileChannel 并发写；
 *  4. 429/503 自动降线程，安静 15 秒后逐个加回；网络错误按设置无限重试，卡死由读超时触发重连。
 *
 * 线程安全：所有分块字段在 [lock] 内修改。Seg.pos 是「已预留」位置，Seg.done 是「已落盘」位置，
 * 劈块只会从 pos 之后劈，所以永远不会和正在写的数据重叠。
 */
class TaskRunner(
    override val task: DownloadTask,
    private val env: EngineEnv,
    private val nameResolver: (DownloadTask, String) -> String,
    private val persist: (DownloadTask) -> Unit,
    private val onFinished: (Runner) -> Unit,
) : Runner {
    private class Seg(val start: Long, var end: Long, var pos: Long, var done: Long) {
        var owner = false
        var removed = false
        var window = 0L
        var speed = 0L
        @Volatile var call: Call? = null
    }

    private class StopSignal : RuntimeException()

    private val lock = Any()
    private val segs = ArrayList<Seg>()
    @Volatile private var stopped = false
    @Volatile private var failReason: String? = null
    private val finished = AtomicBoolean(false)
    private var raf: RandomAccessFile? = null
    private var channel: FileChannel? = null
    private var activeWorkers = 0
    private var allowed = 1
    private var lastThrottleAt = 0L
    private var consecutiveFailures = 0
    private var expiredHits = 0
    private val limiter = RateLimiter(task.speedLimit)
    private var workerSeq = 0
    private var rebaser: FlvRebaser? = null
    @Volatile private var liveGotData = false

    // 测速
    private var lastBytes = -1L
    private var ema = 0.0
    private var tick = 0
    private val history = ArrayDeque<Long>()
    @Volatile var speed = 0L; private set

    val settings get() = env.settings
    val isRunning get() = !finished.get()

    override fun start() {
        stopped = false
        task.status = TaskStatus.CONNECTING
        task.error = null
        Thread({ mainLoop() }, "ys-${task.id.take(6)}-main").start()
    }

    override fun pause() {
        stopped = true
        cancelCalls()
    }

    override fun setSpeedLimit(bps: Long) { task.speedLimit = bps; limiter.bytesPerSec = bps }

    override fun setThreads(n: Int) {
        synchronized(lock) {
            task.threads = n.coerceIn(1, 32)
            if (task.resumable) allowed = task.threads
        }
        spawnWorkers()
    }

    // ───────────────────────── 准备阶段 ─────────────────────────

    private fun mainLoop() {
        var attempt = 0
        while (!stopped) {
            try {
                prepare()
                break
            } catch (e: Exception) {
                if (stopped) break
                val fatal = e is HttpStatusException && e.code in 400..499 && e.code != 408 && e.code != 429
                val msg = describe(e)
                attempt++
                task.retries++
                if (fatal || (settings.maxRetries >= 0 && attempt > settings.maxRetries) || e is SecurityException) {
                    failReason = msg
                    break
                }
                env.log(task.id, "准备失败：$msg（第 $attempt 次）")
                task.error = "$msg，${retryDelay(attempt) / 1000} 秒后重试…"
                sleepQuietly(retryDelay(attempt))
            }
        }
        if (stopped || failReason != null) { finish(); return }
        task.error = null
        task.status = TaskStatus.DOWNLOADING
        synchronized(lock) { allowed = if (task.resumable) task.threads.coerceIn(1, 32) else 1 }
        spawnWorkers()
        synchronized(lock) { if (activeWorkers == 0) Thread { finish() }.start() }
    }

    private fun prepare() {
        val s = settings
        if (!task.probed) {
            val p = Http.probe(env.client(), task.url, task.headers, s)
            task.url = p.finalUrl
            task.totalSize = p.size
            task.resumable = p.resumable
            task.live = p.live
            task.liveLastTs = -1
            task.mime = p.mime
            task.etag = p.etag
            task.lastModified = p.lastModified
            if (!task.nameFixed) task.fileName = nameResolver(task, p.fileName)
            task.probed = true
            env.log(task.id, "探测：${p.httpVersion} 大小 ${Fmt.size(p.size)} 可续传=${p.resumable} 直播=${p.live} 类型=${p.mime} → ${p.finalUrl}")
            task.segments = emptyList()
            task.downloaded = 0
            persist(task)
        }
        if (stopped) return
        val dir = File(task.dir)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建目录：${task.dir}")
        val temp = File(dir, task.tempFileName)
        // 直播录制：断线 / 暂停后接着往文件末尾追加，不从头来
        val fresh = task.segments.isEmpty() || !temp.exists() || (!task.resumable && !task.live)
        synchronized(lock) {
            segs.clear()
            if (fresh) {
                task.downloaded = 0
                buildSegments()
            } else if (task.live) {
                // 以文件实际长度为准（上次可能写到一半被杀）
                val len = temp.length()
                segs += Seg(0, Long.MAX_VALUE, len, len)
                task.downloaded = len
            } else {
                task.segments.forEach { segs += Seg(it.start, it.end, it.done, it.done) }
                task.downloaded = segs.sumOf { it.done - it.start }
            }
        }
        env.log(task.id, if (fresh) "新开始：切成 ${segs.size} 块，线程 ${task.threads}" else "续传：剩余 ${segs.count { it.done < it.end }} 块，已下 ${Fmt.size(task.downloaded)}")
        if (fresh && temp.exists()) temp.delete()
        val r = RandomAccessFile(temp, "rw")
        raf = r
        channel = r.channel
        if (fresh && s.preallocate && task.totalSize > 0) {
            try { env.allocator.allocate(r, task.totalSize) }
            catch (e: IOException) { throw SecurityException("存储空间不足（需要 ${Fmt.size(task.totalSize)}）") }
        }
    }

    private fun buildSegments() {
        val s = settings
        val total = task.totalSize
        if (task.resumable && total > 0) {
            val threads = task.threads.coerceIn(1, 32)
            val n = if (s.advancedMethod) threads * s.partsPerThread.coerceAtLeast(1) else threads
            val part = maxOf((total + n - 1) / n, s.minSplitBytes)
            var p = 0L
            while (p < total) {
                val e = minOf(total, p + part)
                segs += Seg(p, e, p, p)
                p = e
            }
        } else {
            segs += Seg(0, if (total > 0) total else Long.MAX_VALUE, 0, 0)
        }
    }

    // ───────────────────────── 工作线程 ─────────────────────────

    private fun spawnWorkers() {
        if (stopped || finished.get()) return
        synchronized(lock) {
            if (task.status != TaskStatus.DOWNLOADING) return
            while (activeWorkers < allowed && hasWork()) {
                activeWorkers++
                val id = ++workerSeq
                Thread({ workerLoop() }, "ys-${task.id.take(6)}-w$id").apply { priority = Thread.NORM_PRIORITY + 1 }.start()
            }
        }
    }

    /** 调用方持有 lock */
    private fun hasWork(): Boolean {
        if (segs.any { !it.owner && !it.removed && it.done < it.end }) return true
        if (!task.resumable || !settings.workStealing) return false
        val min = settings.minSplitBytes * 2
        return segs.any { it.owner && it.end - it.pos >= min }
    }

    /** 调用方持有 lock：先领排队块，没有就劈最慢的块。 */
    private fun acquire(): Seg? {
        segs.filter { !it.owner && !it.removed && it.done < it.end }.minByOrNull { it.start }?.let {
            it.owner = true; it.pos = it.done; return it
        }
        if (!task.resumable || !settings.workStealing) return null
        val min = settings.minSplitBytes * 2
        val victim = segs.filter { it.owner && it.end - it.pos >= min }
            .maxByOrNull { (it.end - it.pos).toDouble() / maxOf(it.speed, 16 * 1024L) } ?: return null
        val remaining = victim.end - victim.pos
        var mid = victim.pos + remaining / 2
        mid = (mid + 4095) / 4096 * 4096 // 对齐 4K，写盘更友好
        if (mid <= victim.pos || mid >= victim.end) return null
        val ns = Seg(mid, victim.end, mid, mid).apply { owner = true }
        env.log(task.id, "劈块：${victim.start} 的剩余 ${Fmt.size(remaining)} 对半分给空闲线程")
        victim.end = mid
        segs += ns
        segs.sortBy { it.start }
        return ns
    }

    private fun workerLoop() {
        val buf = ByteArray(settings.bufferBytes.coerceIn(64 * 1024, 4 shl 20))
        var myFailures = 0
        try {
            while (!stopped) {
                val seg = synchronized(lock) {
                    if (activeWorkers > allowed) null else acquire()
                } ?: break
                try {
                    download(seg, buf)
                    myFailures = 0
                    synchronized(lock) { consecutiveFailures = 0; seg.owner = false; seg.call = null }
                } catch (e: StopSignal) {
                    release(seg); break
                } catch (e: Exception) {
                    release(seg)
                    if (stopped) break
                    env.log(task.id, "分块 ${seg.start}-${seg.end} 出错：${describe(e)}")
                    if (e is RangeIgnoredException) { env.log(task.id, "服务器忽略 Range，改为单线程"); convertToSingle(); continue }
                    if (e is SecurityException) { fail(e.message ?: "写入失败"); break }
                    if (e is ThrottledException && settings.adaptiveThreads) {
                        val exit = synchronized(lock) {
                            lastThrottleAt = System.currentTimeMillis()
                            if (activeWorkers > 1) { allowed = maxOf(1, minOf(allowed, activeWorkers) - 1); true } else false
                        }
                        env.log(task.id, "服务器限流 (${e.code})，线程降到 $allowed")
                        if (exit) break
                    }
                    myFailures++
                    val count = synchronized(lock) { task.retries++; ++consecutiveFailures }
                    if (e is HttpStatusException && (e.code == 403 || e.code == 410 || e.code == 404)) {
                        val hits = synchronized(lock) { ++expiredHits }
                        if (task.live && hits >= 4) {
                            env.log(task.id, "直播已结束或链接过期（HTTP ${e.code}），保存已录内容")
                            if (synchronized(lock) { task.downloaded } > 0) { finalizeLive(); break }
                            fail("直播链接已失效（HTTP ${e.code}），重新解析一个新链接再录"); break
                        }
                        if (hits >= 6) { fail("链接可能已过期（HTTP ${e.code}），请刷新链接后继续"); break }
                    }
                    val limit = settings.maxRetries
                    if (limit >= 0 && count > limit * maxOf(1, activeWorkers)) { fail(describe(e)); break }
                    sleepQuietly(retryDelay(myFailures))
                }
            }
        } finally {
            val last = synchronized(lock) { --activeWorkers == 0 }
            if (last) finish()
        }
    }

    private fun release(seg: Seg) = synchronized(lock) {
        seg.owner = false
        seg.pos = seg.done
        seg.call = null
        if (!task.resumable && !task.live && seg.done > 0) {
            // 不支持续传：只能从头再来
            task.downloaded -= seg.done; seg.done = 0; seg.pos = 0
        }
    }

    private fun convertToSingle() = synchronized(lock) {
        task.resumable = false
        segs.forEach { it.removed = true; it.call?.cancel() }
        segs.clear()
        segs += Seg(0, if (task.totalSize > 0) task.totalSize else Long.MAX_VALUE, 0, 0)
        task.downloaded = 0
        allowed = 1
    }

    private fun download(seg: Seg, buf: ByteArray) {
        val s = settings
        val ch = channel ?: throw IOException("文件未打开")
        val (from, to) = synchronized(lock) { seg.done to seg.end }
        if (from >= to) return
        val rb = Http.request(task.url, task.headers, s)
        val reb = if (task.live) (rebaser ?: FlvRebaser(task.liveLastTs).also { rebaser = it }).apply { newConnection() } else null
        if (reb != null) env.log(task.id, if (from > 0) "直播续录：从 ${Fmt.size(from)} 处接着录" else "直播开始录制")
        if (task.resumable) {
            rb.header("Range", "bytes=$from-${to - 1}")
            task.etag?.let { if (!it.startsWith("W/")) rb.header("If-Range", it) }
        }
        val call = env.client().newCall(rb.get().build())
        seg.call = call
        if (stopped || seg.removed) throw StopSignal()
        call.execute().use { resp ->
            when {
                resp.code == 429 || resp.code == 503 -> throw ThrottledException(resp.code)
                resp.code == 416 -> throw HttpStatusException(416, "请求范围无效 (416)")
                !resp.isSuccessful -> throw HttpStatusException(resp.code, "HTTP ${resp.code}")
            }
            if (task.resumable) {
                if (resp.code != 206) {
                    if (from == 0L && segs.size == 1) Unit else throw RangeIgnoredException()
                } else {
                    val st = Http.parseContentRangeStart(resp.header("Content-Range"))
                    if (st != from) throw RangeIgnoredException()
                    val tot = Http.parseContentRangeTotal(resp.header("Content-Range"))
                    if (tot > 0 && task.totalSize > 0 && tot != task.totalSize) {
                        throw SecurityException("服务器上的文件已变化（大小不同），请重新下载")
                    }
                }
            }
            synchronized(lock) { expiredHits = 0 }
            val src = resp.body!!.source()
            val global = env.globalLimiter
            while (true) {
                if (stopped || seg.removed) throw StopSignal()
                val want = synchronized(lock) { seg.end - seg.pos }
                if (want <= 0) break
                // 尽量把缓冲读满再写，减少小写入
                var n = 0
                var eof = false
                val cap = minOf(buf.size.toLong(), want).toInt()
                while (n < cap) {
                    val chunk = minOf(cap - n, 64 * 1024)
                    global.acquire(chunk); limiter.acquire(chunk)
                    val r = src.read(buf, n, chunk)
                    if (r < 0) { eof = true; break }
                    n += r
                    if (stopped || seg.removed) break
                }
                if (n > 0 && reb != null) {
                    // 直播：FLV 去重复文件头、时间戳接续，然后顺序追加
                    val out = reb.feed(buf, 0, n, synchronized(lock) { seg.done } == 0L)
                    if (out.isNotEmpty()) {
                        val off = synchronized(lock) { seg.pos }
                        val bb = ByteBuffer.wrap(out)
                        var p = off
                        try { while (bb.hasRemaining()) p += ch.write(bb, p) }
                        catch (e: IOException) { throw SecurityException("写入文件失败：${e.message}") }
                        synchronized(lock) {
                            seg.pos += out.size; seg.done += out.size; seg.window += n
                            task.downloaded += out.size
                            task.liveLastTs = reb.lastTs
                            liveGotData = true
                        }
                    }
                    if (eof) throw IOException("直播流断开，正在重连")
                    continue
                }
                if (n > 0) {
                    val (allowedBytes, off) = synchronized(lock) {
                        val a = minOf(n.toLong(), seg.end - seg.pos).toInt()
                        val o = seg.pos
                        seg.pos += a
                        a to o
                    }
                    if (allowedBytes > 0) {
                        val bb = ByteBuffer.wrap(buf, 0, allowedBytes)
                        var p = off
                        try {
                            while (bb.hasRemaining()) p += ch.write(bb, p)
                        } catch (e: IOException) {
                            throw SecurityException("写入文件失败：${e.message}")
                        }
                        synchronized(lock) {
                            seg.done += allowedBytes
                            seg.window += allowedBytes
                            task.downloaded += allowedBytes
                        }
                    }
                    if (allowedBytes < n) break // 这块后半段被别的线程劈走了
                }
                if (eof && task.live) throw IOException("直播流断开，正在重连")
                if (eof) {
                    synchronized(lock) {
                        if (seg.end == Long.MAX_VALUE) { seg.end = seg.done; task.totalSize = seg.done }
                    }
                    if (synchronized(lock) { seg.done < seg.end }) throw IOException("连接提前断开")
                    break
                }
            }
        }
    }

    // ───────────────────────── 收尾 ─────────────────────────

    /** 直播：停止录制，把已录部分当作完整文件保存。 */
    fun finalizeLive() {
        if (synchronized(lock) { task.downloaded } <= 0L) { fail("还没录到内容"); return }
        synchronized(lock) {
            segs.filter { !it.removed }.forEach { it.end = it.done }
            task.totalSize = task.downloaded
        }
        env.log(task.id, "停止录制：共 ${Fmt.size(task.downloaded)}")
        stopped = true
        cancelCalls()
        // 正在准备 / 没有工作线程时自己收尾
        if (synchronized(lock) { activeWorkers == 0 }) Thread { finish() }.start()
    }

    private fun fail(reason: String) {
        if (failReason == null) failReason = reason
        stopped = true
        cancelCalls()
    }

    private fun cancelCalls() = synchronized(lock) { segs.forEach { it.call?.cancel() } }

    private fun finish() {
        val allDone = synchronized(lock) { segs.isNotEmpty() && segs.filter { !it.removed }.all { it.done >= it.end } }
        if (!stopped && failReason == null && !allDone) {
            // 没有线程但还没下完（比如全部线程刚好同时退出），重新拉起
            synchronized(lock) { if (allowed < 1) allowed = 1 }
            spawnWorkers()
            if (synchronized(lock) { activeWorkers > 0 }) return
            failReason = "下载未完成但没有可下载的分块"
        }
        if (!finished.compareAndSet(false, true)) return
        snapshotSegments()
        closeFile()
        env.log(task.id, "结束：" + (failReason ?: if (allDone) "下载完成" else "已暂停"))
        when {
            failReason != null -> { task.status = TaskStatus.FAILED; task.error = failReason }
            allDone -> complete()
            else -> { task.status = TaskStatus.PAUSED }
        }
        speed = 0
        persist(task)
        onFinished(this)
    }

    private fun complete() {
        val dir = File(task.dir)
        val temp = File(dir, task.tempFileName)
        if (task.totalSize < 0) task.totalSize = temp.length()
        if (!task.checksumAlgo.isNullOrBlank()) {
            task.status = TaskStatus.VERIFYING
            persist(task)
            task.checksumActual = runCatching { Checksum.of(temp, task.checksumAlgo!!) }.getOrNull()
        }
        var target = File(dir, task.fileName)
        if (target.exists()) {
            if (settings.autoRename) {
                task.fileName = nameResolver(task, task.fileName)
                target = File(dir, task.fileName)
            } else target.delete()
        }
        if (!temp.renameTo(target)) {
            runCatching { temp.copyTo(target, overwrite = true); temp.delete() }
                .onFailure { task.status = TaskStatus.FAILED; task.error = "重命名失败：${it.message}"; return }
        }
        task.status = TaskStatus.COMPLETED
        task.finishedAt = System.currentTimeMillis()
        task.downloaded = task.totalSize
        task.segments = emptyList()
        task.error = null
    }

    private fun closeFile() {
        runCatching { channel?.force(false) }
        runCatching { channel?.close() }
        runCatching { raf?.close() }
        channel = null; raf = null
    }

    override fun snapshotSegments() = synchronized(lock) {
        if (segs.isNotEmpty()) {
            task.segments = segs.filter { !it.removed }.map { SegmentState(it.start, it.end, it.done) }
            task.downloaded = segs.filter { !it.removed }.sumOf { it.done - it.start }
        }
    }

    // ───────────────────────── 测速 / 快照 ─────────────────────────

    /** 由管理器每 500ms 调一次。 */
    override fun sample(dtMs: Long) {
        if (dtMs <= 0) return
        val now = System.currentTimeMillis()
        var ramp = false
        synchronized(lock) {
            val d = task.downloaded
            if (lastBytes < 0) lastBytes = d
            val inst = (d - lastBytes).coerceAtLeast(0) * 1000.0 / dtMs
            lastBytes = d
            ema = if (ema == 0.0) inst else ema * 0.55 + inst * 0.45
            speed = ema.toLong()
            if (task.status == TaskStatus.DOWNLOADING) {
                task.activeMillis += dtMs
                if (speed > task.peakSpeed && task.activeMillis > 2000) task.peakSpeed = speed
            }
            segs.forEach { it.speed = (it.speed * 0.5 + it.window * 1000.0 / dtMs * 0.5).toLong(); it.window = 0 }
            if (++tick % 2 == 0) {
                history.addLast(speed)
                while (history.size > 120) history.removeFirst()
            }
            if (settings.adaptiveThreads && task.resumable && allowed < task.threads &&
                task.status == TaskStatus.DOWNLOADING && now - lastThrottleAt > 15_000
            ) { allowed++; lastThrottleAt = now; ramp = true }
        }
        if (ramp) spawnWorkers()
    }

    override fun view(): TaskView = synchronized(lock) {
        val live = segs.filter { !it.removed }
        TaskView(
            id = task.id, fileName = task.fileName, url = task.url, dir = task.dir, status = task.status,
            total = task.totalSize, downloaded = task.downloaded, speed = speed,
            avgSpeed = if (task.activeMillis > 0) task.downloaded * 1000 / task.activeMillis else 0,
            peakSpeed = task.peakSpeed, connections = live.count { it.owner }, threads = task.threads,
            allowedThreads = allowed, resumable = task.resumable || task.live, error = task.error, live = task.live,
            createdAt = task.createdAt, finishedAt = task.finishedAt, activeMillis = task.activeMillis,
            retries = task.retries,
            segments = live.map { SegmentView(it.start, if (it.end == Long.MAX_VALUE) maxOf(it.done, 1) else it.end, it.done, it.owner, it.speed) },
            speedHistory = history.toList(), speedLimit = task.speedLimit, mime = task.mime,
            checksumAlgo = task.checksumAlgo, checksumExpected = task.checksumExpected, checksumActual = task.checksumActual,
        )
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun retryDelay(attempt: Int): Long =
        if (task.live) (500L * attempt).coerceIn(500, 3000) // 直播要尽快重连，少丢画面
        else (settings.retryDelayMs * minOf(attempt, 5)).coerceIn(500, 15_000)

    private fun sleepQuietly(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (!stopped && System.currentTimeMillis() < end) Thread.sleep(minOf(200, end - System.currentTimeMillis()).coerceAtLeast(1))
    }

    companion object {
        fun describe(e: Throwable): String = when (e) {
            is ThrottledException -> e.message!!
            is HttpStatusException -> when (e.code) {
                403 -> "访问被拒绝 (403)，链接可能已过期"
                404 -> "文件不存在 (404)"
                410 -> "链接已失效 (410)"
                416 -> "请求范围无效 (416)"
                else -> "服务器错误 (HTTP ${e.code})"
            }
            is java.net.UnknownHostException -> "无法解析域名，检查网络"
            is java.net.ConnectException -> "连接失败"
            is java.net.SocketTimeoutException -> "连接超时"
            is javax.net.ssl.SSLException -> "SSL 错误：${e.message}"
            is InterruptedIOException -> "连接中断"
            is SecurityException -> e.message ?: "错误"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
