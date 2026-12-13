package com.cranecloud.yunsuo.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.EngineSettings
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/** 网页里发现的媒体地址 */
data class Sniffed(val url: String, val type: String, val referer: String?, val title: String, val time: Long = System.currentTimeMillis())

/** 长按网页内容 */
data class LongPress(val link: String?, val image: String?, val tab: Tab)

class Tab(val id: Long, val incognito: Boolean) {
    var web: WebView? = null
    var title by mutableStateOf("")
    var url by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var blocked by mutableIntStateOf(0)
    var popupsBlocked by mutableIntStateOf(0)
    val media = mutableStateListOf<Sniffed>()
    /** 后台线程读的当前页面地址 */
    @Volatile var pageUrl: String = ""
    @Volatile var pageTitle: String = ""
    val host get() = runCatching { Uri.parse(url).host }.getOrNull()
}

interface BrowserCallbacks {
    fun onDownload(url: String, headers: Map<String, String>, fileName: String?)
    fun chooseFile(cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
}

class BrowserController(private val activity: Activity, val store: BrowserStore, private val cb: BrowserCallbacks) {
    val tabs = mutableStateListOf<Tab>()
    var current by mutableIntStateOf(0)
    val tab: Tab? get() = tabs.getOrNull(current)
    var customView by mutableStateOf<View?>(null); private set
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    var longPress by mutableStateOf<LongPress?>(null)
    /** 元素隐藏模式：下一次点击隐藏被点的元素 */
    var pickMode by mutableStateOf(false)
    /** 正在为这个任务找新链接（链接过期刷新） */
    var refreshTaskId by mutableStateOf<String?>(null)
    private val main = Handler(Looper.getMainLooper())
    private var nextId = 1L
    private val settings get() = activity.app.settings.value

    fun newTab(url: String? = null, incognito: Boolean = false, foreground: Boolean = true): Tab {
        val t = Tab(nextId++, incognito)
        val at = if (tabs.isEmpty()) 0 else (current + 1).coerceAtMost(tabs.size)
        tabs.add(at, t)
        if (foreground || tabs.size == 1) current = at
        if (!url.isNullOrBlank()) load(t, url)
        return t
    }

    fun select(t: Tab) { val i = tabs.indexOf(t); if (i >= 0) { tab?.web?.onPause(); current = i; t.web?.onResume() } }

    fun closeTab(t: Tab) {
        val i = tabs.indexOf(t); if (i < 0) return
        tabs.removeAt(i)
        destroyWeb(t)
        if (tabs.isEmpty()) { current = 0; return }
        if (current >= tabs.size || i < current) current = (current - 1).coerceAtLeast(0)
        if (t.incognito && tabs.none { it.incognito }) clearIncognitoTraces()
    }

    fun closeAll() { tabs.toList().forEach { destroyWeb(it) }; tabs.clear(); current = 0; clearIncognitoTraces() }

    private fun clearIncognitoTraces() { WebView(activity).apply { clearCache(true); destroy() } }

    private fun destroyWeb(t: Tab) {
        t.web?.let { w -> (w.parent as? ViewGroup)?.removeView(w); w.stopLoading(); w.destroy() }
        t.web = null
    }

    /** 回到起始页（关掉当前网页） */
    fun goHome(t: Tab) { t.url = ""; t.title = ""; t.web?.let { destroyWeb(t) }; t.media.clear(); t.blocked = 0 }

    fun load(t: Tab, input: String) {
        val url = toUrl(input) ?: return
        if (!url.startsWith("http") && !url.startsWith("file:") && !url.startsWith("about:")) { if (handleScheme(url, true)) return }
        val w = t.web ?: createWeb(t).also { t.web = it }
        t.url = url
        w.loadUrl(url)
    }

