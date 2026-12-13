package com.cranecloud.yunsuo.engine

import okhttp3.Call
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 流媒体（m3u8 / DASH）执行器：
 *  - N 个线程并发拉分片，每片写成独立文件，边下边 AES-128 解密；
 *  - 完成的分片记在 task.mediaDone，暂停/被杀后只补缺的；
 *  - 全部到齐后按轨道顺序拼接，再交给 [MediaMuxerHook] 合成 MP4（音视频分离时合并，TS 时转封装）。
 */
class MediaRunner(
    override val task: DownloadTask,
    private val env: EngineEnv,
    private val nameResolver: (DownloadTask, String) -> String,
    private val persist: (DownloadTask) -> Unit,
    private val onFinished: (Runner) -> Unit,
) : Runner {
    private val lock = Any()
    @Volatile private var stopped = false
    @Volatile private var failReason: String? = null
    private val finished = AtomicBoolean(false)
    private var plan: MediaPlan? = null
    private val parts = ArrayList<Pair<Int, MediaPart>>()   // 全局序号 → 分片
    private var done = BooleanArray(0)
    private val pending = ArrayDeque<Int>()
    private val inFlight = HashSet<Int>()
    private val calls = ConcurrentHashMap<Int, Call>()
    private val keyCache = ConcurrentHashMap<Int, ByteArray>()
    private var activeWorkers = 0
    private var partFailures = HashMap<Int, Int>()
    private val limiter = RateLimiter(task.speedLimit)
    private var phase: String? = null

    private var lastBytes = -1L
    private var ema = 0.0
    private var tick = 0
    private val history = ArrayDeque<Long>()
    @Volatile private var speed = 0L

    private val settings get() = env.settings
    private val workDir get() = File(task.dir, ".${task.fileName}.yunsuo.d")

    override fun start() {
        stopped = false
        task.status = TaskStatus.CONNECTING
        task.error = null
        Thread({ main() }, "ys-${task.id.take(6)}-media").start()
    }

    override fun pause() { stopped = true; calls.values.forEach { it.cancel() } }
    override fun setThreads(n: Int) { synchronized(lock) { task.threads = n.coerceIn(1, 32) }; spawn() }
    override fun setSpeedLimit(bps: Long) { task.speedLimit = bps; limiter.bytesPerSec = bps }

    private fun main() {
        var attempt = 0
        while (!stopped) {
            try { prepare(); break } catch (e: Exception) {
                if (stopped) break
                attempt++; task.retries++
                val msg = TaskRunner.describe(e)
                env.log(task.id, "解析清单失败：$msg")
                val fatal = e is MediaException || (e is HttpStatusException && e.code in 400..499 && e.code != 408 && e.code != 429)
                if (fatal || (settings.maxRetries >= 0 && attempt > settings.maxRetries)) { failReason = msg; break }
                task.error = "$msg，稍后重试…"
                sleepQuietly((settings.retryDelayMs * minOf(attempt, 5)).coerceIn(500, 15_000))
            }
        }
        if (stopped || failReason != null) { finish(); return }
        task.status = TaskStatus.DOWNLOADING
        task.error = null
        spawn()
        synchronized(lock) { if (activeWorkers == 0) Thread { finish() }.start() }
    }

    private fun prepare() {
        val p = task.media ?: run {
            val c = task.mediaChoice ?: MediaChoice(MediaParser.looksLikeMedia(task.url) ?: "hls", task.url)
            MediaParser.buildPlan(env.client(), c, task.headers, settings).also {
                task.media = it
                task.mediaDone = "0".repeat(it.partCount)
                env.log(task.id, "清单：${it.source} ${it.tracks.size} 条轨道，${it.partCount} 个分片，时长 ${it.duration.toLong()} 秒" + if (it.keys.isNotEmpty()) "，AES-128 加密" else "")
                if (it.live) env.log(task.id, "这是直播清单，只下载当前列表里的分片")
                persist(task)
            }
        }
        plan = p
        workDir.mkdirs()
        synchronized(lock) {
            parts.clear(); pending.clear(); inFlight.clear()
            var g = 0
            p.tracks.forEach { t ->
                t.init?.let { parts += g++ to it }
                t.parts.forEach { parts += g++ to it }
            }
            done = BooleanArray(parts.size) { i -> task.mediaDone.getOrNull(i) == '1' && partFile(i).exists() }
            for (i in parts.indices) if (!done[i]) pending.addLast(i)
            task.downloaded = (0 until parts.size).filter { done[it] }.sumOf { partFile(it).length() }
        }
        env.log(task.id, "待下载 ${pending.size}/${parts.size} 个分片")
    }

    private fun partFile(i: Int) = File(workDir, "%06d.part".format(i))

    private fun spawn() {
        if (stopped || finished.get()) return
        synchronized(lock) {
            if (task.status != TaskStatus.DOWNLOADING) return
            while (activeWorkers < task.threads && pending.isNotEmpty()) {
                activeWorkers++
                Thread({ worker() }, "ys-${task.id.take(6)}-m$activeWorkers").start()
            }
        }
    }

    private fun worker() {
        val buf = ByteArray(256 * 1024)
        try {
            while (!stopped) {
                val i = synchronized(lock) {
                    if (activeWorkers > task.threads) null else pending.removeFirstOrNull()?.also { inFlight += it }
                } ?: break
                try {
                    fetch(i, buf)
                    synchronized(lock) { inFlight -= i; done[i] = true; partFailures.remove(i) }
                } catch (e: Exception) {
                    calls.remove(i)
                    synchronized(lock) { inFlight -= i; pending.addFirst(i) }
                    if (stopped) break
                    val n = synchronized(lock) { task.retries++; (partFailures[i] ?: 0) + 1 }.also { synchronized(lock) { partFailures[i] = it } }
                    env.log(task.id, "分片 $i 失败（第 $n 次）：${TaskRunner.describe(e)}")
                    if (e is SecurityException) { fail(e.message ?: "写入失败"); break }
                    val limit = settings.maxRetries
                    if ((limit in 0 until n) || (e is HttpStatusException && e.code in listOf(403, 404, 410) && n >= 8)) {
                        fail("分片 ${i + 1} 下载失败：${TaskRunner.describe(e)}"); break
                    }
                    if (e is ThrottledException && settings.adaptiveThreads) synchronized(lock) {
                        if (task.threads > 1) { task.threads--; env.log(task.id, "限流，线程降到 ${task.threads}") }
                    }
                    sleepQuietly((settings.retryDelayMs * minOf(n, 5)).coerceIn(500, 15_000))
                }
            }
        } finally {
            val last = synchronized(lock) { --activeWorkers == 0 }
            if (last) finish()
        }
    }

    private fun key(idx: Int): ByteArray {
        keyCache[idx]?.let { return it }
        val k = plan!!.keys[idx]
        val bytes = if (k.keyHex != null) hex(k.keyHex) else {
            val req = Http.request(k.uri ?: throw MediaException("缺少密钥地址"), task.headers, settings).get().build()
            env.client().newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw HttpStatusException(r.code, "取密钥 HTTP ${r.code}")
                r.body!!.bytes()
            }
        }
        if (bytes.size != 16) throw MediaException("密钥长度不对（${bytes.size} 字节），可以在新建时手动填写 key")
        keyCache[idx] = bytes
        return bytes
    }

    private fun fetch(i: Int, buf: ByteArray) {
        val (_, part) = parts[i]
        val rb = Http.request(part.url, task.headers, settings)
        if (part.offset >= 0 && part.length > 0) rb.header("Range", "bytes=${part.offset}-${part.offset + part.length - 1}")
        val call = env.client().newCall(rb.get().build())
        calls[i] = call
        if (stopped) throw IOException("已暂停")
        val cipher = if (part.key >= 0) {
            val k = plan!!.keys[part.key]
            val iv = k.ivHex?.let { hex(it.padStart(32, '0')) } ?: ByteArray(16).also { b ->
                var s = part.seq; for (x in 15 downTo 8) { b[x] = (s and 0xff).toByte(); s = s shr 8 }
            }
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key(part.key), "AES"), IvParameterSpec(iv)) }
        } else null
        val tmp = File(workDir, "%06d.tmp".format(i))
        var got = 0L
        call.execute().use { resp ->
            if (resp.code == 429 || resp.code == 503) throw ThrottledException(resp.code)
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, "HTTP ${resp.code}")
            val src = resp.body!!.source()
            try {
                tmp.outputStream().buffered(256 * 1024).use { out ->
                    while (true) {
                        if (stopped) throw IOException("已暂停")
                        env.globalLimiter.acquire(64 * 1024); limiter.acquire(64 * 1024)
                        val n = src.read(buf, 0, 64 * 1024)
                        if (n < 0) break
                        got += n
                        synchronized(lock) { task.downloaded += n }
                        if (cipher != null) cipher.update(buf, 0, n)?.let { out.write(it) } else out.write(buf, 0, n)
                    }
                    if (cipher != null) {
                        try { out.write(cipher.doFinal()) } catch (e: javax.crypto.BadPaddingException) {
                            throw MediaException("解密失败，密钥不对")
                        }
                    }
                }
            } catch (e: Exception) {
                synchronized(lock) { task.downloaded -= got }
                tmp.delete()
                if (e is java.io.FileNotFoundException) throw SecurityException("无法写入：${e.message}")
                throw e
            }
        }
        calls.remove(i)
        if (part.length > 0 && cipher == null && got != part.length) {
            synchronized(lock) { task.downloaded -= got }; tmp.delete(); throw IOException("分片不完整")
        }
        val f = partFile(i)
        if (!tmp.renameTo(f)) { tmp.copyTo(f, true); tmp.delete() }
        // 下载字节数按实际落盘算（解密后会少几字节）
        synchronized(lock) { task.downloaded += f.length() - got }
    }

    private fun fail(r: String) { if (failReason == null) failReason = r; stopped = true; calls.values.forEach { it.cancel() } }

    private fun finish() {
        val allDone = synchronized(lock) { parts.isNotEmpty() && done.all { it } }
        if (!stopped && failReason == null && !allDone) {
            spawn()
            if (synchronized(lock) { activeWorkers > 0 }) return
            if (synchronized(lock) { pending.isEmpty() && inFlight.isEmpty() }) failReason = "还有分片没下完"
        }
        if (!finished.compareAndSet(false, true)) return
        snapshotSegments()
        if (failReason == null && allDone) {
            try { merge() } catch (e: Exception) { failReason = "合并失败：${e.message}"; env.log(task.id, "合并失败：$e") }
        }
        when {
            failReason != null -> { task.status = TaskStatus.FAILED; task.error = failReason }
            allDone -> {}
            else -> task.status = TaskStatus.PAUSED
        }
        env.log(task.id, "结束：" + (failReason ?: if (allDone) "完成 → ${task.fileName}" else "已暂停"))
        speed = 0
        persist(task)
        onFinished(this)
    }

    private fun merge() {
        val p = plan!!
        task.status = TaskStatus.VERIFYING
        phase = "正在合并分片…"
        persist(task)
        val dir = File(task.dir)
        val wd = workDir
        val trackFiles = ArrayList<File>()
        var g = 0
        p.tracks.forEachIndexed { ti, t ->
            val out = File(wd, "track$ti.${t.ext}")
            out.outputStream().buffered(1 shl 20).use { o ->
                val n = t.parts.size + if (t.init != null) 1 else 0
                repeat(n) {
                    val f = File(wd, "%06d.part".format(g++))
                    // TS 分片的 init 已经是自包含的；fMP4 的 init 要放最前
                    f.inputStream().use { it.copyTo(o, 1 shl 20) }
                }
            }
            trackFiles += out
        }
        val base = task.fileName.substringBeforeLast('.', task.fileName).ifBlank { "video" }
        val muxer = env.muxer
        val result: File
        if (trackFiles.size == 1) {
            val t = p.tracks[0]
            val src = trackFiles[0]
            if (t.ext == "ts" && settings.mediaToMp4 && muxer != null) {
                phase = "正在转成 MP4…"
                val mp4 = File(wd, "out.mp4")
                result = if (runCatching { muxer.mux(listOf(src), mp4) }.getOrDefault(false)) mp4 else src
                if (result === src) env.log(task.id, "TS 转 MP4 失败，保留 TS 文件")
            } else result = src
        } else {
            phase = "正在合并音视频…"
            val mp4 = File(wd, "out.mp4")
            if (muxer != null && runCatching { muxer.mux(trackFiles, mp4) }.getOrDefault(false)) result = mp4
            else {
                // 合并失败：分别保存
                env.log(task.id, "音视频合并失败，分别保存两个文件")
                trackFiles.forEachIndexed { i, f ->
                    if (i == 0) return@forEachIndexed
                    val name = nameResolver(task, "$base.${p.tracks[i].type}.${p.tracks[i].ext}")
                    f.renameTo(File(dir, name))
                }
                result = trackFiles[0]
            }
        }
        val ext = result.extension.ifBlank { "mp4" }
        task.fileName = nameResolver(task, "$base.$ext")
        val target = File(dir, task.fileName)
        if (!result.renameTo(target)) { result.copyTo(target, true) }
        wd.deleteRecursively()
        task.totalSize = target.length()
        task.downloaded = task.totalSize
        task.status = TaskStatus.COMPLETED
        task.finishedAt = System.currentTimeMillis()
        task.mediaDone = ""
        task.error = null
        phase = null
    }

    override fun snapshotSegments() = synchronized(lock) {
        if (done.isNotEmpty()) task.mediaDone = String(CharArray(done.size) { if (done[it]) '1' else '0' })
    }

    override fun sample(dtMs: Long) {
        if (dtMs <= 0) return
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
            if (++tick % 2 == 0) { history.addLast(speed); while (history.size > 120) history.removeFirst() }
        }
    }

    override fun view(): TaskView = synchronized(lock) {
        val doneCount = done.count { it }
        TaskView(
            id = task.id, fileName = task.fileName, url = task.url, dir = task.dir, status = task.status,
            total = -1, downloaded = task.downloaded, speed = speed,
            avgSpeed = if (task.activeMillis > 0) task.downloaded * 1000 / task.activeMillis else 0,
            peakSpeed = task.peakSpeed, connections = inFlight.size, threads = task.threads, allowedThreads = task.threads,
            resumable = true, error = phase ?: task.error, createdAt = task.createdAt, finishedAt = task.finishedAt,
            activeMillis = task.activeMillis, retries = task.retries, segments = emptyList(),
            speedHistory = history.toList(), speedLimit = task.speedLimit, mime = task.mime,
            checksumAlgo = task.checksumAlgo, checksumExpected = task.checksumExpected, checksumActual = task.checksumActual,
            kind = TaskKind.MEDIA, partsTotal = parts.size, partsDone = doneCount,
            extra = plan?.let { "${if (it.source == "hls") "M3U8" else "DASH"} · 分片 $doneCount/${parts.size}" + if (it.keys.isNotEmpty()) " · AES" else "" },
        )
    }

    private fun sleepQuietly(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (!stopped && System.currentTimeMillis() < end) Thread.sleep(minOf(200, end - System.currentTimeMillis()).coerceAtLeast(1))
    }

    companion object {
        fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
