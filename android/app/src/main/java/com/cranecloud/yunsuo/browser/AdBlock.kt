package com.cranecloud.yunsuo.browser

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 域名级广告拦截。
 * 规则来源：内置常见广告/统计域名 + 订阅（支持 hosts「0.0.0.0 域名」、纯域名、AdBlock「||域名^」和「@@||域名^」白名单）。
 * 匹配时从完整主机名逐级向上查父域名，所以 a.b.doubleclick.net 也会被拦。
 */
object AdBlock {
    private val BUILTIN: Set<String> = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com", "pagead2.googlesyndication.com",
        "google-analytics.com", "googletagservices.com", "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "criteo.net",
        "scorecardresearch.com", "amazon-adsystem.com", "adsrvr.org", "pubmatic.com", "rubiconproject.com", "openx.net",
        "moatads.com", "quantserve.com", "zedo.com", "popads.net", "popcash.net", "propellerads.com", "exoclick.com",
        "juicyads.com", "adsterra.com", "mgid.com", "revcontent.com", "bidswitch.net", "smartadserver.com", "yieldmo.com",
        "pos.baidu.com", "cpro.baidu.com", "cbjs.baidu.com", "hm.baidu.com", "eiv.baidu.com", "mobads.baidu.com",
        "cnzz.com", "umeng.com", "tanx.com", "mmstat.com", "alimama.com", "atm.youku.com", "ad.qq.com", "gdt.qq.com",
        "e.qq.com", "pgdt.ugdtimg.com", "adsmind.gdtimg.com", "pangolin-sdk-toutiao.com", "pangolin.snssdk.com",
        "ad.toutiao.com", "union.baidu.com", "adm.ifeng.com", "ad.sina.com.cn", "sax.sina.com.cn", "adx.xiaomi.com",
        "ad.xiaomi.com", "union.meizu.com", "ads.oppomobile.com", "adsfs.oppomobile.com", "iadsdk.apple.com",
        "51.la", "51yes.com", "irs01.com", "miaozhen.com", "admaster.com.cn", "doubleverify.com", "adform.net",
    )
    @Volatile private var block: Set<String> = BUILTIN
    @Volatile private var allow: Set<String> = emptySet()
    /** 订阅解析结果（缓存，组合规则时用） */
    @Volatile private var subBlock: Set<String> = emptySet()
    @Volatile private var subAllow: Set<String> = emptySet()
    /** 内置「成人网站弹窗广告」规则组开关、自定义规则 */
    @Volatile var adultEnabled = true; private set
    /** 内置「追踪器拦截」规则组（来自 Obscura，Apache-2.0，见 assets/adblock） */
    @Volatile var trackerEnabled = true; private set
    @Volatile private var trackers: Set<String>? = null
    const val TRACKER_ASSET = "adblock/obscura-trackers.txt"
    @Volatile private var custom = ""
    private val loading = AtomicBoolean(false)
    @Volatile var ruleCount = BUILTIN.size; private set
    @Volatile var lastUpdate = 0L; private set
    /** 规则每变一次加一，浏览器扩展据此重新同步 */
    @Volatile var version = 0; private set
    var onChanged: (() -> Unit)? = null

    val builtinCount get() = BUILTIN.size
    val adultCount get() = AdultAds.DOMAINS.size
    val subCount get() = subBlock.size
    val trackerCount get() = trackers?.size ?: 3520

    /** 读打包在 APK 里的追踪器域名列表（一行一个，# 开头是注释） */
    fun loadTrackers(ctx: Context): Set<String> = trackers ?: runCatching {
        ctx.assets.open(TRACKER_ASSET).bufferedReader().useLines { ls ->
            ls.map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toHashSet()
        }
    }.getOrDefault(emptySet()).also { if (it.isNotEmpty()) trackers = it }

    /** 设置变了：成人规则组 / 追踪器规则组开关、自定义规则。 */
    fun configure(adult: Boolean, customRules: String, tracker: Boolean = trackerEnabled, ctx: Context? = null) {
        val fresh = tracker && trackers == null && ctx != null && loadTrackers(ctx).isNotEmpty()
        if (!fresh && adult == adultEnabled && customRules == custom && tracker == trackerEnabled) return
        adultEnabled = adult; custom = customRules; trackerEnabled = tracker
        rebuild()
    }

    /** 给浏览器扩展的快照：拦截集合、放行集合。 */
    fun snapshot(): Pair<Set<String>, Set<String>> = block to allow

    @Synchronized
    private fun rebuild() {
        val b = HashSet<String>(BUILTIN); val a = HashSet<String>()
        if (adultEnabled) b += AdultAds.DOMAINS
        if (trackerEnabled) trackers?.let { b += it }
        b += subBlock; a += subAllow
        custom.lines().forEach { parseLine(it, b, a) }
        block = b; allow = a; ruleCount = b.size
        version++
        onChanged?.invoke()
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "adblock").apply { mkdirs() }

    /** 读本地缓存；超过 7 天或从没下过就在后台更新订阅。 */
    @Volatile private var inited = false
    fun init(ctx: Context, subs: String) {
        if (inited) return
        if (!loading.compareAndSet(false, true)) return
        inited = true
        Thread {
            try {
                loadLocal(ctx)
                val stale = System.currentTimeMillis() - lastUpdate > 7L * 24 * 3600_000
                if (stale) update(ctx, subs)
            } finally { loading.set(false) }
        }.apply { isDaemon = true; name = "adblock" }.start()
    }

    private fun loadLocal(ctx: Context) {
        val b = HashSet<String>(); val a = HashSet<String>()
        val files = dir(ctx).listFiles { f -> f.name.endsWith(".txt") }.orEmpty()
        files.forEach { f -> runCatching { f.bufferedReader().useLines { ls -> ls.forEach { parseLine(it, b, a) } } } }
        subBlock = b; subAllow = a
        lastUpdate = files.maxOfOrNull { it.lastModified() } ?: 0L
        rebuild()
    }

    /** 下载全部订阅并重新加载。返回成功的条数。 */
    fun update(ctx: Context, subs: String): Int {
        val urls = subs.lines().map { it.trim() }.filter { it.startsWith("http") }
        val d = dir(ctx)
        val keep = HashSet<String>()
        var ok = 0
        urls.forEach { u ->
            val name = "sub_" + Integer.toHexString(u.hashCode()) + ".txt"
            keep += name
            runCatching {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) YunSuo")
                if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
                val tmp = File(d, "$name.part")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(File(d, name)); ok++
            }
        }
        d.listFiles().orEmpty().filter { it.name.startsWith("sub_") && it.name !in keep }.forEach { it.delete() }
        loadLocal(ctx)
        if (ok > 0) lastUpdate = System.currentTimeMillis()
        return ok
    }

    fun refreshAsync(ctx: Context, subs: String, done: (Int) -> Unit) {
        Thread { done(runCatching { update(ctx, subs) }.getOrDefault(0)) }.apply { isDaemon = true }.start()
    }

    internal fun parseLine(raw: String, b: MutableSet<String>, a: MutableSet<String>) {
        var l = raw.trim()
        if (l.isEmpty() || l[0] == '!' || l[0] == '#' || l[0] == '[') return
        var target = b
        if (l.startsWith("@@")) { target = a; l = l.substring(2) }
        when {
            l.startsWith("||") -> {
                val end = l.indexOfFirst { it == '^' || it == '/' || it == '$' }
                // 只收纯域名规则（带路径的规则不在域名级处理）
                if (end > 0 && l[end] == '^' && (end == l.length - 1 || l.substring(end + 1).startsWith("$"))) {
                    if (end < l.length - 1 && target === b) {
                        val opts = l.substring(end + 2)
                        if (opts.isNotEmpty() && !opts.split(',').all { it in GENERIC_OPTS }) return
                    }
                    target.add(l.substring(2, end).lowercase())
                } else if (end < 0) target.add(l.substring(2).lowercase())
            }
            target === a -> return
            else -> {
                val parts = l.split(' ', '\t').filter { it.isNotEmpty() }
                val host = when {
                    parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::") -> parts[1]
                    parts.size == 1 && '.' in parts[0] && parts[0].all { it.isLetterOrDigit() || it == '.' || it == '-' } -> parts[0]
                    else -> return
                }
                if (host != "localhost" && host != "0.0.0.0") b += host.lowercase()
            }
        }
    }

    fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        val b = block; val a = allow
        while (true) {
            if (h in a) return false
            if (h in b) return true
            val i = h.indexOf('.')
            if (i < 0 || h.indexOf('.', i + 1) < 0) return false
            h = h.substring(i + 1)
        }
    }

    private val GENERIC_OPTS = setOf("third-party", "3p", "important", "all", "document", "popup", "script", "image", "xmlhttprequest", "subdocument")

}
