package com.cranecloud.yunsuo.engine

/** 一个正在执行的任务。HTTP 分块、流媒体、BT 各有一种实现。 */
interface Runner {
    val task: DownloadTask
    fun start()
    fun pause()
    fun setThreads(n: Int)
    fun setSpeedLimit(bps: Long)
    /** 由管理器每 500ms 调一次，更新速度。 */
    fun sample(dtMs: Long)
    /** 把进度写回 task，准备持久化。 */
    fun snapshotSegments()
    fun view(): TaskView
}

/** 平台提供的创建器：返回 null 表示交给引擎内置实现。 */
fun interface RunnerFactory {
    fun create(task: DownloadTask, env: EngineEnv, persist: (DownloadTask) -> Unit, onFinished: (Runner) -> Unit): Runner?
}

/** 平台提供的音视频封装：Android 端用 MediaExtractor + MediaMuxer。 */
interface MediaMuxerHook {
    /** 把若干输入（视频轨、音频轨）合并成一个 MP4。成功返回 true。 */
    fun mux(inputs: List<java.io.File>, output: java.io.File): Boolean
}

/** 每个任务的诊断日志（内存环形缓冲）。 */
class TaskLogs(private val max: Int = 400) {
    private val map = HashMap<String, ArrayDeque<String>>()
    private val fmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)

    @Synchronized
    fun log(id: String, msg: String) {
        val q = map.getOrPut(id) { ArrayDeque() }
        q.addLast("${fmt.format(java.util.Date())}  $msg")
        while (q.size > max) q.removeFirst()
    }

    @Synchronized
    fun get(id: String): List<String> = map[id]?.toList().orEmpty()

    @Synchronized
    fun clear(id: String) { map.remove(id) }
}
