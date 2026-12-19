package com.cranecloud.yunsuo.engine

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors

/** 模拟抖音式 FLV 直播：没有长度、每条连接发 ~40 个 Tag 后断开，时间戳每次连接从 0 重来。 */
class LiveTest {
    private fun tag(type: Int, ts: Int, size: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(type); o.write(size shr 16); o.write(size shr 8); o.write(size)
        o.write(ts shr 16); o.write(ts shr 8); o.write(ts); o.write(ts ushr 24)
        o.write(0); o.write(0); o.write(0)
        o.write(ByteArray(size) { 7 })
        val prev = 11 + size
        o.write(prev ushr 24); o.write(prev shr 16); o.write(prev shr 8); o.write(prev)
        return o.toByteArray()
    }

    private fun stream(): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 5, 0, 0, 0, 9, 0, 0, 0, 0))
        o.write(tag(18, 0, 30))
        for (i in 0 until 40) o.write(tag(if (i % 2 == 0) 9 else 8, i * 40, 900))
        return o.toByteArray()
    }

    @Test fun recordsAcrossReconnects() {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 20)
        s.executor = Executors.newCachedThreadPool()
        val body = stream()
        var conns = 0
        s.createContext("/") { ex ->
            synchronized(this) { conns++ }
            ex.responseHeaders.add("Content-Type", "video/x-flv")
            ex.sendResponseHeaders(200, 0) // chunked，没有长度
            runCatching { ex.responseBody.write(body); Thread.sleep(150); ex.responseBody.close() }
            ex.close()
        }
        s.start()
        val dir = Files.createTempDirectory("ys-live").toFile()
        val env = EngineEnv(EngineSettings(threads = 8, maxRetries = -1, retryDelayMs = 200))
        val m = DownloadManager(TaskStore(File(dir, ".tasks")), env)
        val id = m.add(NewDownload(url = "http://127.0.0.1:${s.address.port}/third/stream-1_or4.flv?k=1", dir = dir.absolutePath))
        val t0 = System.currentTimeMillis()
        while (synchronized(this) { conns } < 4 && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(100)
        Thread.sleep(300)
        assertTrue("应该是直播任务", m.task(id)!!.live)
        m.finishLive(id)
        while (m.task(id)!!.status != TaskStatus.COMPLETED && System.currentTimeMillis() - t0 < 30_000) Thread.sleep(100)
        val t = m.task(id)!!
        assertEquals(TaskStatus.COMPLETED, t.status)
        val f = File(dir, t.fileName).readBytes()
        // 只有一个 FLV 文件头
        val headers = (0 until f.size - 3).count { f[it] == 'F'.code.toByte() && f[it + 1] == 'L'.code.toByte() && f[it + 2] == 'V'.code.toByte() && f[it + 3] == 1.toByte() }
        assertEquals(1, headers)
        // 时间戳单调递增
        var p = 13; var last = -1L; var n = 0
        while (p + 11 <= f.size) {
            val type = f[p].toInt() and 0x1f
            val size = ((f[p + 1].toInt() and 0xff) shl 16) or ((f[p + 2].toInt() and 0xff) shl 8) or (f[p + 3].toInt() and 0xff)
            if (p + 11 + size + 4 > f.size) break
            val ts = ((f[p + 7].toLong() and 0xff) shl 24) or ((f[p + 4].toLong() and 0xff) shl 16) or ((f[p + 5].toLong() and 0xff) shl 8) or (f[p + 6].toLong() and 0xff)
            if (type != 18) { assertTrue("时间戳倒退 $last → $ts", ts > last); last = ts; n++ }
            p += 11 + size + 4
        }
        assertTrue("至少录了三段（$n 个 Tag）", n >= 120)
        println("直播录制：${f.size} 字节，$n 个音视频 Tag，最后时间戳 ${last}ms，连接 $conns 次")
        s.stop(0)
    }
}
