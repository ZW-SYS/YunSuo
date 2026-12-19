package com.cranecloud.yunsuo.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.cranecloud.yunsuo.YunsuoApp
import com.cranecloud.yunsuo.data.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 内置扩展后台发来的、与某个标签有关的事件 */
interface ExtensionListener {
    fun onBlocked(tabId: Int, count: Int)
    fun onMedia(tabId: Int, url: String, type: String, size: Long)
}

/**
 * GeckoRuntime 全局单例（由 YunsuoApp 懒创建）+ 内置扩展 yunsuo-ext 的后台通道。
 * 广告规则仍由 AdBlock.kt 维护，这里只负责把规则 / 白名单 / 开关同步给扩展。
 */
object Gecko {
    const val EXT_ID = "yunsuo@cranecloud.com"
    const val EXT_URL = "resource://android/assets/yunsuo-ext/"
    const val NATIVE_APP = "yunsuo"
    private const val TAG = "YunSuoGecko"

    lateinit var runtime: GeckoRuntime; private set
    @Volatile var ext: WebExtension? = null; private set
    private var bgPort: WebExtension.Port? = null
    private val main = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
    private val seq = AtomicInteger(1)
    private val extWaiters = ArrayList<(WebExtension) -> Unit>()
    var listener: ExtensionListener? = null
    /** 浏览器界面提供的安装确认框（返回用户是否同意） */
    var installPromptUi: ((String) -> GeckoResult<Boolean>)? = null
    private lateinit var app: YunsuoApp
    private var syncedRules = -1