    fun toUrl(input: String): String? {
        val s = input.trim()
        if (s.isEmpty() || s.startsWith("javascript:", true)) return null
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s) && !Regex("^[^/]+:\\d+").matches(s.substringBefore('/'))) return s
        val looksLikeHost = ' ' !in s && (Regex("^[^/\\s]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(s) ||
            Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$").matches(s))
        if (looksLikeHost) return if (s.startsWith("localhost") || s[0].isDigit()) "http://$s" else "https://$s"
        val q = Uri.encode(s)
        return when (settings.searchEngine) {
            "baidu" -> "https://www.baidu.com/s?wd=$q"
            "google" -> "https://www.google.com/search?q=$q"
            "sogou" -> "https://www.sogou.com/web?query=$q"
            else -> "https://www.bing.com/search?q=$q"
        }
    }

    fun setDesktop(t: Tab, on: Boolean) {
        t.desktop = on
        t.web?.settings?.apply { userAgentString = if (on) EngineSettings.UA_DESKTOP else null }
        t.web?.reload()
    }

    fun startPick() {
        val w = tab?.web ?: return
        pickMode = true
        w.evaluateJavascript(PICK_JS, null)
    }

    fun cancelPick() { pickMode = false; tab?.web?.reload() }

    fun hideCustomView() { customCallback?.onCustomViewHidden(); customView = null; customCallback = null }

    fun onPause() { tab?.web?.onPause() }
    fun onResume() { tab?.web?.onResume() }
    fun destroy() { closeAll() }

    // ─────────── 内部 ───────────

    /** 打开 app 链接（weixin:// intent:// 等）。没有用户手势的自动跳转一律拦下。 */
    private fun handleScheme(url: String, gesture: Boolean): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("magnet:")) { cb.onDownload(url, emptyMap(), null); return true }
        if (!gesture) return true
        return try {
            val i = if (lower.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME).apply {
                addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
            } else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            try { activity.startActivity(i) } catch (e: ActivityNotFoundException) {
                val fb = i.getStringExtra("browser_fallback_url")
                if (fb != null) tab?.let { load(it, fb) } else Toast.makeText(activity, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show()
            }
            true
        } catch (e: Exception) { true }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(t: Tab): WebView {
        val w = WebView(activity)
        w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = true
            if (t.incognito) cacheMode = WebSettings.LOAD_NO_CACHE
            if (t.desktop) userAgentString = EngineSettings.UA_DESKTOP
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.addJavascriptInterface(Bridge(t), "YunsuoBridge")
        w.webViewClient = Client(t)
        w.webChromeClient = Chrome(t)
        w.setDownloadListener { url, ua, cd, mime, _ -> onWebDownload(t, url, ua, cd, mime) }
        w.setOnLongClickListener {
            val r = w.hitTestResult
            when (r.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> { longPress = LongPress(r.extra, null, t); true }
                WebView.HitTestResult.IMAGE_TYPE -> { longPress = LongPress(null, r.extra, t); true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val img = r.extra
                    longPress = LongPress(null, img, t)
                    val msg = Handler(Looper.getMainLooper()) { m ->
                        val link = m.data.getString("url")
                        if (longPress?.image == img && link != null) longPress = LongPress(link, img, t)
                        true
                    }.obtainMessage()
                    w.requestFocusNodeHref(msg)
                    true
                }
                else -> false
            }
        }
        return w
    }

    private fun onWebDownload(t: Tab, url: String, ua: String?, cd: String?, mime: String?) {
        when {
            url.startsWith("blob:") -> Toast.makeText(activity, "这个文件是网页临时生成的（blob），暂时没法交给云梭", Toast.LENGTH_LONG).show()
            url.startsWith("data:") -> saveDataUrl(url, mime)
            else -> {
                val h = LinkedHashMap<String, String>()
                t.pageUrl.takeIf { it.startsWith("http") }?.let { h["Referer"] = it }
                CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { h["Cookie"] = it }
                ua?.takeIf { it.isNotBlank() }?.let { h["User-Agent"] = it }
                val name = if (!cd.isNullOrBlank()) URLUtil.guessFileName(url, cd, mime) else null
                cb.onDownload(url, h, name)
            }
        }
    }

    private fun saveDataUrl(url: String, mime: String?) = runCatching {
        val meta = url.substringBefore(',')
        val body = url.substringAfter(',')
        val bytes = if (meta.endsWith(";base64")) Base64.decode(body, Base64.DEFAULT) else Uri.decode(body).toByteArray()
        val m = mime ?: meta.removePrefix("data:").substringBefore(';')
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(m) ?: "bin"
        val dir = File(settings.downloadDir).apply { mkdirs() }
        val f = File(dir, "网页文件_${System.currentTimeMillis() / 1000}.$ext")
        f.writeBytes(bytes)
        Toast.makeText(activity, "已保存到 ${f.name}", Toast.LENGTH_SHORT).show()
    }.onFailure { Toast.makeText(activity, "保存失败：${it.message}", Toast.LENGTH_SHORT).show() }

    private fun pageHost(t: Tab) = runCatching { Uri.parse(t.pageUrl).host }.getOrNull()

    private fun report(t: Tab, url: String, type: String) {
        if (!url.startsWith("http")) return
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return
        if (NO_SNIFF.any { host == it || host.endsWith(".$it") }) return
        val key = url.substringBefore('?')
        val referer = t.pageUrl
        val title = t.pageTitle
        main.post {
            val i = t.media.indexOfFirst { it.url.substringBefore('?') == key }
            val s = Sniffed(url, type, referer, title)
            if (i >= 0) t.media[i] = s else t.media.add(s)
        }
    }

    private inner class Bridge(val t: Tab) {
        @JavascriptInterface fun media(url: String, title: String?) {
            if (!settings.sniffMedia) return
            if (title != null) t.pageTitle = title
            report(t, url, mediaType(url) ?: "视频")
        }
        @JavascriptInterface fun hidden(selector: String) {
            main.post {
                if (!pickMode) return@post
                pickMode = false
                val host = t.host ?: return@post
                store.addHideRule(host, selector)
                Toast.makeText(activity, "已隐藏，以后打开 $host 也会自动隐藏", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private inner class Client(val t: Tab) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url.toString()
            if (u.startsWith("http") || u.startsWith("about:") || u.startsWith("data:") || u.startsWith("blob:")) return false
            return handleScheme(u, request.hasGesture())
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (url != t.pageUrl) { t.media.clear(); t.blocked = 0; t.popupsBlocked = 0 }
            t.pageUrl = url; t.url = url
            t.canBack = view.canGoBack(); t.canForward = view.canGoForward()
        }

        override fun onPageFinished(view: WebView, url: String) {
            t.title = view.title.orEmpty(); t.pageTitle = t.title
            t.canBack = view.canGoBack(); t.canForward = view.canGoForward()
            if (!t.incognito) store.addHistory(t.title, url)
            injectHideCss(view, t)
            if (settings.sniffMedia) view.evaluateJavascript(SNIFF_JS, null)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            t.url = url; t.pageUrl = url
            t.canBack = view.canGoBack(); t.canForward = view.canGoForward()
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val u = request.url
            val s = settings
            if (s.adBlock && !request.isForMainFrame && AdBlock.isBlocked(u.host) && !store.isWhitelisted(pageHost(t))) {
                main.post { t.blocked++ }
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            if (s.sniffMedia) mediaType(u.toString())?.let { report(t, u.toString(), it) }
            return null
        }
    }

    private fun injectHideCss(view: WebView, t: Tab) {
        val host = t.host ?: return
        val sels = store.hideRules.filterKeys { host == it || host.endsWith(".$it") }.values.flatten()
        if (sels.isEmpty()) return
        val css = JSONObject.quote(sels.joinToString(",") + "{display:none!important}")
        view.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent=$css;document.documentElement.appendChild(s)})()", null)
    }

    private inner class Chrome(val t: Tab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) { t.progress = newProgress }
        override fun onReceivedTitle(view: WebView, title: String?) { t.title = title.orEmpty(); t.pageTitle = t.title }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture && settings.blockPopups) { t.popupsBlocked++; return false }
            val nt = Tab(nextId++, t.incognito)
            val w = createWeb(nt); nt.web = w
            tabs.add((tabs.indexOf(t) + 1).coerceAtMost(tabs.size), nt)
            current = tabs.indexOf(nt)
            (resultMsg.obj as WebView.WebViewTransport).webView = w
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) { tabs.firstOrNull { it.web === window }?.let { closeTab(it) } }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) { callback.onCustomViewHidden(); return }
            customView = view; customCallback = callback
        }
        override fun onHideCustomView() { customView = null; customCallback = null }

        override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams): Boolean =
            cb.chooseFile(filePathCallback, fileChooserParams)

        override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) { callback.invoke(origin, false, false) }
    }

    companion object {
        /** 不嗅探的站点（云梭不做 YouTube 下载） */
        private val NO_SNIFF = setOf("youtube.com", "googlevideo.com", "ytimg.com", "youtube-nocookie.com")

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

        private const val SNIFF_JS = """(function(){if(window.__ys)return;window.__ys=1;
function scan(){try{document.querySelectorAll('video,audio,source').forEach(function(e){var s=e.currentSrc||e.src;if(s&&s.indexOf('http')==0&&e.__ysr!==s){e.__ysr=s;YunsuoBridge.media(s,document.title)}})}catch(x){}}
scan();setInterval(scan,2500);document.addEventListener('play',scan,true);document.addEventListener('loadedmetadata',scan,true);})();"""

        private const val PICK_JS = """(function(){
function esc(s){return window.CSS&&CSS.escape?CSS.escape(s):s.replace(/([^a-zA-Z0-9_-])/g,'\\$1')}
function sel(e){var p=[];while(e&&e.nodeType==1&&e!==document.body&&e!==document.documentElement&&p.length<5){var s=e.tagName.toLowerCase();
if(e.id&&!/\d{3,}/.test(e.id)){p.unshift('#'+esc(e.id));break}
var c=[].slice.call(e.classList).filter(function(x){return !/\d{3,}/.test(x)}).slice(0,2);if(c.length)s+='.'+c.map(esc).join('.');
var par=e.parentElement;if(par){var sib=[].filter.call(par.children,function(x){return x.tagName==e.tagName});if(sib.length>1)s+=':nth-of-type('+(sib.indexOf(e)+1)+')'}
p.unshift(s);e=e.parentElement}return p.join(' > ')}
var box=document.createElement('div');box.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #7c5cff;background:rgba(124,92,255,.18);border-radius:6px;transition:all .08s';document.documentElement.appendChild(box);
function mark(ev){var t=ev.target;if(!t||!t.getBoundingClientRect)return;var r=t.getBoundingClientRect();box.style.left=r.left+'px';box.style.top=r.top+'px';box.style.width=r.width+'px';box.style.height=r.height+'px'}
function h(ev){ev.preventDefault();ev.stopPropagation();document.removeEventListener('click',h,true);document.removeEventListener('touchstart',mark,true);box.remove();
var t=ev.target;var s=sel(t);t.style.setProperty('display','none','important');YunsuoBridge.hidden(s)}
document.addEventListener('touchstart',mark,true);document.addEventListener('click',h,true)})();"""
    }
}
