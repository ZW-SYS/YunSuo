package com.cranecloud.yunsuo.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.cranecloud.yunsuo.MainActivity
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.StorageController
import java.io.File
import java.io.InputStream
import java.util.Locale

/** 朗读网页：系统 TextToSpeech，按段落分块排队。 */
object Speaker {
    private var tts: TextToSpeech? = null
    var speaking by mutableStateOf(false); private set
    var title by mutableStateOf(""); private set

    fun speak(ctx: Context, pageTitle: String, text: String, onError: (String) -> Unit) {
        stop()
        title = pageTitle
        val chunks = text.split(Regex("(?<=[。！？!?.\\n])")).map { it.trim() }.filter { it.isNotEmpty() }
            .fold(mutableListOf<String>()) { acc, s -> if (acc.isNotEmpty() && acc.last().length + s.length < 1500) acc[acc.lastIndex] = acc.last() + s else acc += s; acc }
        if (chunks.isEmpty()) { onError("页面里没有可朗读的文字"); return }
        tts = TextToSpeech(ctx.applicationContext) { st ->
            val t = tts ?: return@TextToSpeech
            if (st != TextToSpeech.SUCCESS) { onError("系统没有可用的语音引擎"); return@TextToSpeech }
            val zh = chunks.joinToString("").count { it.code in 0x4e00..0x9fff } > 20
            t.language = if (zh) Locale.SIMPLIFIED_CHINESE else Locale.getDefault()
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (id == "last") speaking = false }
                @Deprecated("") override fun onError(id: String?) { speaking = false }
            })
            speaking = true
            chunks.forEachIndexed { i, c -> t.speak(c, TextToSpeech.QUEUE_ADD, null, if (i == chunks.lastIndex) "last" else "p$i") }
        }
    }

    fun stop() { runCatching { tts?.stop(); tts?.shutdown() }; tts = null; speaking = false }
}

object BrowserActions {
    fun offlineDir(ctx: Context) = File(ctx.app.settings.value.downloadDir, "离线网页")

    fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").trim().take(80).ifBlank { "网页" }

    private suspend fun pdfStream(b: BrowserController, t: Tab): InputStream? {
        val d = CompletableDeferred<InputStream?>()
        runCatching { t.session.saveAsPdf().accept({ d.complete(it) }, { d.complete(null) }) }.onFailure { d.complete(null) }
        return withTimeoutOrNull(30_000) { d.await() }
    }

