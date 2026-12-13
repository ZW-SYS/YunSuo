package com.cranecloud.yunsuo.engine

import com.sun.net.httpserver.HttpServer
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/** m3u8（AES-128）、DASH SegmentTemplate、批量展开、抓取器。 */
class MediaTest {
    companion object {
        const val N = 40
        lateinit var segs: List<ByteArray>
        lateinit var server: HttpServer
        val key = ByteArray(16) { (it * 7 + 3).toByte() }
        var port = 0

        private fun enc(b: ByteArray, seq: Int): ByteArray {
            val iv = ByteArray(16).also { it[15] = seq.toByte() }
            return Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(b)
        }

        @BeforeClass @JvmStatic fun setup() {
            val r = Random(7)
            segs = List(N) { r.nextBytes(50_000 + r.nextInt(30_000)) }
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 100)
            server.executor = Executors.newCachedThreadPool()
            server.createContext("/") { ex ->
                val p = ex.requestURI.path
                val body: ByteArray = when {
                    p == "/master.m3u8" -> """
                        #EXTM3U
                        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
                        low/index.m3u8
                        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
                        hi/index.m3u8
                    """.trimIndent().toByteArray()
                    p.endsWith("/index.m3u8") -> buildString {
                        append("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n")
                        append("#EXT-X-KEY:METHOD=AES-128,URI=\"/key.bin\"\n")
                        for (i in 0 until N) append("#EXTINF:4.0,\nseg$i.ts\n")
                        append("#EXT-X-ENDLIST\n")
                    }.toByteArray()
                    p == "/key.bin" -> key
                    p.matches(Regex(".*/seg\\d+\\.ts")) -> { val i = p.substringAfterLast("seg").removeSuffix(".ts").toInt(); enc(segs[i], i) }
                    p == "/v.mpd" -> """
                        <?xml version="1.0"?>
                        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT40S">
                          <Period>
                            <AdaptationSet mimeType="video/mp4">
                              <SegmentTemplate timescale="1000" duration="4000" startNumber="1" initialization="d/${'$'}RepresentationID${'$'}/init.mp4" media="d/${'$'}RepresentationID${'$'}/${'$'}Number%03d${'$'}.m4s"/>
                              <Representation id="v720" bandwidth="2000000" width="1280" height="720"/>
                              <Representation id="v360" bandwidth="600000" width="640" height="360"/>
                            </AdaptationSet>
                            <AdaptationSet mimeType="audio/mp4">
                              <Representation id="a1" bandwidth="128000">
                                <SegmentTemplate timescale="1000" initialization="d/a1/init.mp4" media="d/a1/${'$'}Time${'$'}.m4s">
                                  <SegmentTimeline><S t="0" d="4000" r="9"/></SegmentTimeline>
                                </SegmentTemplate>
                              </Representation>
                            </AdaptationSet>
                          </Period>
                        </MPD>
                    """.trimIndent().toByteArray()
                    p.startsWith("/d/") -> p.toByteArray()
                    p == "/page.html" -> """<html><a href="files/a.zip">a</a><a href='sub.html'>s</a><img src="/img/x.jpg"><a href="#top">t</a></html>""".toByteArray()
                    p == "/sub.html" -> """<a href="files/b.zip">b</a><a href="files/c.pdf">c</a>""".toByteArray()
                    else -> { ex.sendResponseHeaders(404, -1); ex.close(); return@createContext }
                }
                ex.responseHeaders.add("Content-Type", if (p.endsWith(".html")) "text/html" else "application/octet-stream")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
            port = server.address.port
        }

        @AfterClass @JvmStatic fun down() { server.stop(0) }
    }

    private val env = EngineEnv(EngineSettings(threads = 8, retryDelayMs = 200))

