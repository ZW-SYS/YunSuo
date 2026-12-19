package com.cranecloud.yunsuo.engine

import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class HttpStatusException(val code: Int, msg: String) : IOException(msg)
class ThrottledException(val code: Int) : IOException("服务器限制连接 ($code)")
class RangeIgnoredException : IOException("服务器忽略了分段请求")

/** 按设置缓存 OkHttpClient；代理 / 协议 / 超时变了才重建。 */
class HttpClients {
    private var key: Any? = null
    private var client: OkHttpClient? = null

    @Synchronized
    fun get(s: EngineSettings): OkHttpClient {
        val k = listOf(s.forceHttp11, s.proxy, s.connectTimeoutMs, s.stallTimeoutMs, s.trustAllCerts)
        client?.let { if (k == key) return it }
        val b = OkHttpClient.Builder()
            // 每个线程一条独立 TCP 连接；池子要够 32 线程 × 多任务复用
            .connectionPool(ConnectionPool(128, 5, TimeUnit.MINUTES))
            .dispatcher(Dispatcher().apply { maxRequests = 512; maxRequestsPerHost = 256 })
            .connectTimeout(s.connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(s.stallTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(s.connectTimeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(true).followSslRedirects(true)
            .retryOnConnectionFailure(true)
        // HTTP/2 会把所有分段塞进同一条 TCP 连接，多线程就失去意义，默认强制 HTTP/1.1
        if (s.forceHttp11) b.protocols(listOf(Protocol.HTTP_1_1))
        val p = s.proxy
        if (p.type != ProxyType.NONE && p.host.isNotBlank() && p.port > 0) {
            val type = if (p.type == ProxyType.SOCKS) Proxy.Type.SOCKS else Proxy.Type.HTTP
            b.proxy(Proxy(type, InetSocketAddress.createUnresolved(p.host, p.port)))
            if (p.user.isNotBlank()) {
                if (p.type == ProxyType.HTTP) {
                    b.proxyAuthenticator(Authenticator { _, resp ->
                        if (resp.request.header("Proxy-Authorization") != null) null
                        else resp.request.newBuilder().header("Proxy-Authorization", Credentials.basic(p.user, p.password)).build()
                    })
                } else {
                    java.net.Authenticator.setDefault(object : java.net.Authenticator() {
                        override fun getPasswordAuthentication() = PasswordAuthentication(p.user, p.password.toCharArray())
                    })
                }
            }
        }
        if (s.trustAllCerts) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), SecureRandom()) }
            b.sslSocketFactory(ctx.socketFactory, tm).hostnameVerifier { _, _ -> true }
        }
        return b.build().also { client = it; key = k }
    }
}

object Http {
    fun request(url: String, headers: Map<String, String>, s: EngineSettings): Request.Builder {
        val b = Request.Builder().url(url)
        // 分段下载必须拿原始字节，不能让 OkHttp 透明 gzip
        b.header("Accept-Encoding", "identity")
        b.header("User-Agent", s.userAgent)
        b.header("Accept", "*/*")
        headers.forEach { (k, v) -> if (k.isNotBlank()) b.header(k.trim(), v.trim()) }
        // URL 里的 user:pass@ → Basic 认证（支持无密码）
        runCatching {
            val u = java.net.URI(url)
            val ui = u.rawUserInfo
            if (!ui.isNullOrEmpty() && headers.keys.none { it.equals("Authorization", true) }) {
                val user = URLDecoder.decode(ui.substringBefore(':'), "UTF-8")
                val pass = URLDecoder.decode(ui.substringAfter(':', ""), "UTF-8")
                b.header("Authorization", Credentials.basic(user, pass))
            }
        }
        return b
    }