    /** 打印：Gecko 生成 PDF，再交给系统打印服务 */
    suspend fun print(b: BrowserController, t: Tab) {
        val ins = pdfStream(b, t) ?: run { b.toast("生成 PDF 失败"); return }
        val f = withContext(Dispatchers.IO) { File(b.activity.cacheDir, "print.pdf").also { o -> ins.use { i -> o.outputStream().use { i.copyTo(it) } } } }
        val pm = b.activity.getSystemService(PrintManager::class.java)
        val name = safeName(t.title.ifBlank { "网页" })
        pm.print(name, object : PrintDocumentAdapter() {
            override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cs: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cs?.isCanceled == true) { cb.onLayoutCancelled(); return }
                cb.onLayoutFinished(PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
            }
            override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cs: CancellationSignal?, cb: WriteResultCallback) {
                runCatching { f.inputStream().use { i -> ParcelFileDescriptor.AutoCloseOutputStream(dest).use { i.copyTo(it) } } }
                    .onSuccess { cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) }.onFailure { cb.onWriteFailed(it.message) }
            }
        }, null)
    }

    /** 保存网页：html = 单文件 HTML（去掉脚本，带 base 地址）；pdf = 排版好的 PDF */
    suspend fun savePage(b: BrowserController, t: Tab, pdf: Boolean): File? {
        val dir = offlineDir(b.activity).apply { mkdirs() }
        val base = safeName(t.title.ifBlank { t.host ?: "网页" })
        fun unique(ext: String): File { var f = File(dir, "$base.$ext"); var i = 1; while (f.exists()) f = File(dir, "$base (${i++}).$ext"); return f }
        return if (pdf) {
            val ins = pdfStream(b, t) ?: return null
            withContext(Dispatchers.IO) { unique("pdf").also { o -> ins.use { i -> o.outputStream().use { i.copyTo(it) } } } }
        } else {
            val j = b.pageRequest(t, "html", 10_000) ?: return null
            val html = j.optString("html").takeIf { it.isNotBlank() } ?: return null
            withContext(Dispatchers.IO) { unique("html").also { it.writeText(html) } }
        }
    }

    /** 阅读模式：内容脚本提取正文，生成干净的页面在新标签打开 */
    suspend fun reader(b: BrowserController, t: Tab) {
        val j = b.pageRequest(t, "reader", 6000)
        val body = j?.optString("html").orEmpty()
        if (body.length < 50) { b.toast("这个页面没找到正文"); return }
        val dark = b.settings.webDark
        val title = j?.optString("title").orEmpty().replace("<", "&lt;")
        val html = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title><style>
body{margin:0;padding:24px 20px 60px;font:18px/1.75 -apple-system,"Noto Sans CJK SC",sans-serif;background:${if (dark) "#16161a" else "#faf8f3"};color:${if (dark) "#ddd" else "#222"}}
h1{font-size:26px;line-height:1.35;margin:0 0 6px}.src{font-size:13px;opacity:.6;margin-bottom:22px;word-break:break-all}
img{max-width:100%;height:auto;border-radius:10px;margin:10px 0}p{margin:0 0 1em}blockquote{border-left:4px solid #8884;margin:0;padding-left:14px;opacity:.85}
pre{white-space:pre-wrap;background:#8882;padding:10px;border-radius:8px}</style></head>
<body><h1>$title</h1><div class="src">${t.url.replace("<", "&lt;")}</div>$body</body></html>"""
        val n = b.newTab(incognito = t.incognito)
        n.title = "阅读模式 · ${j?.optString("title").orEmpty()}"
        b.loadHtml(n, html)
    }

    /** 添加到桌面：系统固定快捷方式，点开直接在云梭浏览器打开 */
    fun addToHome(ctx: Context, title: String, url: String) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) { android.widget.Toast.makeText(ctx, "桌面不支持添加快捷方式", android.widget.Toast.LENGTH_SHORT).show(); return }
        val host = Favicons.hostOf(url)
        val bmp = host?.let { Favicons.get(it) }?.let { padIcon(it) } ?: letterIcon(title.ifBlank { host ?: "云" })
        val intent = Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_URL).putExtra("url", url)
        val info = ShortcutInfoCompat.Builder(ctx, "web_" + url.hashCode())
            .setShortLabel(title.ifBlank { host ?: url }.take(24)).setIcon(IconCompat.createWithBitmap(bmp)).setIntent(intent).build()
        ShortcutManagerCompat.requestPinShortcut(ctx, info, null)
    }

    private fun padIcon(src: Bitmap): Bitmap {
        val size = 192
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
        val s = (size * 0.6f).toInt()
        c.drawBitmap(Bitmap.createScaledBitmap(src, s, s, true), (size - s) / 2f, (size - s) / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun letterIcon(text: String, color: Int = 0xFF4F46E5.toInt()): Bitmap {
        val size = 192
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFFFFFFFF.toInt(); textSize = size * 0.45f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        c.drawText(text.take(1).uppercase(), size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
        return out
    }

    /** 能打开这个链接的非浏览器应用（例如知乎、B 站客户端） */
    fun appsFor(ctx: Context, url: String): List<android.content.pm.ResolveInfo> {
        val pm = ctx.packageManager
        val specific = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL)
        val browsers = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.toSet()
        return specific.filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.packageName !in browsers }
    }

    fun openInApp(ctx: Context, url: String) {
        val apps = appsFor(ctx, url)
        if (apps.isEmpty()) { android.widget.Toast.makeText(ctx, "没有能打开这个链接的应用", android.widget.Toast.LENGTH_SHORT).show(); return }
        val base = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (apps.size == 1) { runCatching { ctx.startActivity(base.setComponent(ComponentName(apps[0].activityInfo.packageName, apps[0].activityInfo.name))) }; return }
        val targets = apps.map { Intent(base).setComponent(ComponentName(it.activityInfo.packageName, it.activityInfo.name)) }
        val chooser = Intent.createChooser(targets.first(), "在应用中打开").putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
        runCatching { ctx.startActivity(chooser) }
    }

    fun openInOtherBrowser(ctx: Context, url: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        val chooser = Intent.createChooser(i, "在其他浏览器中打开")
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, MainActivity::class.java)))
        runCatching { ctx.startActivity(chooser) }
    }

    /**
     * 解析要导入的 Cookie：
     *  - Netscape cookies.txt（域名 \t 子域 \t 路径 \t 安全 \t 过期 \t 名字 \t 值）
     *  - JSON 数组（浏览器扩展导出的 [{domain,name,value,path,secure,expirationDate}]）
     *  - 「a=1; b=2」：写到 defaultHost
     */
    fun parseCookies(text: String, defaultHost: String?): List<JSONObject> {
        val t = text.trim()
        val out = ArrayList<JSONObject>()
        fun add(domain: String, name: String, value: String, path: String = "/", secure: Boolean = false, expires: Long = 0) {
            val host = domain.trimStart('.')
            if (host.isBlank() || name.isBlank()) return
            out += JSONObject().put("url", (if (secure) "https://" else "http://") + host + path).put("name", name).put("value", value)
                .put("path", path).put("secure", secure).apply { if (domain.startsWith(".")) put("domain", domain); if (expires > 0) put("expires", expires) }
        }
        if (t.startsWith("[")) runCatching {
            val a = JSONArray(t)
            for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                add(o.optString("domain").ifBlank { defaultHost.orEmpty() }, o.optString("name"), o.optString("value"), o.optString("path", "/").ifBlank { "/" },
                    o.optBoolean("secure"), o.optDouble("expirationDate", 0.0).toLong())
            }
            return out
        }
        val lines = t.lines().filter { it.isNotBlank() && !it.startsWith("#") || it.startsWith("#HttpOnly_") }
        if (lines.any { it.split('\t').size >= 7 }) {
            lines.forEach { l ->
                val p = l.removePrefix("#HttpOnly_").split('\t')
                if (p.size >= 7) add(p[0], p[5], p[6], p[2].ifBlank { "/" }, p[3].equals("TRUE", true), p[4].toLongOrNull() ?: 0)
            }
            return out
        }
        val host = defaultHost ?: return out
        t.split(';', '\n').forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0) add(host, kv.substring(0, i).trim(), kv.substring(i + 1).trim(), "/", true, System.currentTimeMillis() / 1000 + 365L * 86400)
        }
        return out
    }

    suspend fun importCookies(list: List<JSONObject>, private: Boolean): Int {
        if (list.isEmpty()) return 0
        val r = Gecko.request("setCookies", 8000) { put("list", JSONArray(list)); put("private", private) }
        return r?.optInt("count", 0) ?: 0
    }

    /** 清除浏览数据 */
    fun clear(ctx: Context, history: Boolean, cookies: Boolean, cache: Boolean, perms: Boolean) {
        var flags = 0L
        if (cookies) flags = flags or StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or StorageController.ClearFlags.AUTH_SESSIONS
        if (cache) flags = flags or StorageController.ClearFlags.ALL_CACHES
        if (perms) flags = flags or StorageController.ClearFlags.PERMISSIONS or StorageController.ClearFlags.SITE_SETTINGS
        if (flags != 0L) runCatching { ctx.app.gecko.storageController.clearData(flags) }
        if (history) ctx.app.browserStore.clearHistory()
        if (perms) ctx.app.browserStore.sites.keys.toList().forEach { ctx.app.browserStore.setSite(SiteSetting(it)) }
    }

    /** 从 AMO 页面链接得到 .xpi 下载地址 */
    suspend fun resolveAmo(url: String): String? = withContext(Dispatchers.IO) {
        val u = url.trim()
        if (u.substringBefore('?').endsWith(".xpi")) return@withContext u
        val slug = Regex("addons\\.mozilla\\.org/(?:[^/]+/)?(?:firefox|android)/addon/([^/?#]+)").find(u)?.groupValues?.get(1) ?: return@withContext null
        runCatching {
            val c = java.net.URL("https://addons.mozilla.org/api/v5/addons/addon/$slug/").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 20000
            val j = JSONObject(c.inputStream.use { it.readBytes().decodeToString() })
            j.getJSONObject("current_version").getJSONObject("file").getString("url")
        }.getOrNull()
    }

}
