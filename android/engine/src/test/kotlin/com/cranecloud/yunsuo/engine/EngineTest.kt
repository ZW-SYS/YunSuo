package com.cranecloud.yunsuo.engine

import com.sun.net.httpserver.HttpServer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * 本地模拟服务器：每条连接限速 PER_CONN 字节/秒（模拟真实 CDN 的单连接限速），
 * /limited 路径超过 8 条并发连接返回 503，/norange 忽略 Range。
 */
class EngineTest {
    companion object {
        const val SIZE = 24 * 1024 * 1024
        const val PER_CONN = 3L * 1024 * 1024
        lateinit var data: ByteArray
        lateinit var sha: String
        lateinit var server: HttpServer
        var port = 0
        val concurrent = AtomicInteger()
        val maxSeen = AtomicInteger()

        @BeforeClass @JvmStatic fun setup() {
            data = Random(42).nextBytes(SIZE)
            sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 200)
            server.executor = Executors.newCachedThreadPool()
            server.createContext("/") { ex ->
                val path = ex.requestURI.path
                val c = concurrent.incrementAndGet()
                maxSeen.accumulateAndGet(c, ::maxOf)
                try {
                    if (path.startsWith("/limited") && c > 8) {
                        ex.sendResponseHeaders(503, -1); return@createContext
                    }
                    val range = ex.requestHeaders.getFirst("Range")
                    var start = 0L; var end = SIZE - 1L
                    val ranged = range != null && !path.startsWith("/norange")
                    if (ranged) {
                        val r = range!!.removePrefix("bytes=")
                        start = r.substringBefore('-').toLong()
                        r.substringAfter('-').takeIf { it.isNotBlank() }?.let { end = it.toLong() }
                        ex.responseHeaders.add("Content-Range", "bytes $start-$end/$SIZE")
                        ex.responseHeaders.add("Accept-Ranges", "bytes")
                    }
                    ex.responseHeaders.add("Content-Disposition", "attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95%E6%96%87%E4%BB%B6.bin")
                    val len = end - start + 1
                    ex.sendResponseHeaders(if (ranged) 206 else 200, len)
                    val out = ex.responseBody
                    var p = start
                    val t0 = System.nanoTime()
                    var sent = 0L
                    try {
                        while (p <= end) {
                            val n = minOf(32 * 1024L, end - p + 1).toInt()
                            out.write(data, p.toInt(), n)
                            p += n; sent += n
                            val ahead = sent.toDouble() / PER_CONN - (System.nanoTime() - t0) / 1e9
                            if (ahead > 0) Thread.sleep((ahead * 1000).toLong())
                        }
                        out.close()
                    } catch (_: Exception) {}
                } finally { concurrent.decrementAndGet(); ex.close() }
            }
            server.start()
            port = server.address.port
        }

        @AfterClass @JvmStatic fun teardown() { server.stop(0) }
    }

    private fun run(path: String, threads: Int, pauseAt: Long = -1): Pair<Long, File> {
        val dir = Files.createTempDirectory("ys").toFile()
        val env = EngineEnv(EngineSettings(threads = threads, preallocate = true, maxRetries = 20, retryDelayMs = 300))
        val m = DownloadManager(TaskStore(File(dir, ".tasks")), env)
        val t0 = System.currentTimeMillis()
        val id = m.add(NewDownload(url = "http://127.0.0.1:$port$path", dir = dir.absolutePath, checksumAlgo = "SHA-256"))
        var paused = false
        while (true) {
            val v = m.views.value.firstOrNull { it.id == id }
            if (v != null && pauseAt > 0 && !paused && v.downloaded > pauseAt) {
                m.pause(listOf(id)); paused = true
                while (m.views.value.first { it.id == id }.status != TaskStatus.PAUSED) Thread.sleep(50)
                println("  已暂停于 ${Fmt.size(m.views.value.first { it.id == id }.downloaded)}，续传…")
                m.resume(listOf(id))
            }
            if (v?.status == TaskStatus.COMPLETED) break
            if (v?.status == TaskStatus.FAILED) error("下载失败：${v.error}")
            if (System.currentTimeMillis() - t0 > 120_000) error("超时")
            Thread.sleep(50)
        }
        val ms = System.currentTimeMillis() - t0
        val v = m.views.value.first { it.id == id }
        assertEquals("校验和应一致", sha, v.checksumActual)
        val f = File(v.dir, v.fileName)
        println("  $path 线程=$threads 用时 ${ms}ms 平均 ${Fmt.speed(SIZE * 1000L / ms)} 文件=${v.fileName}")
        return ms to f
    }

    @Test fun multiThreadIsFasterAndCorrect() {
        val (t1, f1) = run("/a.bin", 1)
        val (t16, f16) = run("/b.bin", 16)
        assertEquals(SIZE.toLong(), f1.length())
        assertEquals("测试文件.bin", f16.name)
        println("  提速 ${"%.1f".format(t1.toDouble() / t16)} 倍")
        assertTrue("16 线程应明显快于单线程", t16 * 4 < t1)
    }

    @Test fun pauseAndResume() { run("/c.bin", 8, pauseAt = SIZE / 3L) }

    @Test fun serverIgnoringRange() { run("/norange.bin", 8) }

    @Test fun adaptsToConnectionLimit() {
        maxSeen.set(0)
        run("/limited.bin", 32)
    }
}
