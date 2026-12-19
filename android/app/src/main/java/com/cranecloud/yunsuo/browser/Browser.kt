package com.cranecloud.yunsuo.browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.BasicSelectionActionDelegate
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 网页里发现的媒体地址 */
data class Sniffed(val url: String, val type: String, val referer: String?, val title: String, val size: Long = -1, val time: Long = System.currentTimeMillis())

/** 长按网页内容 */
data class LongPress(val link: String?, val image: String?, val media: String?, val linkText: String?, val tab: Tab)

/** 页内查找结果 */
data class FindState(val query: String, val current: Int, val total: Int)

class Tab(val id: Long, val incognito: Boolean, var session: GeckoSession) {
    var title by mutableStateOf("")
    var url by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var js by mutableStateOf(true)
    var secure by mutableStateOf(false)
    var blocked by mutableIntStateOf(0)
    var popupsBlocked by mutableIntStateOf(0)
    var crashed by mutableStateOf(false)
    var thumb by mutableStateOf<Bitmap?>(null)
    val media = mutableStateListOf<Sniffed>()
    /** 每个页面地址嗅探到的媒体（后退 / 前进从往返缓存恢复页面时不会重新请求，用这里的记录补回） */
    val mediaByPage = LinkedHashMap<String, List<Sniffed>>()
    /** 内置扩展里的标签 id（用来对应后台的拦截 / 嗅探事件） */
    @Volatile var extTabId = -1
    /** 内容脚本的通信口（每次换页面会重连） */
    var port: WebExtension.Port? = null
    /** 恢复标签时先不加载，切过来再加载 */
    var lazyUrl: String? = null
    var state: GeckoSession.SessionState? = null
    /** 网页翻译（Firefox 本地翻译引擎，参考 Fennec / IronFox）：识别出的网页语言、当前是否已翻译 */
    var docLang: String? = null
    var translated by mutableStateOf(false)
    var translating by mutableStateOf(false)
    val host get() = runCatching { Uri.parse(url).host }.getOrNull()
    val isBlank get() = url.isBlank() || url == "about:blank"
}

interface BrowserCallbacks {
    fun onDownload(url: String, headers: Map<String, String>, fileName: String?)
    fun chooseFile(mimeTypes: Array<String>, multiple: Boolean, done: (Array<Uri>?) -> Unit)
    fun requestAndroidPermissions(perms: Array<String>, done: (Boolean) -> Unit)
}

/**
 * GeckoView 浏览器：每个标签一个 GeckoSession，界面上只有一个 GeckoView，切标签时换 session。
 * 广告拦截 / 嗅探在内置扩展里做，这里处理导航、下载接管、弹窗、权限、长按等。
 */
class BrowserController(val activity: Activity, val store: BrowserStore, internal val cb: BrowserCallbacks) : ExtensionListener {
    val runtime = activity.app.gecko
    val tabs = mutableStateListOf<Tab>()
    var current by mutableIntStateOf(0)
    val tab: Tab? get() = tabs.getOrNull(current)
    var fullscreen by mutableStateOf(false); private set
    var longPress by mutableStateOf<LongPress?>(null)
    var pickMode by mutableStateOf(false)
    var refreshTaskId by mutableStateOf<String?>(null)
    var find by mutableStateOf<FindState?>(null)
    /** 从主页「管理打开的标签」进来时直接弹出标签页 */
    var showTabs by mutableStateOf(false)
    /** 已安装的火狐扩展（不含内置） */
    val extensions = mutableStateListOf<WebExtension>()
    val extActions = androidx.compose.runtime.mutableStateMapOf<String, WebExtension.Action>()
    private val main = Handler(Looper.getMainLooper())
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var nextId = 1L
    internal val settings get() = activity.app.settings.value
    private val pendingReq = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
    private val reqSeq = AtomicInteger(1)
    /** 还没对上标签的后台事件（握手前到达） */
    private val orphan = HashMap<Int, MutableList<() -> Unit>>()
    internal val prompts = Prompts(this)