    /** 必须在主线程、主进程调用。 */
    fun create(app: YunsuoApp): GeckoRuntime {
        this.app = app
        val s = app.settings.value
        val cb = ContentBlocking.Settings.Builder()
            .antiTracking(if (s.strictTracking) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
            .enhancedTrackingProtectionLevel(if (s.strictTracking) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
            .queryParameterStrippingEnabled(s.stripParams)
            .queryParameterStrippingPrivateBrowsingEnabled(s.stripParams)
            .queryParameterStrippingStripList(*STRIP_PARAMS)
            .build()
        val rs = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(false)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .forceUserScalableEnabled(true)
            .loginAutofillEnabled(false)
            .automaticFontSizeAdjustment(false)
            .fontSizeFactor(s.textZoom / 100f)
            .preferredColorScheme(if (s.webDark) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM)
            .globalPrivacyControlEnabled(s.gpc)
            .allowInsecureConnections(if (s.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL)
            .contentBlocking(cb)
            .build()
        runtime = GeckoRuntime.create(app, rs)
        applyDoh(s)
        // 火狐扩展安装的权限确认。云梭自己的安装流程（ExtInstaller）已经弹过确认框，这里直接放行；
        // 其他来源（例如网页触发的安装）弹确认框列出扩展名和权限。不授予隐身权限。
        runtime.webExtensionController.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<WebExtension.PermissionPromptResponse> =
                ExtInstaller.onInstallPrompt(extension, permissions, origins, data, installPromptUi).map { ok -> WebExtension.PermissionPromptResponse(ok == true, false, false) }
            override fun onUpdatePrompt(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()
            override fun onOptionalPrompt(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()
        }
        applyFingerprint(s)
        AdBlock.onChanged = { main.post { syncRules() } }
        AdBlock.configure(s.adultAdBlock, s.adCustomRules, s.trackerBlock, app)
        AdBlock.init(app, s.adSubs)
        runtime.webExtensionController.ensureBuiltIn(EXT_URL, EXT_ID).accept({ e ->
            if (e == null) return@accept
            ext = e
            e.setMessageDelegate(bgDelegate, NATIVE_APP)
            runtime.webExtensionController.setAllowedInPrivateBrowsing(e, true).accept({ ok -> if (ok != null) ext = ok }, {})
            val ws = synchronized(extWaiters) { extWaiters.toList().also { extWaiters.clear() } }
            ws.forEach { it(e) }
        }, { err -> Log.e(TAG, "内置扩展安装失败", err) })
        return runtime
    }

    /** 扩展就绪后回调（已就绪则立即回调）。主线程。 */
    fun withExt(f: (WebExtension) -> Unit) {
        ext?.let { f(it); return }
        synchronized(extWaiters) { extWaiters += f }
    }

    private val bgDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            bgPort = port
            port.setDelegate(portDelegate)
            syncedRules = -1
            syncAll()
        }
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val m = message as? JSONObject ?: return
            when (m.optString("t")) {
                "ready" -> { syncedRules = -1; syncAll() }
                "blocked" -> listener?.onBlocked(m.optInt("tabId", -1), m.optInt("n", 1))
                "media" -> listener?.onMedia(m.optInt("tabId", -1), m.optString("url"), m.optString("type"), m.optLong("size", -1))
                "res" -> pending.remove(m.optInt("id"))?.complete(m.optJSONObject("data"))
                "log" -> Log.i(TAG, m.optString("msg"))
            }
        }
        override fun onDisconnect(port: WebExtension.Port) { if (bgPort === port) bgPort = null }
    }

    private fun post(o: JSONObject) { main.post { runCatching { bgPort?.postMessage(o) } } }

    fun syncAll() {
        syncCfg(); syncWhite(); syncPage(); syncRules()
    }

    /** 拦截规则较多（订阅可能十几万条），在后台线程拼 JSON，分块发送。 */
    fun syncRules() {
        if (bgPort == null) return
        val v = AdBlock.version
        if (v == syncedRules) return
        syncedRules = v
        Thread {
            val (b, a) = AdBlock.snapshot()
            val chunks = b.toList().chunked(20000).ifEmpty { listOf(emptyList()) }
            chunks.forEachIndexed { i, part ->
                val o = JSONObject().put("t", "rules").put("reset", i == 0).put("block", JSONArray(part))
                if (i == 0) o.put("allow", JSONArray(a.toList()))
                post(o)
            }
        }.apply { isDaemon = true; name = "ys-rules" }.start()
    }

    fun syncWhite() {
        val list = app.browserStore.whitelist.toList()
        post(JSONObject().put("t", "white").put("list", JSONArray(list)))
    }

    fun syncCfg() {
        val s = app.settings.value
        post(JSONObject().put("t", "cfg").put("cfg", JSONObject().put("adblock", s.adBlock).put("sniff", s.sniffMedia)))
    }

    /** 页面脚本（document_start）配置：成人弹窗防护、强制长按、强制暗色、元素隐藏规则 */
    fun syncPage() {
        val s = app.settings.value
        val hide = JSONObject()
        app.browserStore.hideRules.forEach { (k, v) -> hide.put(k, JSONArray(v)) }
        val page = JSONObject()
            .put("adult", if (s.adBlock && s.adultAdBlock) JSONArray(AdultAds.DOMAINS) else JSONObject.NULL)
            .put("forceMenu", s.forceContextMenu)
            .put("dark", s.webDark)
            .put("hide", hide)
            .put("antiFp", s.antiFingerprint)
        post(JSONObject().put("t", "page").put("page", page))
    }

    /** 向扩展后台发请求并等结果。 */
    suspend fun request(op: String, timeoutMs: Long = 2500, fill: JSONObject.() -> Unit = {}): JSONObject? {
        if (bgPort == null) return null
        val id = seq.getAndIncrement()
        val d = CompletableDeferred<JSONObject?>()
        pending[id] = d
        post(JSONObject().put("t", "req").put("id", id).put("op", op).apply(fill))
        return withTimeoutOrNull(timeoutMs) { d.await() }.also { pending.remove(id) }
    }

    /** 下载时取这个地址真正用过的 Cookie / Referer / UA */
    suspend fun headersFor(url: String, private: Boolean): JSONObject? =
        request("headers") { put("url", url); put("private", private) }

    /** 常见追踪参数（DuckDuckGo / Brave 的去参数列表里最常见的部分） */
    val STRIP_PARAMS = arrayOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_name",
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "igshid", "mc_eid", "mc_cid",
        "_hsenc", "_hsmi", "mkt_tok", "oly_anon_id", "oly_enc_id", "vero_id", "rb_clickid", "s_cid", "ttclid",
        "spm", "scm", "share_token", "share_source", "share_medium", "share_plat", "share_session_id", "share_tag",
        "share_from", "from_spmid", "timestamp_share", "unique_k", "is_copy_url", "is_from_webapp", "sender_device",
        "xsec_source", "app_platform", "ug_source", "from_source",
    )

