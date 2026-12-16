package com.cranecloud.yunsuo.browser

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Page(val title: String, val url: String, val time: Long = System.currentTimeMillis())

/** 起始页快捷方式。icon：auto（网站图标）/ text:字:#颜色 / file:图片路径 */
data class Shortcut(val id: Long, val title: String, val url: String, val icon: String = "auto")

/** 站点设置，null 表示跟随全局 */
data class SiteSetting(
    val host: String,
    val js: Boolean? = null,
    val desktop: Boolean? = null,
    val location: String? = null,
    val camera: String? = null,
    val mic: String? = null,
    val autoplay: String? = null,
) {
    val isEmpty get() = js == null && desktop == null && location == null && camera == null && mic == null && autoplay == null
}

/** 书签、历史、快捷方式、站点设置、元素隐藏规则、广告拦截白名单、保存的标签。都存在 filesDir/browser/ 下的 JSON。 */
class BrowserStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "browser").apply { mkdirs() }
    val iconDir = File(dir, "shortcut_icons").apply { mkdirs() }
    val bookmarks = mutableStateListOf<Page>()
    val history = mutableStateListOf<Page>()
    val shortcuts = mutableStateListOf<Shortcut>()
    /** 域名 → CSS 选择器列表 */
    val hideRules = mutableStateMapOf<String, List<String>>()
    /** 不拦广告的域名 */
    val whitelist = mutableStateListOf<String>()
    val sites = mutableStateMapOf<String, SiteSetting>()
    /** 规则 / 白名单变了时通知内置扩展 */
    var onRulesChanged: (() -> Unit)? = null

    init {
        bookmarks += readPages("bookmarks.json")
        history += readPages("history.json")
        runCatching {
            val o = JSONObject(File(dir, "hide.json").readText())
            o.keys().forEach { k -> val a = o.getJSONArray(k); hideRules[k] = List(a.length()) { a.getString(it) } }
        }
        runCatching { val a = JSONArray(File(dir, "whitelist.json").readText()); repeat(a.length()) { whitelist += a.getString(it) } }
        val sf = File(dir, "shortcuts.json")
        if (sf.exists()) runCatching {
            val a = JSONArray(sf.readText())
            repeat(a.length()) { i -> a.getJSONObject(i).let { o -> shortcuts += Shortcut(o.getLong("id"), o.optString("t"), o.getString("u"), o.optString("i", "auto")) } }
        } else shortcuts += DEFAULT_SHORTCUTS
        runCatching {
            val o = JSONObject(File(dir, "sites.json").readText())
            o.keys().forEach { k ->
                val x = o.getJSONObject(k)
                fun b(n: String) = if (x.has(n)) x.getBoolean(n) else null
                fun st(n: String) = if (x.has(n)) x.getString(n) else null
                sites[k] = SiteSetting(k, b("js"), b("desktop"), st("location"), st("camera"), st("mic"), st("autoplay"))
            }
        }
    }

    private fun readPages(name: String): List<Page> = runCatching {
        val a = JSONArray(File(dir, name).readText())
        List(a.length()) { a.getJSONObject(it).let { o -> Page(o.optString("t"), o.getString("u"), o.optLong("at")) } }
    }.getOrDefault(emptyList())

    private fun writePages(name: String, list: List<Page>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("at", it.time)) }
        File(dir, name).writeText(a.toString())
    }

    // ─── 书签 ───
    fun isBookmarked(url: String) = bookmarks.any { it.url == url }
    fun toggleBookmark(title: String, url: String) {
        if (url.isBlank()) return
        if (!bookmarks.removeAll { it.url == url }) bookmarks.add(0, Page(title.ifBlank { url }, url))
        writePages("bookmarks.json", bookmarks)
    }
    fun addBookmarks(pages: List<Page>): Int {
        var n = 0
        pages.forEach { p -> if (p.url.isNotBlank() && !isBookmarked(p.url)) { bookmarks.add(p); n++ } }
        writePages("bookmarks.json", bookmarks)
        return n
    }
    fun removeBookmark(p: Page) { bookmarks.remove(p); writePages("bookmarks.json", bookmarks) }
    fun renameBookmark(p: Page, title: String, url: String) {
        val i = bookmarks.indexOf(p); if (i < 0) return
        bookmarks[i] = p.copy(title = title, url = url); writePages("bookmarks.json", bookmarks)
    }

    /** 导出为浏览器通用的 Netscape 书签 HTML */
    fun exportBookmarksHtml(): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Bookmarks</TITLE>\n<H1>云梭书签</H1>\n<DL><p>\n")
        bookmarks.forEach { p ->
            append("    <DT><A HREF=\"").append(esc(p.url)).append("\" ADD_DATE=\"").append(p.time / 1000).append("\">").append(esc(p.title)).append("</A>\n")
        }
        append("</DL><p>\n")
    }

    /** 导入书签 HTML（Chrome / Edge / Firefox 导出的都行），返回新增数量 */
    fun importBookmarksHtml(html: String): Int {
        val re = Regex("<A\\s[^>]*HREF\\s*=\\s*\"([^\"]+)\"[^>]*>(.*?)</A>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val list = re.findAll(html).mapNotNull { m ->
            val u = unesc(m.groupValues[1]).trim()
            if (!u.startsWith("http")) null else Page(unesc(m.groupValues[2].replace(Regex("<[^>]+>"), "")).trim().ifBlank { u }, u)
        }.toList()
        return addBookmarks(list)
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun unesc(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    // ─── 历史 ───
    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:") || url.startsWith("data:") || url.startsWith("resource:") || url.startsWith("moz-extension:")) return
        val first = history.firstOrNull()
        if (first?.url == url) { history[0] = first.copy(title = title.ifBlank { first.title }, time = System.currentTimeMillis()) }
        else { history.removeAll { it.url == url }; history.add(0, Page(title.ifBlank { url }, url)) }
        while (history.size > 1000) history.removeAt(history.lastIndex)
        writePagesLater()
    }
    fun updateHistoryTitle(url: String, title: String) {
        val i = history.indexOfFirst { it.url == url }
        if (i >= 0 && title.isNotBlank() && history[i].title != title) { history[i] = history[i].copy(title = title); writePagesLater() }
    }
    private var historyDirty = false
    private fun writePagesLater() {
        if (historyDirty) return
        historyDirty = true
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ historyDirty = false; runCatching { writePages("history.json", history.toList()) } }, 1500)
    }
    fun removeHistory(p: Page) { history.remove(p); writePages("history.json", history) }
    fun clearHistory() { history.clear(); writePages("history.json", history) }

    // ─── 快捷方式 ───
    fun saveShortcuts() {
        val a = JSONArray()
        shortcuts.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("u", it.url).put("i", it.icon)) }
        File(dir, "shortcuts.json").writeText(a.toString())
    }
    fun addShortcut(title: String, url: String, icon: String = "auto") {
        shortcuts.add(Shortcut(System.currentTimeMillis(), title.ifBlank { url }, url, icon)); saveShortcuts()
    }
    fun updateShortcut(s: Shortcut) { val i = shortcuts.indexOfFirst { it.id == s.id }; if (i >= 0) { shortcuts[i] = s; saveShortcuts() } }
    fun removeShortcut(s: Shortcut) { shortcuts.removeAll { it.id == s.id }; File(iconDir, "${s.id}.png").delete(); saveShortcuts() }
    fun moveShortcut(s: Shortcut, delta: Int) {
        val i = shortcuts.indexOfFirst { it.id == s.id }; val j = i + delta
        if (i < 0 || j !in shortcuts.indices) return
        shortcuts.removeAt(i); shortcuts.add(j, s); saveShortcuts()
    }

    // ─── 元素隐藏 / 白名单 ───
    fun addHideRule(host: String, selector: String) {
        hideRules[host] = (hideRules[host].orEmpty() + selector).distinct()
        saveHide()
    }
    fun clearHideRules(host: String) { hideRules.remove(host); saveHide() }
    fun removeHideRule(host: String, selector: String) {
        val l = hideRules[host].orEmpty() - selector
        if (l.isEmpty()) hideRules.remove(host) else hideRules[host] = l
        saveHide()
    }
    private fun saveHide() {
        val o = JSONObject(); hideRules.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        File(dir, "hide.json").writeText(o.toString())
        onRulesChanged?.invoke()
    }

    fun isWhitelisted(host: String?) = host != null && whitelist.any { host == it || host.endsWith(".$it") }
    fun toggleWhitelist(host: String) {
        if (!whitelist.remove(host)) {
            // 子域名在白名单里时，按父域名移除
            val parent = whitelist.firstOrNull { host.endsWith(".$it") }
            if (parent != null) whitelist.remove(parent) else whitelist += host
        }
        File(dir, "whitelist.json").writeText(JSONArray(whitelist.toList()).toString())
        onRulesChanged?.invoke()
    }

    // ─── 站点设置 ───
    fun site(host: String?): SiteSetting? = host?.let { h -> sites[h] ?: sites.entries.firstOrNull { h.endsWith(".${it.key}") }?.value }
    fun setSite(s: SiteSetting) {
        if (s.isEmpty) sites.remove(s.host) else sites[s.host] = s
        val o = JSONObject()
        sites.values.forEach { x ->
            val j = JSONObject()
            x.js?.let { j.put("js", it) }; x.desktop?.let { j.put("desktop", it) }
            x.location?.let { j.put("location", it) }; x.camera?.let { j.put("camera", it) }
            x.mic?.let { j.put("mic", it) }; x.autoplay?.let { j.put("autoplay", it) }
            o.put(x.host, j)
        }
        File(dir, "sites.json").writeText(o.toString())
    }

    // ─── 保存的标签（「保存标签并退出」/ 下次打开恢复） ───
    fun saveTabs(list: List<Page>) = writePages("tabs.json", list)
    fun loadTabs(): List<Page> = readPages("tabs.json")
    fun clearSavedTabs() { File(dir, "tabs.json").delete() }

    companion object {
        val DEFAULT_SHORTCUTS = listOf(
            Shortcut(1, "必应", "https://cn.bing.com/"),
            Shortcut(2, "百度", "https://www.baidu.com/"),
            Shortcut(3, "哔哩哔哩", "https://m.bilibili.com/"),
            Shortcut(4, "知乎", "https://www.zhihu.com/"),
            Shortcut(5, "微博", "https://m.weibo.cn/"),
            Shortcut(6, "GitHub", "https://github.com/"),
            Shortcut(7, "淘宝", "https://m.taobao.com/"),
            Shortcut(8, "京东", "https://m.jd.com/"),
        )
    }
}