    val view: GeckoView by lazy {
        GeckoView(activity).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
            coverUntilFirstPaint(android.graphics.Color.TRANSPARENT)
        }
    }

    init {
        Gecko.listener = this
        Gecko.installPromptUi = { text ->
            GeckoResult<Boolean>().also { r ->
                var answered = false
                android.app.AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("添加火狐扩展？").setMessage("$text\n\n只安装你信任的扩展。")
                    .setPositiveButton("添加") { _, _ -> answered = true; r.complete(true) }
                    .setNegativeButton("取消") { _, _ -> answered = true; r.complete(false) }
                    .setOnDismissListener { if (!answered) r.complete(false) }.show()
            }
        }
        store.onRulesChanged = { Gecko.syncWhite(); Gecko.syncPage() }
        Gecko.withExt { e -> tabs.forEach { attachExt(it, e) } }
        refreshExtensions()
    }

    // ───────────── 标签 ─────────────

    private fun newSession(incognito: Boolean): GeckoSession {
        val s = settings
        return GeckoSession(GeckoSessionSettings.Builder()
            .usePrivateMode(incognito)
            .useTrackingProtection(true)
            .allowJavascript(s.javascript)
            .userAgentMode(if (s.desktopDefault) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(if (s.desktopDefault) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .suspendMediaWhenInactive(false)
            .build())
    }

    /** open=false 用于 Gecko 自己打开的新窗口（onNewSession / 扩展 tabs.create） */
    private fun makeTab(incognito: Boolean, open: Boolean = true, session: GeckoSession? = null): Tab {
        val t = Tab(nextId++, incognito, session ?: newSession(incognito))
        t.desktop = settings.desktopDefault
        t.js = settings.javascript
        setup(t)
        if (open && !t.session.isOpen) t.session.open(runtime)
        return t
    }

    fun newTab(url: String? = null, incognito: Boolean = false, foreground: Boolean = true): Tab {
        val t = makeTab(incognito)
        insert(t, foreground)
        if (!url.isNullOrBlank()) load(t, url)
        return t
    }

    private fun insert(t: Tab, foreground: Boolean) {
        val at = if (tabs.isEmpty()) 0 else (current + 1).coerceAtMost(tabs.size)
        tabs.add(at, t)
        if (foreground || tabs.size == 1) select(t) else t.session.setActive(false)
    }

    fun select(t: Tab) {
        val i = tabs.indexOf(t); if (i < 0) return
        val old = tab
        if (old != null && old !== t) {
            captureThumb(old); old.session.setActive(false)
            runCatching { runtime.webExtensionController.setTabActive(old.session, false) }
        }
        current = i
        if (view.session !== t.session) { view.releaseSession(); view.setSession(t.session) }
        t.session.setActive(true)
        runtime.webExtensionController.setTabActive(t.session, true)
        t.lazyUrl?.let { u -> t.lazyUrl = null; load(t, u) }
        find = null
    }

    fun closeTab(t: Tab) {
        val i = tabs.indexOf(t); if (i < 0) return
        val wasCurrent = i == current
        tabs.removeAt(i)
        if (view.session === t.session) view.releaseSession()
        runCatching { t.session.close() }
        t.media.clear(); t.mediaByPage.clear(); t.thumb = null
        if (t.incognito && tabs.none { it.incognito }) Gecko.clearPrivateCookies()
        if (tabs.isEmpty()) { current = 0; return }
        if (i < current) current-- 
        if (current >= tabs.size) current = tabs.size - 1
        if (wasCurrent) select(tabs[current])
    }

    fun closeAll() {
        view.releaseSession()
        val hadPrivate = tabs.any { it.incognito }
        tabs.toList().forEach { runCatching { it.session.close() } }
        tabs.clear(); current = 0
        if (hadPrivate) Gecko.clearPrivateCookies()
    }

    /** 克隆标签：带上后退历史 */
    fun cloneTab(t: Tab) {
        val n = makeTab(t.incognito)
        insert(n, true)
        val st = t.state
        if (st != null) n.session.restoreState(st) else if (!t.isBlank) load(n, t.url)
    }

    /** 保存（非无痕）标签到磁盘，下次打开浏览器恢复 */
    fun saveTabs() {
        if (tabs.isEmpty()) return
        store.saveTabs(tabs.filter { !it.incognito && (!it.isBlank || it.lazyUrl != null) }.map { Page(it.title, it.lazyUrl ?: it.url) })
    }

    fun restoreTabs(): Boolean {
        val saved = store.loadTabs()
        store.clearSavedTabs()
        if (saved.isEmpty()) return false
        saved.forEachIndexed { i, p ->
            val t = makeTab(false)
            t.title = p.title; t.url = p.url
            tabs.add(t)
            if (i == saved.lastIndex) select(t) else { t.lazyUrl = p.url; t.session.setActive(false) }
        }
        return true
    }

    fun goHome(t: Tab) {
        t.session.loadUri("about:blank")
        t.url = ""; t.title = ""; t.media.clear(); t.blocked = 0; t.popupsBlocked = 0
    }

    fun load(t: Tab, input: String) {
        val url = toUrl(input) ?: return
        val low = url.lowercase()
        if (!low.startsWith("http") && !low.startsWith("about:") && !low.startsWith("data:") && !low.startsWith("view-source:")
            && !low.startsWith("moz-extension:") && !low.startsWith("resource:") && !low.startsWith("file:")) {
            if (handleScheme(url, true)) return
        }
        applySite(t, Uri.parse(url).host)
        t.url = url
        t.crashed = false
        t.session.loadUri(url)
    }

    fun loadHtml(t: Tab, html: String, base: String? = null) {
        t.session.load(GeckoSession.Loader().data(html.toByteArray(), "text/html"))
        if (base != null) t.url = base
    }

    fun toUrl(input: String): String? {
        val s = input.trim()
        if (s.isEmpty() || s.startsWith("javascript:", true)) return null
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s) && !Regex("^[^/]+:\\d+").matches(s.substringBefore('/'))) return s
        val looksLikeHost = ' ' !in s && (Regex("^[^/\\s]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(s) ||
            Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$").matches(s))
        if (looksLikeHost) return if (s.startsWith("localhost") || s[0].isDigit()) "http://$s" else "https://$s"
        return searchUrl(s)
    }

    fun searchUrl(q0: String): String {
        val q = Uri.encode(q0)
        return when (settings.searchEngine) {
            "baidu" -> "https://www.baidu.com/s?wd=$q"
            "google" -> "https://www.google.com/search?q=$q"
            "sogou" -> "https://www.sogou.com/web?query=$q"
            else -> "https://www.bing.com/search?q=$q"
        }
    }

    fun setDesktop(t: Tab, on: Boolean) {
        t.desktop = on
        t.session.settings.setUserAgentMode(if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
        t.session.settings.setViewportMode(if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
        if (!t.isBlank) t.session.reload()
    }

    fun setJs(t: Tab, on: Boolean) {
        t.js = on
        t.session.settings.setAllowJavascript(on)
        if (!t.isBlank) t.session.reload()
    }

    /** 站点设置：打开某个网站前套用它单独的 JS / 桌面版设置 */
    private fun applySite(t: Tab, host: String?) {
        val site = store.site(host?.lowercase()) ?: return
        site.js?.let { if (it != t.js) { t.js = it; t.session.settings.setAllowJavascript(it) } }
        site.desktop?.let { d ->
            if (d != t.desktop) {
                t.desktop = d
                t.session.settings.setUserAgentMode(if (d) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                t.session.settings.setViewportMode(if (d) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            }
        }
    }

    fun reloadCrashed(t: Tab) {
        val url = t.url
        val old = t.session
        if (view.session === old) view.releaseSession()
        runCatching { old.close() }
        t.session = newSession(t.incognito)
        setup(t)
        t.session.open(runtime)
        t.crashed = false
        if (tab === t) { view.setSession(t.session); t.session.setActive(true) }
        if (url.isNotBlank()) load(t, url)
    }

    /** 规则改动是异步发给扩展的，稍等一下再刷新页面 */
    fun reloadSoon(t: Tab) { if (!t.isBlank) main.postDelayed({ runCatching { t.session.reload() } }, 250) }

    fun exitFullscreen() { tab?.session?.exitFullScreen() }

    private fun captureThumb(t: Tab) {
        if (t.isBlank || view.session !== t.session) return
        runCatching {
            view.capturePixels().accept({ b ->
                if (b != null) t.thumb = Bitmap.createScaledBitmap(b, 360, (360f * b.height / b.width).toInt().coerceAtLeast(1), true)
            }, {})
        }
    }
    fun captureCurrentThumb() { tab?.let { captureThumb(it) } }

    // ───────────── 内容脚本请求 ─────────────

    /** 让当前页面的内容脚本执行一个操作并返回结果 */
    suspend fun pageRequest(t: Tab, op: String, timeoutMs: Long = 4000): JSONObject? {
        val p = t.port ?: return null
        val id = reqSeq.getAndIncrement()
        val d = CompletableDeferred<JSONObject?>()
        pendingReq[id] = d
        runCatching { p.postMessage(JSONObject().put("t", "req").put("id", id).put("op", op)) }.onFailure { pendingReq.remove(id); return null }
        return withTimeoutOrNull(timeoutMs) { d.await() }.also { pendingReq.remove(id) }
    }

    fun startPick() {
        val t = tab ?: return
        if (t.port == null) { toast("页面还没准备好，稍后再试"); return }
        pickMode = true
        scope.launch { pageRequest(t, "pick") }
    }

    fun cancelPick() { pickMode = false; tab?.session?.reload() }

    fun findInPage(q: String, backwards: Boolean = false) {
        val t = tab ?: return
        if (q.isEmpty()) { t.session.finder.clear(); find = FindState("", 0, 0); return }
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else 0
        t.session.finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        t.session.finder.find(q, flags).accept({ r -> if (r != null) find = FindState(q, r.current, r.total) }, {})
    }
    fun closeFind() { tab?.session?.finder?.clear(); find = null }

    /** 下载时带上的请求头：内置扩展记录的 Cookie / Referer / UA */
    suspend fun headersFor(url: String, t: Tab?): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        val j = Gecko.headersFor(url, t?.incognito == true)
        val ref = j?.optString("referer")?.takeIf { it.isNotBlank() } ?: t?.url?.takeIf { it.startsWith("http") }
        ref?.let { h["Referer"] = it }
        j?.optString("cookie")?.takeIf { it.isNotBlank() }?.let { h["Cookie"] = it }
        // 跨域 XHR / fetch 取的 m3u8 会带 Origin，部分防盗链 CDN 会校验它
        j?.optString("origin")?.takeIf { it.isNotBlank() && it != "null" }?.let { h["Origin"] = it }
        val ua = j?.optString("ua")?.takeIf { it.isNotBlank() } ?: t?.let { userAgent(it) }
        ua?.let { h["User-Agent"] = it }
        return h
    }

    suspend fun userAgent(t: Tab): String? {
        val d = CompletableDeferred<String?>()
        runCatching { t.session.userAgent.accept({ d.complete(it) }, { d.complete(null) }) }.onFailure { d.complete(null) }
        return withTimeoutOrNull(1500) { d.await() }
    }

    // ───────────── 扩展 ─────────────

    fun refreshExtensions() {
        runtime.webExtensionController.list().accept({ list ->
            val user = list.orEmpty().filter { !it.isBuiltIn }
            extensions.clear(); extensions.addAll(user)
            user.forEach { hookExtension(it) }
        }, {})
    }

    /** 给用户安装的扩展挂上标签 / 按钮回调 */
    fun hookExtension(e: WebExtension) {
        e.setTabDelegate(object : WebExtension.TabDelegate {
            override fun onNewTab(source: WebExtension, details: WebExtension.CreateTabDetails): GeckoResult<GeckoSession> {
                val t = makeTab(tab?.incognito == true, open = false)
                details.url?.let { t.url = it }
                insert(t, details.active != false)
                return GeckoResult.fromValue(t.session)
            }
            override fun onOpenOptionsPage(source: WebExtension) {
                source.metaData.optionsPageUrl?.let { newTab(it) }
            }
        })
        e.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(ext: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
                if (session == null) extActions[ext.id] = action
            }
            override fun onOpenPopup(ext: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession> = popup()
            override fun onTogglePopup(ext: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession> = popup()
        })
        tabs.forEach { t -> attachUserExt(t, e) }
    }

    private fun popup(): GeckoResult<GeckoSession> {
        val t = makeTab(tab?.incognito == true, open = true)
        insert(t, true)
        return GeckoResult.fromValue(t.session)
    }

    private fun attachUserExt(t: Tab, e: WebExtension) {
        t.session.webExtensionController.setTabDelegate(e, object : WebExtension.SessionTabDelegate {
            override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
                tabs.firstOrNull { it.session === session }?.let { closeTab(it) }
                return GeckoResult.allow()
            }
            override fun onUpdateTab(source: WebExtension, session: GeckoSession, details: WebExtension.UpdateTabDetails): GeckoResult<AllowOrDeny> {
                if (details.active == true) tabs.firstOrNull { it.session === session }?.let { select(it) }
                return GeckoResult.allow()
            }
        })
    }

    // ───────────── 后台事件（内置扩展） ─────────────

    private fun tabByExtId(id: Int) = tabs.firstOrNull { it.extTabId == id }

    private fun dispatch(tabId: Int, f: (Tab) -> Unit) {
        main.post {
            val t = tabByExtId(tabId)
            if (t != null) f(t) else orphan.getOrPut(tabId) { mutableListOf() }.let { l -> if (l.size < 100) l += { tabByExtId(tabId)?.let(f) } }
        }
    }

    override fun onBlocked(tabId: Int, count: Int) = dispatch(tabId) { it.blocked += count }

    override fun onMedia(tabId: Int, url: String, type: String, size: Long) = dispatch(tabId) { t -> addMedia(t, url, type, size) }

    /**
     * 记录嗅探结果。同一个地址（去掉查询参数）只留最新的一条：一次性 token / 带签名的链接，
     * 后发现的才是有效的，旧的会被替换掉。
     */
    internal fun addMedia(t: Tab, url: String, type: String, size: Long = -1, time: Long = System.currentTimeMillis()) {
        if (!settings.sniffMedia || url.isBlank() || url.startsWith("blob:") || url.startsWith("data:")) return
        val key = url.substringBefore('?')
        val i = t.media.indexOfFirst { it.url.substringBefore('?') == key }
        if (i >= 0 && t.media[i].time > time) return
        val s = Sniffed(url, type, t.url, t.title, if (size < 0 && i >= 0 && t.media[i].url == url) t.media[i].size else size, time)
        if (i >= 0) t.media[i] = s else t.media.add(s)
        if (t.url.isNotBlank() && !t.incognito) rememberMedia(t)
    }

    private fun rememberMedia(t: Tab) {
        t.mediaByPage.remove(t.url)
        t.mediaByPage[t.url] = t.media.toList()
        while (t.mediaByPage.size > 20) t.mediaByPage.remove(t.mediaByPage.keys.first())
    }

    /** 让页面报一遍它加载过的媒体地址（Performance 资源记录 + video 元素），合并进嗅探列表 */
    suspend fun rescanMedia(t: Tab): Int {
        val j = pageRequest(t, "media", 2500) ?: return 0
        val a = j.optJSONArray("list") ?: return 0
        var n = 0
        for (k in 0 until a.length()) {
            val o = a.optJSONObject(k) ?: continue
            val u = o.optString("url"); val type = mediaType(u) ?: continue
            if (NO_SNIFF.any { d -> Uri.parse(u).host?.let { it == d || it.endsWith(".$d") } == true }) continue
            addMedia(t, u, type, -1, o.optLong("time", System.currentTimeMillis())); n++
        }
        return n
    }

    /**
     * 下载嗅探到的资源前取「最新」的地址：先让页面再报一遍，
     * 同名文件（路径最后一段相同）如果有更新的地址就用新的（旧地址可能是已经用过 / 过期的一次性链接）。
     */
    suspend fun freshest(t: Tab, s: Sniffed): Sniffed {
        rescanMedia(t)
        val name = s.url.substringBefore('?').substringAfterLast('/')
        return t.media.filter { it.type == s.type && it.url.substringBefore('?').substringAfterLast('/') == name }.maxByOrNull { it.time }
            ?.takeIf { it.time >= s.time } ?: s
    }

    // ───────────── 每个标签的回调 ─────────────

    private fun attachExt(t: Tab, e: WebExtension) {
        t.session.webExtensionController.setMessageDelegate(e, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                t.port = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) { onContentMessage(t, message as? JSONObject ?: return) }
                    override fun onDisconnect(port: WebExtension.Port) { if (t.port === port) t.port = null }
                })
            }
        }, Gecko.NATIVE_APP)
    }

    private fun onContentMessage(t: Tab, m: JSONObject) {
        when (m.optString("t")) {
            "hello" -> {
                val id = m.optInt("tabId", -1)
                if (id >= 0) { t.extTabId = id; orphan.remove(id)?.forEach { it() } }
            }
            "icon" -> if (!t.incognito) {
                val page = t.url.ifBlank { m.optString("url") }
                val icon = m.optString("url").takeIf { it.isNotBlank() }
                // 之前只拿到 16px 的 favicon.ico 时，用页面报告的高清图标替换
                Favicons.ensure(page, icon, force = icon != null && Favicons.small(page))
            }
            "hidden" -> {
                if (!pickMode) return
                pickMode = false
                val host = t.host ?: m.optString("host")
                if (host.isNullOrBlank()) return
                store.addHideRule(host, m.optString("selector"))
                toast("已隐藏，以后打开 $host 也会自动隐藏")
            }
            "popup" -> t.popupsBlocked++
            "mediaScan" -> m.optJSONArray("list")?.let { a ->
                for (k in 0 until a.length()) a.optJSONObject(k)?.let { o ->
                    val u = o.optString("url"); mediaType(u)?.let { type -> addMedia(t, u, type, -1, o.optLong("time", System.currentTimeMillis())) }
                }
            }
            "res" -> pendingReq.remove(m.optInt("id"))?.complete(m.optJSONObject("data"))
        }
    }

    private fun setup(t: Tab) {
        val s = t.session
        Gecko.ext?.let { attachExt(t, it) }
        extensions.forEach { attachUserExt(t, it) }
        s.selectionActionDelegate = BasicSelectionActionDelegate(activity)
        s.translationsSessionDelegate = object : org.mozilla.geckoview.TranslationsController.SessionTranslation.Delegate {
            override fun onTranslationStateChange(session: GeckoSession, state: org.mozilla.geckoview.TranslationsController.SessionTranslation.TranslationState?) {
                if (state == null) return
                state.detectedLanguages?.docLangTag?.let { t.docLang = it }
                t.translated = state.requestedTranslationPair != null
                if (state.isEngineReady == true || state.error != null) t.translating = false
                if (!state.error.isNullOrBlank() && tab === t) toast("翻译失败：${state.error}")
            }
        }
        s.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?, perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                val u = url.orEmpty()
                if (u.substringBefore('#') != t.url.substringBefore('#')) {
                    t.media.clear(); t.blocked = 0; t.popupsBlocked = 0; t.thumb = null
                    // 后退 / 前进回到看过的页面：先放回上次嗅探到的（新请求会替换掉同名旧地址）
                    t.mediaByPage[u]?.let { t.media.addAll(it) }
                }
                t.url = if (u == "about:blank") "" else u
            }
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { t.canBack = canGoBack }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { t.canForward = canGoForward }

            override fun onLoadRequest(session: GeckoSession, req: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                val uri = req.uri
                val low = uri.lowercase()
                if (low.startsWith("http:") || low.startsWith("https:")) {
                    // AMO「添加到 Firefox」/ .xpi 链接：交给云梭的扩展安装流程（自己下载、显示权限、明确报错）
                    if (ExtInstaller.isInstallUrl(uri) && (req.hasUserGesture || req.isDirectNavigation)) {
                        main.post { ExtInstaller.start(activity, uri, t.url.takeIf { it.startsWith("http") }, onInstalled = { hookExtension(it); refreshExtensions() }) { refreshExtensions() } }
                        return GeckoResult.deny()
                    }
                    val host = runCatching { Uri.parse(uri).host?.lowercase() }.getOrNull()
                    val st = settings
                    if (st.adBlock && !req.isDirectNavigation && !req.isRedirect && host != null && !store.isWhitelisted(t.host) && !store.isWhitelisted(host)) {
                        // 没有用户手势的整页跳转到广告域名；或点击被劫持跳到成人广告联盟
                        val adult = st.adultAdBlock && AdultAds.DOMAINS.any { host == it || host.endsWith(".$it") }
                        if (adult || (!req.hasUserGesture && !t.isBlank && AdBlock.isBlocked(host))) {
                            t.popupsBlocked++
                            return GeckoResult.deny()
                        }
                    }
                    if (req.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) applySite(t, host)
                    return GeckoResult.allow()
                }
                if (low.startsWith("about:") || low.startsWith("data:") || low.startsWith("blob:") || low.startsWith("resource:")
                    || low.startsWith("moz-extension:") || low.startsWith("view-source:") || low.startsWith("file:") || low.startsWith("javascript:")) return GeckoResult.allow()
                handleScheme(uri, req.hasUserGesture || req.isDirectNavigation)
                return GeckoResult.deny()
            }

            override fun onSubframeLoadRequest(session: GeckoSession, req: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                val low = req.uri.lowercase()
                return if (low.startsWith("http") || low.startsWith("about:") || low.startsWith("data:") || low.startsWith("blob:") || low.startsWith("moz-extension:")) GeckoResult.allow()
                else GeckoResult.deny()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val host = runCatching { Uri.parse(uri).host?.lowercase() }.getOrNull()
                if (settings.adBlock && host != null && !store.isWhitelisted(t.host) && AdBlock.isBlocked(host)) {
                    t.popupsBlocked++
                    return null
                }
                val n = makeTab(t.incognito, open = false)
                n.url = if (uri == "about:blank") "" else uri
                insert(n, true)
                return GeckoResult.fromValue(n.session)
            }
        }
        s.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                t.progress = 5
                // 刷新 / 重新打开同一页面：旧的一次性链接作废，列表清空重新嗅探
                if (url.substringBefore('#') == t.url.substringBefore('#')) { t.media.clear(); t.mediaByPage.remove(t.url) }
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                t.progress = 100
                if (!t.incognito && !settings.noHistory && !t.isBlank) store.updateHistoryTitle(t.url, t.title)
            }
            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
            override fun onSecurityChange(session: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) { t.secure = info.isSecure }
            override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState) { t.state = state }
        }
        s.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onVisited(session: GeckoSession, url: String, lastVisitedURL: String?, flags: Int): GeckoResult<Boolean>? {
                if (t.incognito || settings.noHistory || flags and GeckoSession.HistoryDelegate.VISIT_TOP_LEVEL == 0) return GeckoResult.fromValue(false)
                if (flags and (GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE or GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE_PERMANENT or GeckoSession.HistoryDelegate.VISIT_UNRECOVERABLE_ERROR) != 0) return GeckoResult.fromValue(false)
                store.addHistory(t.title, url)
                return GeckoResult.fromValue(true)
            }
        }
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                t.title = title.orEmpty()
                if (!t.incognito && !settings.noHistory && !t.isBlank) store.updateHistoryTitle(t.url, t.title)
            }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) { if (tab === t) fullscreen = fullScreen }
            override fun onCloseRequest(session: GeckoSession) { closeTab(t); if (tabs.isEmpty()) newTab() }
            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
                val link = element.linkUri?.takeIf { it.isNotBlank() }
                val src = element.srcUri?.takeIf { it.isNotBlank() }
                val image = if (element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE) src else null
                val media = if (element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO || element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO) src else null
                if (link == null && image == null && media == null) return
                longPress = LongPress(link, image, media, element.linkText ?: element.title, t)
            }
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) = handleDownload(t, response)
            override fun onCrash(session: GeckoSession) { t.crashed = true; if (tab === t) fullscreen = false }
            override fun onKill(session: GeckoSession) { t.crashed = true }
        }
        s.promptDelegate = prompts.delegate(t)
        s.permissionDelegate = prompts.permissions(t)
    }

    // ───────────── 下载接管 ─────────────

    private fun header(h: Map<String, String>?, name: String) = h?.entries?.firstOrNull { it.key.equals(name, true) }?.value

    private fun handleDownload(t: Tab, r: WebResponse) {
        val url = r.uri
        val cd = header(r.headers, "Content-Disposition")
        val mime = header(r.headers, "Content-Type")?.substringBefore(';')?.trim()
        val name = fileNameFrom(cd, url, mime)
        // 火狐扩展安装包：交给 GeckoView 安装，而不是当普通文件下载
        if (mime == "application/x-xpinstall" || url.substringBefore('?').endsWith(".xpi", true)) {
            runCatching { r.body?.close() }
            ExtInstaller.start(activity, url, t.url.takeIf { it.startsWith("http") }, onInstalled = { hookExtension(it); refreshExtensions() }) { refreshExtensions() }
            return
        }
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // 网页临时生成的文件：Gecko 已经把内容给我们了，直接存
            val body = r.body ?: run { toast("这个文件没法保存"); return }
            saveStream(body, name ?: "网页文件_${System.currentTimeMillis() / 1000}.${extFor(mime)}")
            return
        }
        runCatching { r.body?.close() }
        scope.launch {
            val h = headersFor(url, t)
            cb.onDownload(url, h, name)
        }
    }

    /** 安装火狐扩展（AMO 页面链接、下载链接、.xpi 地址或本地 file://），流程见 ExtInstaller */
    fun installExtension(url: String, done: ((Boolean) -> Unit)? = null) {
        ExtInstaller.start(activity, url, null, onInstalled = { hookExtension(it) }) { ok -> refreshExtensions(); done?.invoke(ok) }
    }

    /** 网页截图（可见区域），存到下载目录 */
    fun screenshot(t: Tab) {
        if (view.session !== t.session) { toast("截图失败：页面不在前台"); return }
        view.capturePixels().accept({ bmp ->
            if (bmp == null) { toast("截图失败"); return@accept }
            scope.launch {
                val f = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = File(settings.downloadDir).apply { mkdirs() }
                        val base = (t.title.ifBlank { t.host ?: "网页" }).replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40)
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                        val f = File(dir, "截图_${base}_$stamp.png")
                        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        android.media.MediaScannerConnection.scanFile(activity, arrayOf(f.absolutePath), arrayOf("image/png"), null)
                        f
                    }.getOrNull()
                }
                toast(if (f != null) "截图已保存：${f.name}" else "截图保存失败（检查下载目录权限）")
            }
        }, { toast("截图失败：${it?.message ?: ""}") })
    }

    private fun extFor(mime: String?) = mime?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "bin"

    private fun saveStream(body: InputStream, name: String) {
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(settings.downloadDir).apply { mkdirs() }
                    var f = File(dir, name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
                    var i = 1
                    while (f.exists()) f = File(dir, "${name.substringBeforeLast('.')} (${i++}).${name.substringAfterLast('.', "bin")}")
                    body.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                    f
                }.getOrNull()
            }
            toast(if (f != null) "已保存到 ${f.name}" else "保存失败")
        }
    }

    // ───────────── 外部链接 ─────────────

    /** 打开 app 链接（weixin:// intent:// 等）。没有用户手势的自动跳转一律拦下。 */
    internal fun handleScheme(url: String, gesture: Boolean): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("magnet:")) { cb.onDownload(url, emptyMap(), null); return true }
        if (!gesture || !settings.openAppLinks) return true
        return try {
            val i = if (lower.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME).apply {
                addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
            } else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            try { activity.startActivity(i) } catch (e: ActivityNotFoundException) {
                val fb = i.getStringExtra("browser_fallback_url")
                if (fb != null) tab?.let { load(it, fb) } else toast("没有能打开这个链接的应用")
            }
            true
        } catch (e: Exception) { true }
    }

    /**
     * 整页翻译成中文。用 Firefox 自带的本地翻译引擎（Bergamot），第一次会下载对应语言模型（每对约十几 MB），
     * 之后离线可用，网页内容不上传。再点一次恢复原文。
     */
    fun translate(t: Tab) {
        val st = t.session.sessionTranslation ?: run { toast("这个内核版本不支持网页翻译"); return }
        if (t.translated) { st.restoreOriginalPage(); t.translated = false; return }
        org.mozilla.geckoview.TranslationsController.RuntimeTranslation.listSupportedLanguages().accept({ sup ->
            val to = sup?.toLanguages?.map { it.code }?.let { codes -> codes.firstOrNull { it.equals("zh-Hans", true) } ?: codes.firstOrNull { it.startsWith("zh", true) } }
            if (to == null) { toast("翻译引擎暂不支持中文"); return@accept }
            val from = t.docLang?.takeIf { d -> sup.fromLanguages.orEmpty().any { it.code.equals(d, true) } } ?: run {
                if (t.docLang?.startsWith("zh", true) == true) { toast("这页已经是中文了"); return@accept }
                "en"
            }
            if (from.startsWith("zh", true)) { toast("这页已经是中文了"); return@accept }
            t.translating = true
            toast("正在翻译（第一次要下载语言模型，稍等）…")
            val opt = org.mozilla.geckoview.TranslationsController.SessionTranslation.TranslationOptions.Builder().downloadModel(true).build()
            st.translate(from, to, opt).accept({ t.translating = false }, { e -> t.translating = false; toast("翻译失败：${e?.message ?: "模型下载不了，检查网络"}") })
        }, { e -> toast("翻译不可用：${e?.message}") })
    }

    /**
     * 一键清除（参考 DuckDuckGo「Fire」、Tor「新身份」）：关掉所有标签，清空 Cookie、缓存、网站数据、权限和历史。
     */
    fun fire(done: () -> Unit = {}) {
        closeAll()
        store.clearHistory()
        runtime.storageController.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL).accept({ toast("已全部清除"); done() }, { toast("部分数据没清掉"); done() })
        Gecko.clearPrivateCookies()
        newTab()
    }

    /** 当前标签是否全屏放视频（回桌面时进画中画用） */
    val wantsPip get() = fullscreen && tab != null

    fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_SHORT).show()

    fun onPause() { tab?.session?.setActive(false) }
    fun onResume() { tab?.session?.setActive(true) }
    fun destroy() {
        if (settings.clearOnExit) runCatching { runtime.storageController.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL) }
        closeAll(); scope.cancel()
        if (Gecko.listener === this) Gecko.listener = null
    }

    companion object {
        /** 从 Content-Disposition 取文件名（支持 filename*=UTF-8''…），没有就按链接猜 */
        fun fileNameFrom(cd: String?, url: String, mime: String?): String? {
            if (!cd.isNullOrBlank()) {
                Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
                    val cs = m.groupValues[1].ifBlank { "UTF-8" }
                    return runCatching { java.net.URLDecoder.decode(m.groupValues[2].trim().trim('"'), cs) }.getOrNull()
                }
                Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
                    val raw = m.groupValues[1].trim()
                    // 有的服务器把 UTF-8 字节按 ISO-8859-1 塞进来
                    val fixed = runCatching { String(raw.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) }.getOrNull()
                    return if (fixed != null && !fixed.contains('\uFFFD')) fixed else raw
                }
            }
            if (url.startsWith("blob:") || url.startsWith("data:")) return null
            return android.webkit.URLUtil.guessFileName(url, cd, mime).takeIf { it.isNotBlank() && it != "downloadfile.bin" }
        }

        /** 不嗅探的站点（云梭不做 YouTube 下载） */
        val NO_SNIFF = setOf("youtube.com", "googlevideo.com", "ytimg.com", "youtube-nocookie.com")

        fun mediaType(url: String): String? {
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            val ext = path.substringAfterLast('/').substringAfterLast('.', "")
            return when {
                ext == "m3u8" || path.endsWith("/m3u8") -> "M3U8"
                ext == "mpd" -> "DASH"
                ext == "mp4" || ext == "m4v" -> "MP4"
                ext == "webm" -> "WEBM"
                ext == "flv" -> "FLV"
                ext == "mkv" -> "MKV"
                ext == "mov" -> "MOV"
                ext == "mp3" -> "MP3"
                ext == "m4a" -> "M4A"
                ext == "aac" -> "AAC"
                ext == "flac" -> "FLAC"
                ext == "wav" -> "WAV"
                else -> null
            }
        }
    }
}