    val DOH = mapOf(
        "ali" to "https://dns.alidns.com/dns-query",
        "tencent" to "https://doh.pub/dns-query",
        "cloudflare" to "https://cloudflare-dns.com/dns-query",
        "google" to "https://dns.google/dns-query",
    )

    /** DoH：模式 2 = 先走加密 DNS，失败回落系统 DNS（国内网络更稳）；5 = 关闭 */
    private fun applyDoh(s: AppSettings) {
        val r = runtime.settings
        val uri = DOH[s.doh]
        runCatching {
            if (uri == null) r.setTrustedRecursiveResolverMode(5)
            else { r.setTrustedRecursiveResolverUri(uri); r.setTrustedRecursiveResolverMode(2) }
        }.onFailure { Log.w(TAG, "DoH 设置失败", it) }
    }

    /** 运行时可改的设置：暗色、文字缩放、GPC、仅 HTTPS、跟踪保护、JavaScript */
    fun applySettings(s: AppSettings) {
        if (!::runtime.isInitialized) return
        val r = runtime.settings
        r.setPreferredColorScheme(if (s.webDark) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM)
        r.setFontSizeFactor(s.textZoom / 100f)
        r.setGlobalPrivacyControl(s.gpc)
        r.setAllowInsecureConnections(if (s.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL)
        r.contentBlocking.setAntiTracking(if (s.strictTracking) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
        r.contentBlocking.setEnhancedTrackingProtectionLevel(if (s.strictTracking) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
        r.contentBlocking.setQueryParameterStrippingEnabled(s.stripParams)
        r.contentBlocking.setQueryParameterStrippingPrivateBrowsingEnabled(s.stripParams)
        applyDoh(s)
        applyFingerprint(s)
        AdBlock.configure(s.adultAdBlock, s.adCustomRules, s.trackerBlock, app)
        syncCfg(); syncPage()
    }

    /**
     * 防指纹：GeckoView 162 的 Fingerprinting Protection（FPP）。开启时把全部防护目标打开（≈ resistFingerprinting），
     * 但保留本地时区和深色模式偏好，避免网页时间显示错乱。关闭时恢复 Gecko 默认（只在无痕里开基础防护）。
     */
    private fun applyFingerprint(s: AppSettings) {
        val r = runtime.settings
        runCatching {
            if (s.antiFingerprint) {
                r.setFingerprintingProtection(true)
                r.setFingerprintingProtectionPrivateBrowsing(true)
                r.setFingerprintingProtectionOverrides("+AllTargets,-JSDateTimeUTC,-CSSPrefersColorScheme")
            } else {
                r.setFingerprintingProtection(false)
                r.setFingerprintingProtectionPrivateBrowsing(true)
                r.setFingerprintingProtectionOverrides("")
            }
        }.onFailure { Log.w(TAG, "防指纹设置失败", it) }
    }

    /** 关掉最后一个无痕标签时：让扩展删掉无痕 Cookie 容器里剩下的 Cookie（Gecko 也会在无痕会话全部关闭后自己清） */
    fun clearPrivateCookies() { post(JSONObject().put("t", "clearPrivate")) }

    val ready get() = ::runtime.isInitialized

    fun isMainProcess(ctx: Context): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
        else runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n') }.getOrNull()
        return name == null || name == ctx.packageName
    }
}