    @Test fun hlsInspectAndAesDownload() {
        val info = MediaParser.inspect(env.client(), "http://127.0.0.1:$port/master.m3u8", emptyMap(), env.settings)
        assertEquals(2, info.variants.size)
        assertEquals(720, info.variants[0].height)
        val dir = Files.createTempDirectory("ys-hls").toFile()
        val m = DownloadManager(TaskStore(File(dir, "store")), env)
        val id = m.add(NewDownload("http://127.0.0.1:$port/master.m3u8", "视频.mp4", dir.absolutePath, kind = TaskKind.MEDIA, mediaChoice = info.variants[0].choice))
        val t = waitDone(m, id)
        assertEquals(TaskStatus.COMPLETED, t.status)
        // JVM 下没有 muxer：TS 保留原样
        val f = File(dir, t.fileName)
        assertEquals("视频.ts", f.name)
        val expected = segs.fold(ByteArray(0)) { a, b -> a + b }
        assertArrayEquals(expected, f.readBytes())
        assertTrue(!File(dir, ".视频.mp4.yunsuo.d").exists())
        println("HLS AES 下载 OK，${f.length()} 字节，日志 ${m.logs(id).size} 行")
    }

    @Test fun dashTemplateAndTimeline() {
        val info = MediaParser.inspect(env.client(), "http://127.0.0.1:$port/v.mpd", emptyMap(), env.settings)
        assertEquals(listOf(720, 360), info.variants.map { it.height })
        val plan = MediaParser.buildPlan(env.client(), info.variants[0].choice, emptyMap(), env.settings)
        assertEquals(2, plan.tracks.size)
        assertEquals(10, plan.tracks[0].parts.size)
        assertTrue(plan.tracks[0].parts[0].url.endsWith("/d/v720/001.m4s"))
        assertTrue(plan.tracks[0].init!!.url.endsWith("/d/v720/init.mp4"))
        assertEquals(10, plan.tracks[1].parts.size)
        assertTrue(plan.tracks[1].parts[9].url.endsWith("/d/a1/36000.m4s"))
        // 无 muxer 时：视频为主文件，音频另存
        val dir = Files.createTempDirectory("ys-dash").toFile()
        val m = DownloadManager(TaskStore(File(dir, "store")), env)
        val id = m.add(NewDownload("http://127.0.0.1:$port/v.mpd", "片子.mp4", dir.absolutePath, kind = TaskKind.MEDIA, mediaChoice = info.variants[0].choice))
        val t = waitDone(m, id)
        assertEquals(TaskStatus.COMPLETED, t.status)
        assertTrue(File(dir, "片子.mp4").readText().startsWith("/d/v720/init.mp4/d/v720/001.m4s"))
        assertTrue(File(dir, "片子.audio.m4a").exists())
    }

    @Test fun batchExpand() {
        assertEquals(listOf("a01.jpg", "a02.jpg", "a03.jpg"), Batch.expand("a[01-03].jpg"))
        assertEquals(listOf("x/a1", "x/a2", "x/b1", "x/b2"), Batch.expand("x/[a-b][1-2]"))
        assertEquals(listOf("0", "5", "10"), Batch.expand("[0-10:5]"))
        assertEquals(listOf("p/red", "p/blue"), Batch.expand("p/[red,blue]"))
        assertEquals(listOf("i007.png", "i008.png"), Batch.expandStar("i*.png", "7", "8", 3))
    }

    @Test fun grabber() {
        val found = ArrayList<Grabber.Found>()
        Grabber(env.client(), env.settings).crawl("http://127.0.0.1:$port/page.html", Grabber.Options(depth = 1, extensions = setOf("zip", "pdf")), { _, _, _ -> }) { synchronized(found) { found += it } }
        assertEquals(setOf("a.zip", "b.zip", "c.pdf"), found.map { it.name }.toSet())
        assertEquals("x_1.mp4", RenameRules.apply("x 1.mp4", RenameRules.parse("\\s+ => _")))
    }

    private fun waitDone(m: DownloadManager, id: String): DownloadTask {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) {
            val t = m.task(id)!!
            if (t.status == TaskStatus.COMPLETED || t.status == TaskStatus.FAILED) { if (t.status == TaskStatus.FAILED) println(m.logs(id).joinToString("\n")); return t }
            Thread.sleep(100)
        }
        error("超时：" + m.logs(id).joinToString("\n"))
    }
}
