package com.cranecloud.yunsuo.bt

import android.content.Context
import android.util.Log
import com.cranecloud.yunsuo.engine.DownloadTask
import com.cranecloud.yunsuo.engine.EngineEnv
import com.cranecloud.yunsuo.engine.Fmt
import com.cranecloud.yunsuo.engine.Runner
import com.cranecloud.yunsuo.engine.TaskKind
import com.cranecloud.yunsuo.engine.TaskStatus
import com.cranecloud.yunsuo.engine.TaskView
import com.cranecloud.yunsuo.engine.TorrentFileInfo
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File

/** 解析出的种子信息（给新建页选文件用）。 */
data class TorrentMeta(val name: String, val infoHash: String, val files: List<TorrentFileInfo>, val torrentFile: File)

/**
 * 全局唯一的 libtorrent 会话。懒启动：第一次用到 BT 时才加载原生库。
 */
object TorrentEngine {
    private var sm: SessionManager? = null
    lateinit var dir: File; private set

    fun init(ctx: Context) { dir = File(ctx.filesDir, "torrents").apply { mkdirs() } }

    @Volatile var maxConnections = 200

    /** 设置改了就即时套到正在跑的会话上。 */
    @Synchronized
    fun applyMaxConnections(n: Int) {
        if (n == maxConnections) return
        maxConnections = n
        sm?.takeIf { it.isRunning }?.let { s -> runCatching { s.applySettings(SettingsPack().connectionsLimit(n)) } }
    }

    @Synchronized
    fun session(): SessionManager {
        sm?.let { if (it.isRunning) return it }
        val pack = SettingsPack()
            .connectionsLimit(maxConnections)
            .activeDownloads(8)
            .activeSeeds(2)
            .alertQueueSize(2000)
        pack.setEnableDht(true)
        pack.setEnableLsd(true)
        pack.setString(settings_pack.string_types.user_agent.swigValue(), "YunSuo/0.2")
        return SessionManager(false).also { it.start(SessionParams(pack)); sm = it }
    }

    @Synchronized
    fun stopIfIdle() {
        val s = sm ?: return
        if (runningCount == 0) { runCatching { s.stop() }; sm = null }
    }

    @Volatile var runningCount = 0

    /** 解析 .torrent 文件或磁力链接（磁力要联网取元数据，最多等 timeoutSec 秒）。 */
    fun resolve(source: String, timeoutSec: Int = 90): TorrentMeta {
        val bytes: ByteArray = if (source.startsWith("magnet:", true)) {
            session().fetchMagnet(source, timeoutSec, File(dir, "tmp").apply { mkdirs() })
                ?: throw java.io.IOException("获取种子信息超时，可能没人做种")
        } else File(source).readBytes()
        val ti = TorrentInfo.bdecode(bytes)
        val hash = ti.infoHash().toHex()
        val saved = File(dir, "$hash.torrent")
        if (!saved.exists()) saved.writeBytes(bytes)
        val fs = ti.files()
        val files = (0 until fs.numFiles()).filter { !fs.padFileAt(it) }.map { TorrentFileInfo(fs.filePath(it), fs.fileSize(it)) }
        return TorrentMeta(ti.name(), hash, files, saved)
    }
}

