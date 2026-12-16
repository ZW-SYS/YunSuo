package com.cranecloud.yunsuo.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.mutableStateMapOf
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 网站图标缓存：网页加载后内置扩展报告最佳 icon 地址；没有就用 https://域名/favicon.ico。
 * 存在 filesDir/favicons/<域名>.png，界面通过 [version] 感知更新。
 */
object Favicons {
    private lateinit var dir: File
    private val mem = LruCache<String, Bitmap>(120)
    private val io = Executors.newFixedThreadPool(3) { r -> Thread(r, "ys-favicon").apply { isDaemon = true } }
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, Long>()
    /** host → 版本号，图标下载好后 +1，Compose 读它来刷新 */
    val version = mutableStateMapOf<String, Int>()

    fun init(ctx: Context) { dir = File(ctx.filesDir, "favicons").apply { mkdirs() } }

    fun hostOf(url: String): String? = runCatching { Uri.parse(url).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") }.getOrNull()
    private fun file(host: String) = File(dir, host.replace(Regex("[^a-z0-9.-]"), "_") + ".png")

    /** 只读缓存（不会触发下载） */
    fun get(host: String): Bitmap? {
        mem.get(host)?.let { return it }
        val f = file(host)
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.path)?.also { mem.put(host, it) }
    }

    /** 缓存的图标小于 48px（多半是 favicon.ico） */
    fun small(pageUrl: String): Boolean = hostOf(pageUrl)?.let { h -> (get(h)?.width ?: 0) in 1 until 48 } == true

    /** 缓存里没有就去下载：先用页面报告的地址，再试 /favicon.ico */
    fun ensure(pageUrl: String, iconUrl: String? = null, force: Boolean = false) {
        val host = hostOf(pageUrl) ?: return
        if (!force && file(host).exists()) return
        if (!force && (failed[host] ?: 0) > System.currentTimeMillis() - 3600_000) return
        if (!inflight.add(host)) return
        io.execute {
            try {
                val origin = Uri.parse(pageUrl).let { "${it.scheme}://${it.host}" }
                val ok = listOfNotNull(iconUrl, "$origin/favicon.ico", "$origin/apple-touch-icon.png").distinct().any { fetch(host, it) }
                if (!ok) failed[host] = System.currentTimeMillis()
            } finally { inflight.remove(host) }
        }
    }

    private fun fetch(host: String, url: String): Boolean = runCatching {
        if (!url.startsWith("http")) return false
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile; rv:162.0) Gecko/162.0 Firefox/162.0")
        if (c.responseCode !in 200..299) return false
        val bytes = c.inputStream.use { it.readBytes() }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        if (bmp.width < 8) return false
        val scaled = if (bmp.width > 128) Bitmap.createScaledBitmap(bmp, 128, 128 * bmp.height / bmp.width, true) else bmp
        file(host).outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
        mem.put(host, scaled)
        android.os.Handler(android.os.Looper.getMainLooper()).post { version[host] = (version[host] ?: 0) + 1 }
        true
    }.getOrDefault(false)
}
