package com.cranecloud.yunsuo.engine

import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 批量下载地址展开。
 *  - 方括号：img[1-100].jpg、img[001-100].jpg（补零）、[a-z]、[A-Z]、[0-100:5]（步长）、[x,y,z]（列举）；可多个组合。
 *  - 星号（1DM 风格）：http://x/图*.jpg 配合 from / to / 位数，用 [expandStar]。
 */
object Batch {
    const val MAX = 10_000

    private val BRACKET = Regex("\\[([^\\[\\]]+)]")

    fun expand(pattern: String): List<String> {
        val m = BRACKET.find(pattern) ?: return listOf(pattern)
        val values = range(m.groupValues[1]) ?: return listOf(pattern)
        val prefix = pattern.substring(0, m.range.first)
        val rest = pattern.substring(m.range.last + 1)
        val tails = expand(rest)
        val out = ArrayList<String>()
        for (v in values) for (t in tails) { out += prefix + v + t; if (out.size >= MAX) return out }
        return out
    }

    private fun range(spec: String): List<String>? {
        if (',' in spec && '-' !in spec) return spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val step = spec.substringAfter(':', "1").toIntOrNull()?.coerceAtLeast(1) ?: 1
        val body = spec.substringBefore(':')
        val a = body.substringBefore('-', ""); val b = body.substringAfter('-', "")
        if (a.isEmpty() || b.isEmpty()) return null
        a.toLongOrNull()?.let { from ->
            val to = b.toLongOrNull() ?: return null
            val width = if (a.length > 1 && a.startsWith('0') || b.length > 1 && b.startsWith('0')) maxOf(a.length, b.length) else 0
            val seq = if (from <= to) (from..to step step.toLong()) else (from downTo to step step.toLong())
            return seq.take(MAX).map { if (width > 0) it.toString().padStart(width, '0') else it.toString() }
        }
        if (a.length == 1 && b.length == 1 && a[0].isLetter() && b[0].isLetter()) {
            val (x, y) = a[0] to b[0]
            val seq = if (x <= y) (x..y step step) else (x downTo y step step)
            return seq.map { it.toString() }
        }
        return null
    }

    /** 1DM 风格：把地址里的 * 替换成 from..to（数字补零到 width 位，或字母）。 */
    fun expandStar(pattern: String, from: String, to: String, width: Int = 0, step: Int = 1): List<String> {
        if ('*' !in pattern) return listOf(pattern)
        val f = from.trim(); val t = to.trim()
        val spec = if (width > 0 && f.all(Char::isDigit)) "${f.padStart(width, '0')}-${t.padStart(width, '0')}:$step" else "$f-$t:$step"
        val values = range(spec) ?: return listOf(pattern)
        return values.map { pattern.replace("*", it) }
    }
}

/**
 * 网站抓取器（Grabber）：从起始页开始按层级爬，收集符合条件的文件链接。
 * 只做静态 HTML 解析（href / src / data-src / srcset / og:video 等）。
 */
class Grabber(private val client: OkHttpClient, private val settings: EngineSettings, private val headers: Map<String, String> = emptyMap()) {

    data class Options(
        val depth: Int = 1,
        val sameHost: Boolean = true,
        /** 扩展名过滤，空 = 不过滤（但会排除网页本身） */
        val extensions: Set<String> = emptySet(),
        /** 链接需匹配的正则（可空） */
        val include: Regex? = null,
        val exclude: Regex? = null,
        val maxPages: Int = 200,
        val threads: Int = 6,
    )

    data class Found(val url: String, val name: String, val ext: String, val page: String)

    private val cancelled = AtomicBoolean(false)
    fun cancel() = cancelled.set(true)