/** 一个 BT 任务：加入会话下载所选文件，下完即移出会话（不做种）。 */
class TorrentRunner(
    override val task: DownloadTask,
    private val env: EngineEnv,
    private val persist: (DownloadTask) -> Unit,
    private val onFinished: (Runner) -> Unit,
    /** 顺序下载（按分块先后下，适合边下边播） */
    private val sequential: () -> Boolean = { false },
) : Runner {
    @Volatile private var stopped = false
    @Volatile private var handle: TorrentHandle? = null
    @Volatile private var finished = false
    private var speed = 0L
    private var peers = 0
    private var seeds = 0
    private var piecesDone = 0
    private var piecesTotal = 0
    private val history = ArrayDeque<Long>()
    private var tick = 0
    private var error: String? = null

    override fun start() {
        task.status = TaskStatus.CONNECTING
        task.error = null
        TorrentEngine.runningCount++
        Thread({ run() }, "ys-bt-${task.id.take(6)}").start()
    }

    private fun run() {
        try {
            val sm = TorrentEngine.session()
            var tf = task.torrentInfoHash?.let { File(TorrentEngine.dir, "$it.torrent") }?.takeIf { it.exists() }
            if (tf == null) {
                task.error = "正在获取种子信息…"
                env.log(task.id, "解析：${task.torrentSource?.take(80)}")
                val meta = TorrentEngine.resolve(task.torrentSource ?: throw IllegalStateException("缺少种子"))
                task.torrentInfoHash = meta.infoHash
                if (task.torrentFiles.isEmpty()) task.torrentFiles = meta.files
                tf = meta.torrentFile
                persist(task)
            }
            if (stopped) return
            val ti = TorrentInfo(tf)
            val fs = ti.files()
            // 只下选中的文件（序号按去掉 pad 文件后的列表）
            val realIdx = (0 until fs.numFiles()).filter { !fs.padFileAt(it) }
            val sel = task.torrentSelected?.toSet()
            val prio = Array(fs.numFiles()) { i ->
                val k = realIdx.indexOf(i)
                if (k < 0 || (sel != null && k !in sel)) Priority.IGNORE else Priority.DEFAULT
            }
            val dir = File(task.dir).apply { mkdirs() }
            task.totalSize = realIdx.filterIndexed { k, _ -> sel == null || k in sel }.sumOf { fs.fileSize(it) }
            sm.download(ti, dir, null, prio, null, torrent_flags_t())
            val h = sm.find(ti.infoHash()) ?: throw IllegalStateException("无法加入下载")
            handle = h
            if (sequential()) runCatching { h.setFlags(org.libtorrent4j.TorrentFlags.SEQUENTIAL_DOWNLOAD) }
            if (task.speedLimit > 0) h.setDownloadLimit(task.speedLimit.toInt())
            h.resume()
            task.status = TaskStatus.DOWNLOADING
            task.error = null
            env.log(task.id, "开始：${ti.name()}，${realIdx.size} 个文件，选中 ${sel?.size ?: realIdx.size} 个，共 ${Fmt.size(task.totalSize)}")
            while (!stopped) {
                val st = h.status()
                task.downloaded = st.totalWantedDone()
                if (st.totalWanted() > 0) task.totalSize = st.totalWanted()
                speed = st.downloadPayloadRate().toLong()
                peers = st.numPeers(); seeds = st.numSeeds()
                piecesTotal = ti.numPieces(); piecesDone = st.numPieces()
                val ec = st.errorCode()
                if (ec != null && ec.isError) { error = "BT 错误：${ec.message}"; break }
                if (st.isFinished || (st.totalWanted() > 0 && st.totalWantedDone() >= st.totalWanted())) {
                    task.status = TaskStatus.COMPLETED
                    task.finishedAt = System.currentTimeMillis()
                    break
                }
                Thread.sleep(500)
            }
        } catch (e: Throwable) {
            Log.w("YunSuo", "torrent", e)
            if (!stopped) error = e.message ?: e.javaClass.simpleName
        } finally {
            handle?.let { h -> runCatching { TorrentEngine.session().remove(h) } }
            handle = null
            TorrentEngine.runningCount--
            if (task.status != TaskStatus.COMPLETED) {
                if (error != null) { task.status = TaskStatus.FAILED; task.error = error } else { task.status = TaskStatus.PAUSED; task.error = null }
            } else {
                task.error = null
                // 单文件种子：文件名就是任务名；多文件：目录名
                task.fileName = task.torrentFiles.singleOrNull()?.path ?: task.torrentFiles.firstOrNull()?.path?.substringBefore('/') ?: task.fileName
            }
            env.log(task.id, "结束：${task.status}" + (error?.let { " $it" } ?: ""))
            speed = 0
            finished = true
            persist(task)
            TorrentEngine.stopIfIdle()
            onFinished(this)
        }
    }

    override fun pause() { stopped = true }
    override fun setThreads(n: Int) {}
    override fun setSpeedLimit(bps: Long) { task.speedLimit = bps; handle?.setDownloadLimit(bps.toInt()) }

    override fun sample(dtMs: Long) {
        if (task.status == TaskStatus.DOWNLOADING) {
            task.activeMillis += dtMs
            if (speed > task.peakSpeed && task.activeMillis > 2000) task.peakSpeed = speed
        }
        if (++tick % 2 == 0) { history.addLast(speed); while (history.size > 120) history.removeFirst() }
    }

    override fun snapshotSegments() {}

    override fun view() = TaskView(
        id = task.id, fileName = task.fileName, url = task.torrentSource ?: task.url, dir = task.dir, status = task.status,
        total = task.totalSize, downloaded = task.downloaded, speed = speed,
        avgSpeed = if (task.activeMillis > 0) task.downloaded * 1000 / task.activeMillis else 0,
        peakSpeed = task.peakSpeed, connections = peers, threads = 0, allowedThreads = 0, resumable = true,
        error = task.error, createdAt = task.createdAt, finishedAt = task.finishedAt, activeMillis = task.activeMillis,
        retries = task.retries, segments = emptyList(), speedHistory = history.toList(), speedLimit = task.speedLimit,
        mime = "application/x-bittorrent", checksumAlgo = null, checksumExpected = null, checksumActual = null,
        kind = TaskKind.TORRENT, extra = "BT · 做种 $seeds · 用户 $peers · ${task.torrentSelected?.size ?: task.torrentFiles.size}/${task.torrentFiles.size} 个文件",
    )
}

/** 不能运行的任务（例如 BT 被禁用）：直接标记失败并结束。 */
class FailRunner(
    override val task: DownloadTask,
    private val reason: String,
    private val persist: (DownloadTask) -> Unit,
    private val onFinished: (Runner) -> Unit,
) : Runner {
    override fun start() {
        task.status = TaskStatus.FAILED; task.error = reason
        persist(task)
        Thread { onFinished(this) }.start()
    }
    override fun pause() {}
    override fun setThreads(n: Int) {}
    override fun setSpeedLimit(bps: Long) { task.speedLimit = bps }
    override fun sample(dtMs: Long) {}
    override fun snapshotSegments() {}
    override fun view() = TaskView(
        id = task.id, fileName = task.fileName, url = task.torrentSource ?: task.url, dir = task.dir, status = task.status,
        total = task.totalSize, downloaded = task.downloaded, speed = 0, avgSpeed = 0, peakSpeed = task.peakSpeed,
        connections = 0, threads = 0, allowedThreads = 0, resumable = true, error = task.error, createdAt = task.createdAt,
        finishedAt = task.finishedAt, activeMillis = task.activeMillis, retries = task.retries, segments = emptyList(),
        speedHistory = emptyList(), speedLimit = task.speedLimit, mime = null, checksumAlgo = null, checksumExpected = null,
        checksumActual = null, kind = task.kind,
    )
}