    /** 探测：用 Range: bytes=0- 看服务器是否支持分段、文件大小与文件名。 */
    fun probe(client: OkHttpClient, url: String, headers: Map<String, String>, s: EngineSettings): ProbeResult {
        val req = request(url, headers, s).header("Range", "bytes=0-").get().build()
        client.newCall(req).execute().use { r ->
            if (r.code == 429 || r.code == 503) throw ThrottledException(r.code)
            if (!r.isSuccessful) throw HttpStatusException(r.code, "HTTP ${r.code}")
            val finalUrl = r.request.url.toString()
            var size = -1L
            var resumable = false
            if (r.code == 206) {
                val total = parseContentRangeTotal(r.header("Content-Range"))
                if (total > 0) { size = total; resumable = true }
            }
            if (size < 0) size = r.header("Content-Length")?.toLongOrNull() ?: -1
            val mime = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            val name = sanitizeFileName(fileNameFrom(r, finalUrl, url, mime))
            return ProbeResult(
                finalUrl = finalUrl, size = size, resumable = resumable && size > 0, fileName = name, mime = mime,
                etag = r.header("ETag"), lastModified = r.header("Last-Modified"),
                httpVersion = r.protocol.toString(),
                live = Live.looks(finalUrl, mime, size, resumable && size > 0),
            )
        }
    }

    fun parseContentRangeTotal(h: String?): Long {
        if (h == null) return -1
        return h.substringAfter('/', "").trim().toLongOrNull() ?: -1
    }

    fun parseContentRangeStart(h: String?): Long {
        if (h == null) return -1
        return h.substringAfter("bytes", "").trim().substringBefore('-').trim().toLongOrNull() ?: -1
    }

    private fun fileNameFrom(r: Response, finalUrl: String, origUrl: String, mime: String?): String {
        contentDispositionName(r.header("Content-Disposition"))?.let { if (it.isNotBlank()) return it }
        val fromUrl = nameFromUrl(finalUrl).ifBlank { nameFromUrl(origUrl) }
        var n = fromUrl.ifBlank { "download" }
        if (!n.contains('.') && mime != null) MIME_EXT[mime]?.let { n = "$n.$it" }
        return n
    }

    fun contentDispositionName(cd: String?): String? {
        if (cd == null) return null
        Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            val cs = m.groupValues[1].ifBlank { "UTF-8" }
            return runCatching { URLDecoder.decode(m.groupValues[2].trim().trim('"'), cs) }.getOrNull()
        }
        Regex("filename\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            return fixLatin1(m.groupValues[1])
        }
        Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            return fixLatin1(m.groupValues[1].trim())
        }
        return null
    }

    /** 很多国内服务器把 UTF-8 文件名直接塞进头里，OkHttp 按 Latin-1 读出来就乱码了。 */
    private fun fixLatin1(s: String): String {
        if (s.all { it.code < 128 }) return runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
        if (s.any { it.code > 255 }) return s
        return runCatching {
            val bytes = s.toByteArray(Charsets.ISO_8859_1)
            val dec = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            dec
        }.getOrDefault(s)
    }

    fun nameFromUrl(url: String): String = runCatching {
        val path = java.net.URI(url).rawPath ?: return ""
        URLDecoder.decode(path.substringAfterLast('/').replace("+", "%2B"), "UTF-8")
    }.getOrDefault("")

    fun sanitizeFileName(n: String): String {
        val s = n.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.')
        val c = if (s.length > 180) s.take(120) + "…" + s.takeLast(40) else s
        return c.ifBlank { "download" }
    }

    val MIME_EXT = mapOf(
        "application/zip" to "zip", "application/pdf" to "pdf", "application/vnd.android.package-archive" to "apk",
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv", "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a", "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif",
        "application/x-7z-compressed" to "7z", "application/x-rar-compressed" to "rar", "application/vnd.rar" to "rar",
        "application/gzip" to "gz", "application/x-bittorrent" to "torrent", "text/plain" to "txt",
        "application/x-iso9660-image" to "iso", "application/json" to "json", "text/html" to "html",
    )
}
