package com.cranecloud.yunsuo.browser

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Page(val title: String, val url: String, val time: Long = System.currentTimeMillis())

/** 书签、历史、元素隐藏规则、广告拦截白名单。都存在 filesDir/browser/ 下的 JSON。 */
class BrowserStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "browser").apply { mkdirs() }
    val bookmarks = mutableStateListOf<Page>()
    val history = mutableStateListOf<Page>()
    /** 域名 → CSS 选择器列表 */
    val hideRules = mutableStateMapOf<String, List<String>>()
    /** 不拦广告的域名 */
    val whitelist = mutableStateListOf<String>()

    init {
        bookmarks += readPages("bookmarks.json").ifEmpty { DEFAULT_BOOKMARKS }
        history += readPages("history.json")
        runCatching {
            val o = JSONObject(File(dir, "hide.json").readText())
            o.keys().forEach { k -> val a = o.getJSONArray(k); hideRules[k] = List(a.length()) { a.getString(it) } }
        }
        runCatching { val a = JSONArray(File(dir, "whitelist.json").readText()); repeat(a.length()) { whitelist += a.getString(it) } }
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

    fun isBookmarked(url: String) = bookmarks.any { it.url == url }
    fun toggleBookmark(title: String, url: String) {
        if (url.isBlank()) return
        if (!bookmarks.removeAll { it.url == url }) bookmarks.add(0, Page(title.ifBlank { url }, url))
        writePages("bookmarks.json", bookmarks)
    }
    fun removeBookmark(p: Page) { bookmarks.remove(p); writePages("bookmarks.json", bookmarks) }

    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:") || url.startsWith("data:")) return
        val first = history.firstOrNull()
        if (first?.url == url) { history[0] = first.copy(title = title.ifBlank { first.title }, time = System.currentTimeMillis()) }
        else { history.removeAll { it.url == url }; history.add(0, Page(title.ifBlank { url }, url)) }
        while (history.size > 800) history.removeAt(history.lastIndex)
        writePages("history.json", history)
    }
    fun removeHistory(p: Page) { history.remove(p); writePages("history.json", history) }
    fun clearHistory() { history.clear(); writePages("history.json", history) }

    fun addHideRule(host: String, selector: String) {
        hideRules[host] = (hideRules[host].orEmpty() + selector).distinct()
        saveHide()
    }
    fun clearHideRules(host: String) { hideRules.remove(host); saveHide() }
    private fun saveHide() {
        val o = JSONObject(); hideRules.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        File(dir, "hide.json").writeText(o.toString())
    }

    fun isWhitelisted(host: String?) = host != null && whitelist.any { host == it || host.endsWith(".$it") }
    fun toggleWhitelist(host: String) {
        if (!whitelist.remove(host)) whitelist += host
        File(dir, "whitelist.json").writeText(JSONArray(whitelist.toList()).toString())
    }

    companion object {
        val DEFAULT_BOOKMARKS = listOf(
            Page("必应", "https://cn.bing.com/"),
            Page("百度", "https://www.baidu.com/"),
            Page("哔哩哔哩", "https://m.bilibili.com/"),
            Page("GitHub", "https://github.com/"),
            Page("知乎", "https://www.zhihu.com/"),
            Page("微博", "https://m.weibo.cn/"),
        )
    }
}