    private val LINK = Regex("""(?:href|src|data-src|data-original|data-url|content|poster)\s*=\s*["']([^"'<>\s]+)["']""", RegexOption.IGNORE_CASE)
    private val SRCSET = Regex("""srcset\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val PAGE_EXT = setOf("", "html", "htm", "php", "asp", "aspx", "jsp", "shtml", "xhtml", "cgi")
    private val SKIP_EXT = setOf("css", "js", "ico", "svg", "woff", "woff2", "ttf", "eot", "json", "xml")

    fun extOf(url: String): String = runCatching {
        val p = URI(url).path ?: ""
        val last = p.substringAfterLast('/')
        if ('.' in last) last.substringAfterLast('.').lowercase().take(8) else ""
    }.getOrDefault("")

    fun crawl(start: String, o: Options, onProgress: (pages: Int, found: Int, current: String) -> Unit, onFound: (Found) -> Unit) {
        cancelled.set(false)
        val startHost = runCatching { URI(start).host }.getOrNull()
        val seenPages = java.util.Collections.synchronizedSet(HashSet<String>())
        val seenFiles = java.util.Collections.synchronizedSet(HashSet<String>())
        var level = listOf(start)
        seenPages += start
        val pages = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(o.threads.coerceIn(1, 16))
        try {
            for (d in 0..o.depth) {
                if (level.isEmpty() || cancelled.get()) break
                val next = ConcurrentLinkedQueue<String>()
                val latch = java.util.concurrent.CountDownLatch(level.size)
                for (page in level) pool.execute {
                    try {
                        if (cancelled.get() || pages.get() >= o.maxPages) return@execute
                        val html = fetchHtml(page) ?: return@execute
                        val n = pages.incrementAndGet()
                        onProgress(n, seenFiles.size, page)
                        for (link in links(page, html)) {
                            val host = runCatching { URI(link).host }.getOrNull()
                            if (o.sameHost && host != null && startHost != null && !host.endsWith(startHost.removePrefix("www."))) {
                                // 外站文件仍然收，外站网页不爬
                                if (extOf(link) in PAGE_EXT) continue
                            }
                            if (o.exclude?.containsMatchIn(link) == true) continue
                            val ext = extOf(link)
                            val isPage = ext in PAGE_EXT
                            if (isPage) { if (d < o.depth && seenPages.add(link)) next += link; continue }
                            if (ext in SKIP_EXT && ext !in o.extensions) continue
                            if (o.extensions.isNotEmpty() && ext !in o.extensions) continue
                            if (o.include != null && !o.include.containsMatchIn(link)) continue
                            if (seenFiles.add(link)) onFound(Found(link, Http.nameFromUrl(link).ifBlank { link.substringAfterLast('/') }, ext, page))
                        }
                    } catch (_: Exception) {
                    } finally { latch.countDown() }
                }
                latch.await()
                level = next.toList()
            }
        } finally {
            pool.shutdownNow(); pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private fun fetchHtml(url: String): String? {
        val req = Http.request(url, headers, settings).removeHeader("Accept-Encoding").header("Accept", "text/html,*/*").get().build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val ct = r.header("Content-Type").orEmpty().lowercase()
            if (ct.isNotEmpty() && !ct.contains("html") && !ct.contains("xml") && !ct.contains("text")) return null
            val body = r.body ?: return null
            if (body.contentLength() > 8L shl 20) return null
            return body.string()
        }
    }

    fun links(base: String, html: String): List<String> {
        val out = LinkedHashSet<String>()
        fun add(raw: String) {
            val v = raw.trim().replace("&amp;", "&")
            if (v.isEmpty() || v.startsWith("#") || v.startsWith("javascript:", true) || v.startsWith("mailto:", true) || v.startsWith("data:", true)) return
            val abs = runCatching { URI(base).resolve(v.replace(" ", "%20")).toString() }.getOrNull() ?: return
            if (abs.startsWith("http://") || abs.startsWith("https://") || abs.startsWith("magnet:")) out += abs.substringBefore('#')
        }
        LINK.findAll(html).forEach { add(it.groupValues[1]) }
        SRCSET.findAll(html).forEach { m -> m.groupValues[1].split(',').forEach { add(it.trim().substringBefore(' ')) } }
        return out.toList()
    }
}

/** 下载完成后按规则重命名：每条规则「正则 => 替换」，依次套用到文件名上。 */
object RenameRules {
    fun parse(text: String): List<Pair<Regex, String>> = text.lines().mapNotNull { l ->
        val i = l.indexOf("=>")
        if (i <= 0) null else runCatching { Regex(l.substring(0, i).trim()) to l.substring(i + 2).trim() }.getOrNull()
    }

    fun apply(name: String, rules: List<Pair<Regex, String>>): String {
        var n = name
        rules.forEach { (r, rep) -> n = runCatching { r.replace(n, rep) }.getOrDefault(n) }
        return Http.sanitizeFileName(n)
    }
}
