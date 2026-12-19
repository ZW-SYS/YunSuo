package com.cranecloud.yunsuo.browser

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.engine.HttpClients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * 火狐扩展安装（v0.4.1 重写）。
 *
 * v0.4.0 把 AMO 链接直接交给 GeckoView 的 install(url)，由 Gecko 自己下载 .xpi。实测原因：
 *  - addons.mozilla.org/firefox/downloads/file/… 这条下载路径在中国大陆经常被干扰（GreatFire 近 90 天 3/3 次受干扰），
 *    而 AMO 网页本身能打开。Gecko 的下载没有总超时，只能等网络层一层层超时，表现为「正在安装」十来分钟后失败；
 *  - 失败时 GeckoResult 抛的是 WebExtension.InstallException（只有 code，没有 message），旧代码按 message 判断，提示是空的。
 *
 * 现在的流程：
 *  1. 解析链接（AMO 扩展页 / AMO 下载链接 / 任意 .xpi / 本地文件），AMO 页面先查官方 API 拿到下载地址、哈希和权限；
 *  2. 云梭自己下载 .xpi（有连接 / 读取 / 总超时，走云梭设置里的代理），校验 SHA-256；
 *  3. 读 manifest.json，弹确认框列出扩展名、版本和权限，用户同意后才安装；
 *  4. 用 file:// 交给 GeckoView 安装（Gecko 仍会校验 Mozilla 签名），90 秒没结果就取消并说明原因；
 *  5. 失败按 InstallException.code 给出明确原因。
 */
object ExtInstaller {
    data class Info(val name: String, val version: String, val id: String?, val permissions: List<String>, val origins: List<String>, val data: List<String>)
    class Fail(msg: String) : Exception(msg)

    private const val UA = "Mozilla/5.0 (Android 14; Mobile; rv:146.0) Gecko/146.0 Firefox/146.0"
    private const val INSTALL_TIMEOUT_MS = 90_000L
    private val clients = HttpClients()

    private fun client(ctx: android.content.Context) = clients.get(ctx.app.settings.value.engine.copy(
        connectTimeoutMs = 15_000, stallTimeoutMs = 30_000, forceHttp11 = false, trustAllCerts = false,
    )).newBuilder().callTimeout(4, java.util.concurrent.TimeUnit.MINUTES).build()

    /** 是不是火狐扩展安装链接（AMO 下载地址或 .xpi） */
    fun isInstallUrl(url: String): Boolean {
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val path = u.path.orEmpty().lowercase()
        if (path.endsWith(".xpi")) return true
        val host = u.host.orEmpty().lowercase()
        return (host == "addons.mozilla.org" || host.endsWith(".addons.mozilla.org")) && path.contains("/downloads/file/")
    }

    private data class Source(val xpiUrl: String, val sha256: String?, val name: String?, val amoPage: String?)

