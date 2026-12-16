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
    private lateinit var app: YunsuoApp
    private var syncedRules = -1

    /** 必须在主线程、主进程调用。 */
    fun create(app: YunsuoApp): GeckoRuntime {
        this.app = app
        val s = app.settings.value
        val cb = ContentBlocking.Settings.Builder()
            .antiTracking(if (s.strictTracking) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
            .enhancedTrackingProtectionLevel(if (s.strictTracking) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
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
        // 从扩展页安装火狐插件：用户已经在我们的界面里确认过，这里直接同意（不授予隐身权限）
        runtime.webExtensionController.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<WebExtension.PermissionPromptResponse> =
                GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, false, false))
            override fun onUpdatePrompt(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()
            override fun onOptionalPrompt(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()
        }
        AdBlock.onChanged = { main.post { syncRules() } }
        AdBlock.configure(s.adultAdBlock, s.adCustomRules)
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
        AdBlock.configure(s.adultAdBlock, s.adCustomRules)
        syncCfg(); syncPage()
    }

    val ready get() = ::runtime.isInitialized

    fun isMainProcess(ctx: Context): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
        else runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n') }.getOrNull()
        return name == null || name == ctx.packageName
    }
}
