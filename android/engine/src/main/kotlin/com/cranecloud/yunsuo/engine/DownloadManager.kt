package com.cranecloud.yunsuo.engine

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 任务管理：排队、并发数、开始/暂停/删除、持久化、给界面推快照。
 * 所有公开方法可从任意线程调用；内部状态在 [this] 上同步。
 */
class DownloadManager(
    private val store: TaskStore,
    val env: EngineEnv,
    /** 返回 false 时不启动新任务（例如开了「仅 Wi-Fi」而当前是流量）。 */
    private val networkAllowed: () -> Boolean = { true },
) {
    private val tasks = LinkedHashMap<String, DownloadTask>()
    private val runners = HashMap<String, TaskRunner>()
    /** 正在停止中的任务又被要求继续：等它停稳后自动重新排队。 */
    private val pendingResume = HashSet<String>()
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ys-manager").apply { isDaemon = true } }

    private val _views = MutableStateFlow<List<TaskView>>(emptyList())
    val views: StateFlow<List<TaskView>> = _views
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<EngineEvent> = _events

    @Volatile var hasActive = false; private set
    var onActiveChanged: ((Boolean) -> Unit)? = null

    private var lastTick = System.currentTimeMillis()
    private var tickCount = 0

    init {
        store.loadAll().forEach { t ->
            // 被系统杀掉时正在下载的任务：重新排队，自动续传
            if (t.status.isActive) t.status = TaskStatus.QUEUED
            tasks[t.id] = t
        }
        exec.scheduleWithFixedDelay({ runCatching { tick() } }, 500, 500, TimeUnit.MILLISECONDS)
        exec.execute { schedule() }
    }

    // ───────────────────────── 公开 API ─────────────────────────

    fun add(req: NewDownload): String {
        val s = env.settings
        val id = UUID.randomUUID().toString()
        val p = req.probe
        val t = DownloadTask(
            id = id,
            url = p?.finalUrl ?: req.url.trim(),
            originalUrl = req.url.trim(),
            fileName = Http.sanitizeFileName(req.fileName?.takeIf { it.isNotBlank() } ?: p?.fileName ?: Http.nameFromUrl(req.url).ifBlank { "download" }),
            dir = req.dir,
            threads = (req.threads ?: s.threads).coerceIn(1, 32),
            headers = req.headers,
            speedLimit = req.speedLimit,
            checksumAlgo = req.checksumAlgo ?: req.checksumExpected?.let { Checksum.guessAlgo(it) },
            checksumExpected = req.checksumExpected?.trim()?.lowercase()?.ifBlank { null },
            status = if (req.startNow) TaskStatus.QUEUED else TaskStatus.PAUSED,
        )
        if (p != null) {
            t.totalSize = p.size; t.resumable = p.resumable; t.mime = p.mime
            t.etag = p.etag; t.lastModified = p.lastModified; t.probed = true
        }
        t.nameFixed = !req.fileName.isNullOrBlank() || p != null
        synchronized(this) {
            if (t.nameFixed) t.fileName = uniqueName(t, t.fileName)
            tasks[id] = t
        }
        store.save(t)
        exec.execute { schedule(); publish() }
        return id
    }

    fun resume(ids: Collection<String>) = mutate {
        ids.forEach { id ->
            val t = tasks[id] ?: return@forEach
            if (runners[id] != null) pendingResume += id
            else if (t.status == TaskStatus.PAUSED || t.status == TaskStatus.FAILED) {
                t.status = TaskStatus.QUEUED; t.error = null; store.save(t)
            }
        }
    }

    fun pause(ids: Collection<String>) = mutate {
        ids.forEach { id ->
            val t = tasks[id] ?: return@forEach
            val r = runners[id]
            pendingResume -= id
            if (r != null) r.pause()
            else if (t.status == TaskStatus.QUEUED) { t.status = TaskStatus.PAUSED; store.save(t) }
        }
    }

    fun startAll() = resume(synchronized(this) { tasks.values.filter { it.status != TaskStatus.COMPLETED }.map { it.id } })
    fun pauseAll() = pause(synchronized(this) { tasks.keys.toList() })

    fun remove(ids: Collection<String>, deleteFiles: Boolean) = mutate {
        ids.forEach { id ->
            val t = tasks.remove(id) ?: return@forEach
            runners.remove(id)?.pause()
            store.delete(id)
            val dir = File(t.dir)
            // 临时文件始终删；完成的文件按用户选择
            exec.schedule({ File(dir, t.tempFileName).delete() }, 1500, TimeUnit.MILLISECONDS)
            if (deleteFiles && t.status == TaskStatus.COMPLETED) File(dir, t.fileName).delete()
        }
    }

    /** 刷新链接（1DM 的 Refresh link）：换新地址后从断点继续。 */
    fun refreshUrl(id: String, newUrl: String, headers: Map<String, String>? = null) = mutate {
        val t = tasks[id] ?: return@mutate
        runners[id]?.pause()
        t.url = newUrl.trim(); t.originalUrl = newUrl.trim()
        headers?.let { t.headers = it }
        t.error = null
        if (t.status == TaskStatus.FAILED) t.status = TaskStatus.PAUSED
        store.save(t)
    }

    fun setThreads(id: String, n: Int) = mutate {
        val t = tasks[id] ?: return@mutate
        val r = runners[id]
        if (r != null) r.setThreads(n) else { t.threads = n.coerceIn(1, 32); store.save(t) }
    }

    fun setSpeedLimit(id: String, bps: Long) = mutate {
        val t = tasks[id] ?: return@mutate
        val r = runners[id]
        if (r != null) r.setSpeedLimit(bps) else { t.speedLimit = bps; store.save(t) }
    }

    fun setChecksum(id: String, algo: String, expected: String?) = mutate {
        val t = tasks[id] ?: return@mutate
        t.checksumAlgo = algo; t.checksumExpected = expected?.trim()?.lowercase()?.ifBlank { null }
        store.save(t)
    }

    /** 对已完成任务计算校验和（阻塞，调用方放后台线程）。 */
    fun computeChecksum(id: String, algo: String, onProgress: (Float) -> Unit = {}): String? {
        val t = synchronized(this) { tasks[id] } ?: return null
        val f = File(t.dir, t.fileName)
        if (!f.exists()) return null
        val h = Checksum.of(f, algo, onProgress)
        synchronized(this) { t.checksumAlgo = algo; t.checksumActual = h }
        store.save(t)
        exec.execute { publish() }
        return h
    }

    fun updateSettings(s: EngineSettings) {
        env.settings = s
        env.globalLimiter.bytesPerSec = s.globalSpeedLimit
        exec.execute { schedule() }
    }

    /** 网络状况变了（例如连上 Wi-Fi），重新尝试调度。 */
    fun onNetworkChanged() = exec.execute { schedule() }

    fun task(id: String): DownloadTask? = synchronized(this) { tasks[id] }

    fun filePath(id: String): File? = synchronized(this) { tasks[id]?.let { File(it.dir, it.fileName) } }

    fun shutdown() { pauseAll(); exec.shutdown() }

    // ───────────────────────── 内部 ─────────────────────────

    private fun mutate(block: () -> Unit) {
        synchronized(this) { block() }
        exec.execute { schedule(); publish() }
    }

    @Synchronized
    private fun schedule() {
        val max = env.settings.maxConcurrent.coerceIn(1, 30)
        if (!networkAllowed()) return
        val queued = tasks.values.filter { it.status == TaskStatus.QUEUED && it.id !in runners }.sortedBy { it.createdAt }
        for (t in queued) {
            if (runners.size >= max) break
            val r = TaskRunner(t, env, ::uniqueNameSync, store::save) { done -> exec.execute { onRunnerFinished(done) } }
            runners[t.id] = r
            r.start()
        }
        updateActive()
    }

    private fun onRunnerFinished(r: TaskRunner) {
        val t = r.task
        synchronized(this) {
            if (runners[t.id] === r) runners.remove(t.id)
            if (pendingResume.remove(t.id) && (t.status == TaskStatus.PAUSED || t.status == TaskStatus.FAILED)) {
                t.status = TaskStatus.QUEUED; t.error = null; store.save(t)
            }
        }
        when (t.status) {
            TaskStatus.COMPLETED -> _events.tryEmit(EngineEvent.Completed(t.id, t.fileName, File(t.dir, t.fileName).absolutePath))
            TaskStatus.FAILED -> _events.tryEmit(EngineEvent.Failed(t.id, t.fileName, t.error ?: "失败"))
            else -> {}
        }
        schedule()
        publish()
    }

    private fun updateActive() {
        val a = runners.isNotEmpty() || tasks.values.any { it.status == TaskStatus.QUEUED }
        if (a != hasActive) { hasActive = a; onActiveChanged?.invoke(a) }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        val dt = now - lastTick
        lastTick = now
        tickCount++
        val rs = synchronized(this) { runners.values.toList() }
        rs.forEach { it.sample(dt) }
        if (tickCount % 4 == 0) rs.forEach { it.snapshotSegments(); store.save(it.task) }
        if (rs.isNotEmpty() || tickCount % 4 == 0) publish()
    }

    private fun publish() {
        val list = synchronized(this) {
            tasks.values.map { t -> runners[t.id]?.view() ?: staticView(t) }
        }
        _views.value = list.sortedByDescending { it.createdAt }
        synchronized(this) { updateActive() }
    }

    private fun staticView(t: DownloadTask) = TaskView(
        id = t.id, fileName = t.fileName, url = t.url, dir = t.dir, status = t.status, total = t.totalSize,
        downloaded = t.downloaded, speed = 0,
        avgSpeed = if (t.activeMillis > 0) t.downloaded * 1000 / t.activeMillis else 0,
        peakSpeed = t.peakSpeed, connections = 0, threads = t.threads, allowedThreads = t.threads,
        resumable = t.resumable, error = t.error, createdAt = t.createdAt, finishedAt = t.finishedAt,
        activeMillis = t.activeMillis, retries = t.retries,
        segments = t.segments.map { SegmentView(it.start, if (it.end == Long.MAX_VALUE) maxOf(it.done, 1) else it.end, it.done, false, 0) },
        speedHistory = emptyList(), speedLimit = t.speedLimit, mime = t.mime,
        checksumAlgo = t.checksumAlgo, checksumExpected = t.checksumExpected, checksumActual = t.checksumActual,
    )

    private fun uniqueNameSync(t: DownloadTask, name: String): String = synchronized(this) { uniqueName(t, name) }

    /** 同目录下文件或其他任务已占用该名字时，自动改成 name (1).ext */
    private fun uniqueName(t: DownloadTask, name: String): String {
        val clean = Http.sanitizeFileName(name)
        val base = clean.substringBeforeLast('.', clean)
        val ext = if (clean.contains('.')) "." + clean.substringAfterLast('.') else ""
        var candidate = clean
        var i = 1
        fun taken(n: String): Boolean {
            if (File(t.dir, n).exists() || File(t.dir, "$n.yunsuo").exists() && n != t.fileName) return true
            return tasks.values.any { it.id != t.id && it.dir == t.dir && it.fileName.equals(n, ignoreCase = true) }
        }
        while (taken(candidate)) candidate = "$base ($i)$ext".also { i++ }
        return candidate
    }
}