    /** AMO 页面链接 → 下载地址；已经是 .xpi / 下载链接就原样返回 */
    private suspend fun resolve(ctx: android.content.Context, input: String): Source = withContext(Dispatchers.IO) {
        val u = input.trim()
        if (isInstallUrl(u) || u.startsWith("file:")) return@withContext Source(u, null, null, null)
        val slug = Regex("addons\\.mozilla\\.org/(?:[^/]+/)?(?:firefox|android)/addon/([^/?#]+)").find(u)?.groupValues?.get(1)
            ?: throw Fail("认不出这个链接：请粘贴 addons.mozilla.org 的扩展页面链接、.xpi 地址，或选择本地 .xpi 文件")
        val req = Request.Builder().url("https://addons.mozilla.org/api/v5/addons/addon/$slug/?lang=zh-CN").header("User-Agent", UA).build()
        val j = try {
            client(ctx).newCall(req).execute().use { r ->
                when {
                    r.code == 451 -> throw Fail("addons.mozilla.org 在你所在的地区屏蔽了这个扩展（HTTP 451）。可以用电脑下载 .xpi 后选「从文件安装」")
                    r.code == 404 -> throw Fail("addons.mozilla.org 上找不到这个扩展（HTTP 404）")
                    !r.isSuccessful -> throw Fail("查询扩展信息失败（HTTP ${r.code}）")
                }
                JSONObject(r.body!!.string())
            }
        } catch (e: Fail) { throw e } catch (e: IOException) { throw Fail(netReason(e, "addons.mozilla.org")) }
        val file = j.optJSONObject("current_version")?.optJSONObject("file") ?: throw Fail("这个扩展没有可安装的版本")
        val name = j.optJSONObject("name")?.let { n -> n.optString("zh-CN").ifBlank { n.optString(j.optString("default_locale")) }.ifBlank { n.keys().asSequence().firstOrNull()?.let { n.optString(it) } } }
        Source(file.getString("url"), file.optString("hash").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"), name, u)
    }

    private fun netReason(e: Throwable, host: String) = when (e) {
        is UnknownHostException -> "解析不了 $host（DNS 失败），检查网络或在设置里配置代理"
        is SocketTimeoutException, is java.io.InterruptedIOException -> "连接 $host 超时。国内网络访问 addons.mozilla.org 的下载地址经常被干扰，可在云梭设置里开代理后重试，或用电脑下载 .xpi 后「从文件安装」"
        is javax.net.ssl.SSLException -> "和 $host 的加密连接被中断（${e.javaClass.simpleName}），多半是网络干扰，可开代理后重试"
        is java.net.ConnectException -> "连不上 $host（${e.message ?: "连接被拒绝"}），可开代理后重试"
        else -> "下载失败：${e.message ?: e.javaClass.simpleName}"
    }

    /** 下载 .xpi 到缓存目录，progress(已下, 总) 在 IO 线程回调 */
    private suspend fun download(ctx: android.content.Context, src: Source, referer: String?, progress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "xpi").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3600_000 }?.forEach { it.delete() } }
        val out = File(dir, "ext_${System.currentTimeMillis()}.xpi")
        val host = Uri.parse(src.xpiUrl).host ?: "服务器"
        val req = Request.Builder().url(src.xpiUrl).header("User-Agent", UA).header("Accept", "application/x-xpinstall,*/*")
            .apply { (referer ?: src.amoPage)?.let { header("Referer", it) } }.build()
        try {
            client(ctx).newCall(req).execute().use { r ->
                if (r.code == 451) throw Fail("addons.mozilla.org 在你所在的地区屏蔽了这个扩展（HTTP 451）")
                if (!r.isSuccessful) throw Fail("下载扩展失败（HTTP ${r.code}）")
                val body = r.body ?: throw Fail("下载扩展失败：没有内容")
                val total = body.contentLength()
                val md = MessageDigest.getInstance("SHA-256")
                body.byteStream().use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024); var n: Int; var done = 0L; var last = 0L
                        while (inp.read(buf).also { n = it } >= 0) {
                            coroutineContext.ensureActive()
                            o.write(buf, 0, n); md.update(buf, 0, n); done += n
                            if (done - last > 128 * 1024) { last = done; progress(done, total) }
                        }
                        progress(done, total)
                    }
                }
                val hex = md.digest().joinToString("") { "%02x".format(it) }
                if (src.sha256 != null && !hex.equals(src.sha256, true)) { out.delete(); throw Fail("下载的文件校验不通过（SHA-256 不一致），可能被网络篡改或没下完整") }
            }
        } catch (e: Fail) { out.delete(); throw e } catch (e: IOException) { out.delete(); throw Fail(netReason(e, host)) }
        out
    }

    /** 从 .xpi 读扩展名、版本、id 和权限（用于确认框） */
    fun readManifest(f: File): Info = try {
        ZipFile(f).use { z ->
            val m = JSONObject(z.getInputStream(z.getEntry("manifest.json") ?: throw Fail("这不是火狐扩展（缺少 manifest.json）")).readBytes().decodeToString().removePrefix("\uFEFF"))
            fun msg(v: String): String {
                if (!v.startsWith("__MSG_")) return v
                val key = v.removePrefix("__MSG_").removeSuffix("__")
                val def = m.optString("default_locale", "en")
                for (loc in listOf("zh_CN", "zh", def, "en", "en_US")) {
                    val e = z.getEntry("_locales/$loc/messages.json") ?: continue
                    val j = runCatching { JSONObject(z.getInputStream(e).readBytes().decodeToString().removePrefix("\uFEFF")) }.getOrNull() ?: continue
                    j.keys().asSequence().firstOrNull { it.equals(key, true) }?.let { k -> return j.optJSONObject(k)?.optString("message").orEmpty().ifBlank { v } }
                }
                return v
            }
            val perms = ArrayList<String>(); val origins = ArrayList<String>()
            fun take(a: org.json.JSONArray?) { if (a != null) for (i in 0 until a.length()) { val p = a.optString(i); if (p.contains("://") || p == "<all_urls>") origins += p else perms += p } }
            take(m.optJSONArray("permissions")); take(m.optJSONArray("host_permissions"))
            m.optJSONArray("content_scripts")?.let { cs -> for (i in 0 until cs.length()) cs.optJSONObject(i)?.optJSONArray("matches")?.let { a -> for (k in 0 until a.length()) origins += a.optString(k) } }
            val gecko = m.optJSONObject("browser_specific_settings")?.optJSONObject("gecko") ?: m.optJSONObject("applications")?.optJSONObject("gecko")
            val data = ArrayList<String>()
            gecko?.optJSONObject("data_collection_permissions")?.optJSONArray("required")?.let { a -> for (i in 0 until a.length()) data += a.optString(i) }
            Info(msg(m.optString("name", f.name)), m.optString("version"), gecko?.optString("id")?.takeIf { it.isNotBlank() },
                perms.distinct(), origins.distinct(), data.filter { it != "none" })
        }
    } catch (e: Fail) { throw e } catch (e: Exception) { throw Fail("文件损坏或不是火狐扩展（${e.javaClass.simpleName}）") }

    // ───────────── 权限说明 ─────────────

    private val PERM_ZH = mapOf(
        "tabs" to "读取标签页的网址和标题", "activeTab" to "在你点它时访问当前网页", "storage" to "在本机保存数据", "unlimitedStorage" to "不限量保存数据",
        "webRequest" to "查看网络请求", "webRequestBlocking" to "拦截或修改网络请求", "webRequestFilterResponse" to "修改网页返回的内容",
        "webNavigation" to "了解你在网页间的跳转", "cookies" to "读写 Cookie", "history" to "读取和修改浏览历史", "bookmarks" to "读取和修改书签",
        "downloads" to "管理下载", "downloads.open" to "打开已下载的文件", "clipboardRead" to "读取剪贴板", "clipboardWrite" to "写入剪贴板",
        "notifications" to "显示通知", "privacy" to "读取和修改隐私设置", "proxy" to "控制代理设置（可接管全部网络流量）", "management" to "管理其他扩展",
        "nativeMessaging" to "与本机其他程序通信", "geolocation" to "获取位置", "dns" to "解析域名", "menus" to "添加右键菜单", "contextMenus" to "添加右键菜单",
        "scripting" to "向网页注入脚本", "declarativeNetRequest" to "按规则拦截网络请求", "declarativeNetRequestWithHostAccess" to "按规则拦截网络请求",
        "browsingData" to "清除浏览数据", "sessions" to "读取最近关闭的标签", "topSites" to "读取常用网站", "alarms" to "定时任务", "idle" to "检测设备是否空闲",
    )

    fun describe(perms: List<String>, origins: List<String>, data: List<String>): String {
        val lines = ArrayList<String>()
        val all = origins.any { it == "<all_urls>" || it.startsWith("*://*/") || it == "http://*/*" || it == "https://*/*" || it.startsWith("*://*/*") }
        if (all) lines += "• 访问你打开的所有网站的数据"
        else origins.filter { it.contains("://") }.map { runCatching { Uri.parse(it.replace("*.", "")).host }.getOrNull() ?: it }.distinct().take(8)
            .takeIf { it.isNotEmpty() }?.let { lines += "• 访问这些网站的数据：" + it.joinToString("、") }
        perms.filter { it !in setOf("<all_urls>") }.forEach { p -> lines += "• " + (PERM_ZH[p] ?: p) }
        if (data.isNotEmpty()) lines += "• 收集并发送数据：" + data.joinToString("、")
        return if (lines.isEmpty()) "不需要特殊权限" else lines.joinToString("\n")
    }

    // ───────────── 安装 ─────────────

    /** 已经在确认框里同意过的扩展（GeckoView 的权限提示直接放行） */
    private val approvedIds = HashSet<String>()
    @Volatile private var approveUntil = 0L

    /** Gecko.kt 的 PromptDelegate 调用：我们自己确认过的就放行，否则弹确认框 */
    fun onInstallPrompt(ext: WebExtension, perms: Array<out String>, origins: Array<out String>, data: Array<out String>, show: ((String) -> GeckoResult<Boolean>)?): GeckoResult<Boolean> {
        if (approvedIds.remove(ext.id) || System.currentTimeMillis() < approveUntil) { approveUntil = 0; return GeckoResult.fromValue(true) }
        val ui = show ?: return GeckoResult.fromValue(false)
        val text = "${ext.metaData.name ?: ext.id} ${ext.metaData.version}\n\n需要的权限：\n" + describe(perms.toList(), origins.toList(), data.toList().filter { it != "none" })
        return ui(text)
    }

    private fun errorText(e: Throwable?): String {
        val ie = e as? WebExtension.InstallException
        if (ie != null) return when (ie.code) {
            WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> "网络错误，下载不了扩展"
            WebExtension.InstallException.ErrorCodes.ERROR_INCORRECT_HASH -> "文件校验失败"
            WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE -> "文件损坏或不是扩展"
            WebExtension.InstallException.ErrorCodes.ERROR_FILE_ACCESS -> "读不了扩展文件"
            WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED -> "扩展没有 Mozilla 签名（正式版内核只能装 AMO 签过名的扩展）"
            WebExtension.InstallException.ErrorCodes.ERROR_UNEXPECTED_ADDON_TYPE, WebExtension.InstallException.ErrorCodes.ERROR_UNSUPPORTED_ADDON_TYPE -> "这不是扩展（可能是主题或语言包）"
            WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE -> "扩展不兼容这个版本的内核"
            WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED -> "扩展在 Mozilla 黑名单里，已被禁止"
            WebExtension.InstallException.ErrorCodes.ERROR_SOFT_BLOCKED -> "扩展被 Mozilla 软屏蔽"
            WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED -> "已取消"
            WebExtension.InstallException.ErrorCodes.ERROR_POSTPONED -> "扩展正在使用，重启浏览器后完成更新"
            WebExtension.InstallException.ErrorCodes.ERROR_INVALID_DOMAIN -> "不允许从这个网站安装"
            WebExtension.InstallException.ErrorCodes.ERROR_ADMIN_INSTALL_ONLY -> "只允许管理员安装"
            WebExtension.InstallException.ErrorCodes.ERROR_INCORRECT_ID -> "扩展 ID 不对"
            else -> "错误代码 ${ie.code}"
        }
        return e?.message?.takeIf { it.isNotBlank() } ?: e?.javaClass?.simpleName ?: "未知原因"
    }

    /**
     * 完整安装流程。input：AMO 页面链接 / 下载链接 / .xpi 地址 / file:// 路径。
     * 在主线程调用；done(true/false) 在主线程回调。
     */
    fun start(activity: Activity, input: String, referer: String? = null, onInstalled: (WebExtension) -> Unit = {}, done: (Boolean) -> Unit = {}) {
        val scope = kotlinx.coroutines.MainScope()
        val progress = android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val status = android.widget.TextView(activity).apply { text = "正在获取扩展信息…"; setPadding(0, 0, 0, 16) }
        val box = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL; val p = (20 * resources.displayMetrics.density).toInt(); setPadding(p, p / 2, p, 0)
            addView(status); addView(progress)
        }
        val dlg = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("安装火狐扩展").setView(box)
            .setNegativeButton("取消") { _, _ -> scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }.setCancelable(false).show()
        fun fail(msg: String) {
            runCatching { dlg.dismiss() }
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("扩展安装失败").setMessage(msg).setPositiveButton("知道了", null).show()
            done(false)
        }
        scope.launch {
            try {
                val local = input.startsWith("file:")
                val file = if (local) File(Uri.parse(input).path!!) else {
                    val src = resolve(activity, input)
                    status.text = "正在下载 ${src.name ?: "扩展"}…"
                    download(activity, src, referer) { d, t ->
                        activity.runOnUiThread {
                            if (t > 0) { progress.isIndeterminate = false; progress.max = 1000; progress.progress = (d * 1000 / t).toInt() }
                            status.text = "正在下载 ${src.name ?: "扩展"}… ${d / 1024} KB" + if (t > 0) " / ${t / 1024} KB" else ""
                        }
                    }
                }
                val info = withContext(Dispatchers.IO) { readManifest(file) }
                dlg.dismiss()
                val ok = confirm(activity, info)
                if (!ok) { done(false); return@launch }
                install(activity, file, info, onInstalled, done)
            } catch (e: kotlinx.coroutines.CancellationException) {
                runCatching { dlg.dismiss() }; done(false)
            } catch (e: Fail) { fail(e.message ?: "未知原因") } catch (e: Exception) { fail(e.message ?: e.javaClass.simpleName) }
        }
    }

    private suspend fun confirm(activity: Activity, info: Info): Boolean = kotlinx.coroutines.suspendCancellableCoroutine { c ->
        var answered = false
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("添加「${info.name}」？")
            .setMessage("版本 ${info.version.ifBlank { "未知" }}\n\n它需要：\n${describe(info.permissions, info.origins, info.data)}\n\n只安装你信任的扩展。")
            .setPositiveButton("添加") { _, _ -> answered = true; c.resumeWith(Result.success(true)) }
            .setNegativeButton("取消") { _, _ -> answered = true; c.resumeWith(Result.success(false)) }
            .setOnDismissListener { if (!answered) { answered = true; c.resumeWith(Result.success(false)) } }
            .show()
    }

    private fun install(activity: Activity, file: File, info: Info, onInstalled: (WebExtension) -> Unit, done: (Boolean) -> Unit) {
        val ctrl = activity.app.gecko.webExtensionController
        if (info.id != null) approvedIds += info.id
        approveUntil = System.currentTimeMillis() + INSTALL_TIMEOUT_MS
        val toast = android.widget.Toast.makeText(activity, "正在安装「${info.name}」…", android.widget.Toast.LENGTH_SHORT).also { it.show() }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var finished = false
        val r = ctrl.install("file://${file.absolutePath}", WebExtensionController.INSTALLATION_METHOD_FROM_FILE)
        val timeout = Runnable {
            if (finished) return@Runnable
            finished = true; approveUntil = 0
            runCatching { r.cancel() }
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("扩展安装超时")
                .setMessage("内核 90 秒没完成安装。文件已下载好，卡在内核的校验步骤：GeckoView 安装扩展时要联网读取 Mozilla 的扩展黑名单（firefox.settings.services.mozilla.com），网络不通时会一直等。可以开代理后重试。")
                .setPositiveButton("知道了", null).show()
            done(false)
        }
        main.postDelayed(timeout, INSTALL_TIMEOUT_MS)
        r.accept({ e ->
            if (finished) return@accept
            finished = true; main.removeCallbacks(timeout); approveUntil = 0; toast.cancel()
            file.delete()
            if (e != null) { onInstalled(e); android.widget.Toast.makeText(activity, "已安装：${e.metaData.name ?: info.name}", android.widget.Toast.LENGTH_SHORT).show() }
            done(e != null)
        }, { err ->
            if (finished) return@accept
            finished = true; main.removeCallbacks(timeout); approveUntil = 0; toast.cancel()
            info.id?.let { approvedIds.remove(it) }
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("扩展安装失败")
                .setMessage("「${info.name}」：${errorText(err)}").setPositiveButton("知道了", null).show()
            done(false)
        })
    }
}

