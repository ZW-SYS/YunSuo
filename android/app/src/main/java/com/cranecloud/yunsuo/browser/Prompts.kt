package com.cranecloud.yunsuo.browser

import android.Manifest
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import java.util.Calendar

/** 网页对话框（alert / confirm / prompt / 下拉选择 / 日期 / 登录 / 上传文件 / 弹窗）和网站权限。用系统对话框实现。 */
class Prompts(private val b: BrowserController) {
    private val act get() = b.activity
    private fun builder() = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    fun delegate(t: Tab) = object : PromptDelegate {
        override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            builder().setTitle(prompt.title?.takeIf { it.isNotBlank() } ?: t.host ?: "网页提示").setMessage(prompt.message)
                .setPositiveButton("确定", null).setOnDismissListener { r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            var done = false
            builder().setTitle(prompt.title?.takeIf { it.isNotBlank() } ?: t.host ?: "网页提示").setMessage(prompt.message)
                .setPositiveButton("确定") { _, _ -> done = true; r.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE)) }
                .setNegativeButton("取消") { _, _ -> done = true; r.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE)) }
                .setOnDismissListener { if (!done) r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val input = EditText(act).apply { setText(prompt.defaultValue.orEmpty()) }
            var done = false
            builder().setTitle(prompt.title?.takeIf { it.isNotBlank() } ?: t.host ?: "网页提示").setMessage(prompt.message).setView(pad(input))
                .setPositiveButton("确定") { _, _ -> done = true; r.complete(prompt.confirm(input.text.toString())) }
                .setNegativeButton("取消", null)
                .setOnDismissListener { if (!done) r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val user = EditText(act).apply { hint = "用户名"; setText(prompt.authOptions.username.orEmpty()) }
            val pass = EditText(act).apply { hint = "密码"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(user); addView(pass) }
            var done = false
            builder().setTitle(prompt.title ?: "需要登录").setMessage(prompt.message).setView(box)
                .setPositiveButton("登录") { _, _ -> done = true; r.complete(prompt.confirm(user.text.toString(), pass.text.toString())) }
                .setNegativeButton("取消", null)
                .setOnDismissListener { if (!done) r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            // 展开 optgroup
            val flat = ArrayList<PromptDelegate.ChoicePrompt.Choice>()
            fun walk(list: Array<PromptDelegate.ChoicePrompt.Choice>?) { list?.forEach { c -> if (c.items != null) walk(c.items) else if (!c.separator) flat += c } }
            walk(prompt.choices)
            val labels = flat.map { it.label }.toTypedArray()
            var done = false
            val bd = builder().setTitle(prompt.title?.takeIf { it.isNotBlank() } ?: prompt.message)
            when (prompt.type) {
                PromptDelegate.ChoicePrompt.Type.MULTIPLE -> {
                    val checked = flat.map { it.selected }.toBooleanArray()
                    bd.setMultiChoiceItems(labels, checked) { _, i, v -> checked[i] = v }
                        .setPositiveButton("确定") { _, _ -> done = true; r.complete(prompt.confirm(flat.filterIndexed { i, _ -> checked[i] }.map { it.id }.toTypedArray())) }
                        .setNegativeButton("取消", null)
                }
                PromptDelegate.ChoicePrompt.Type.SINGLE -> {
                    bd.setSingleChoiceItems(labels, flat.indexOfFirst { it.selected }) { d, i ->
                        if (!flat[i].disabled) { done = true; r.complete(prompt.confirm(flat[i])); d.dismiss() }
                    }
                }
                else -> bd.setItems(labels) { _, i -> done = true; r.complete(prompt.confirm(flat[i])) }
            }
            bd.setOnDismissListener { if (!done) r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val c = Calendar.getInstance()
            var done = false
            val dismiss = android.content.DialogInterface.OnDismissListener { if (!done) r.complete(prompt.dismiss()) }
            fun two(n: Int) = n.toString().padStart(2, '0')
            when (prompt.type) {
                PromptDelegate.DateTimePrompt.Type.TIME -> TimePickerDialog(act, { _, h, m -> done = true; r.complete(prompt.confirm("${two(h)}:${two(m)}")) },
                    c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).apply { setOnDismissListener(dismiss) }.show()
                else -> DatePickerDialog(act, { _, y, mo, d ->
                    val date = "$y-${two(mo + 1)}-${two(d)}"
                    when (prompt.type) {
                        PromptDelegate.DateTimePrompt.Type.MONTH -> { done = true; r.complete(prompt.confirm("$y-${two(mo + 1)}")) }
                        PromptDelegate.DateTimePrompt.Type.WEEK -> {
                            val cal = Calendar.getInstance().apply { set(y, mo, d); minimalDaysInFirstWeek = 4; firstDayOfWeek = Calendar.MONDAY }
                            done = true; r.complete(prompt.confirm("$y-W${two(cal.get(Calendar.WEEK_OF_YEAR))}"))
                        }
                        PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL -> {
                            TimePickerDialog(act, { _, h, m -> done = true; r.complete(prompt.confirm("${date}T${two(h)}:${two(m)}")) },
                                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).apply { setOnDismissListener(dismiss) }.show()
                            return@DatePickerDialog
                        }
                        else -> { done = true; r.complete(prompt.confirm(date)) }
                    }
                }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply {
                    setOnDismissListener { if (!done && prompt.type != PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL) r.complete(prompt.dismiss()) }
                }.show()
            }
            return r
        }

        override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val input = EditText(act).apply { setText(prompt.defaultValue ?: "#000000") }
            var done = false
            builder().setTitle("选择颜色（#RRGGBB）").setView(pad(input))
                .setPositiveButton("确定") { _, _ -> done = true; r.complete(prompt.confirm(input.text.toString().trim())) }
                .setNegativeButton("取消", null).setOnDismissListener { if (!done) r.complete(prompt.dismiss()) }.show()
            return r
        }

        override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            b.cb.chooseFile(prompt.mimeTypes ?: arrayOf("*/*"), prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE) { uris ->
                r.complete(if (uris.isNullOrEmpty()) prompt.dismiss() else if (uris.size == 1) prompt.confirm(act, uris[0]) else prompt.confirm(act, uris))
            }
            return r
        }

        override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> {
            // 非用户手势打开的新窗口
            if (b.settings.blockPopups) { t.popupsBlocked++; return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY)) }
            return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
        }

        override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse> {
            // 开了成人弹窗规则时，不让网页用「确定离开吗」挽留
            if (b.settings.adBlock && b.settings.adultAdBlock) return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
            val r = GeckoResult<PromptResponse>()
            var done = false
            builder().setTitle("离开这个页面？").setMessage("这个网页可能有没保存的内容。")
                .setPositiveButton("离开") { _, _ -> done = true; r.complete(prompt.confirm(AllowOrDeny.ALLOW)) }
                .setNegativeButton("留下") { _, _ -> done = true; r.complete(prompt.confirm(AllowOrDeny.DENY)) }
                .setOnDismissListener { if (!done) r.complete(prompt.confirm(AllowOrDeny.DENY)) }.show()
            return r
        }

        override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            var done = false
            builder().setTitle("重新提交表单？").setMessage("刷新会再次发送刚才提交的数据。")
                .setPositiveButton("重新提交") { _, _ -> done = true; r.complete(prompt.confirm(AllowOrDeny.ALLOW)) }
                .setNegativeButton("取消") { _, _ -> done = true; r.complete(prompt.confirm(AllowOrDeny.DENY)) }
                .setOnDismissListener { if (!done) r.complete(prompt.confirm(AllowOrDeny.DENY)) }.show()
            return r
        }

        override fun onSharePrompt(session: GeckoSession, prompt: PromptDelegate.SharePrompt): GeckoResult<PromptResponse> {
            val text = listOfNotNull(prompt.title, prompt.text, prompt.uri).filter { it.isNotBlank() }.joinToString("\n")
            runCatching { act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "分享")) }
            return GeckoResult.fromValue(prompt.confirm(PromptDelegate.SharePrompt.Result.SUCCESS))
        }
    }

    private fun pad(v: android.view.View) = LinearLayout(act).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(v, LinearLayout.LayoutParams(-1, -2)) }

    // ───────────── 网站权限 ─────────────

    private fun ask(t: Tab, what: String, onResult: (Boolean, Boolean) -> Unit) {
        // 无痕标签不把选择写到磁盘
        val remember = android.widget.CheckBox(act).apply { text = "记住这个网站的选择"; visibility = if (t.incognito) android.view.View.GONE else android.view.View.VISIBLE }
        var done = false
        builder().setTitle(t.host ?: "网页").setMessage("想要$what").setView(pad(remember))
            .setPositiveButton("允许") { _, _ -> done = true; onResult(true, remember.isChecked && !t.incognito) }
            .setNegativeButton("拒绝") { _, _ -> done = true; onResult(false, remember.isChecked && !t.incognito) }
            .setOnDismissListener { if (!done) onResult(false, false) }.show()
    }

    private fun hostOf(uri: String?) = runCatching { Uri.parse(uri).host?.lowercase() }.getOrNull()

    fun permissions(t: Tab) = object : PermissionDelegate {
        override fun onContentPermissionRequest(session: GeckoSession, perm: ContentPermission): GeckoResult<Int> {
            val s = b.settings
            val host = hostOf(perm.uri)
            val site = b.store.site(host)
            fun v(ok: Boolean) = GeckoResult.fromValue(if (ok) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)
            return when (perm.permission) {
                PermissionDelegate.PERMISSION_GEOLOCATION -> {
                    when (site?.location ?: s.permLocation) {
                        "allow" -> v(true)
                        "block" -> v(false)
                        else -> GeckoResult<Int>().also { r ->
                            ask(t, "获取你的位置") { ok, rem ->
                                if (rem && host != null) b.store.setSite((site ?: SiteSetting(host)).copy(location = if (ok) "allow" else "block"))
                                r.complete(if (ok) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)
                            }
                        }
                    }
                }
                PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> v(false)
                PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> v(true)
                PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE -> v((site?.autoplay ?: s.autoplay) == "allow")
                PermissionDelegate.PERMISSION_PERSISTENT_STORAGE, PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
                PermissionDelegate.PERMISSION_STORAGE_ACCESS -> v(true)
                else -> v(false)
            }
        }

        override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback) {
            val list = permissions?.toList().orEmpty()
            if (list.isEmpty()) { callback.grant(); return }
            b.cb.requestAndroidPermissions(list.toTypedArray()) { ok -> if (ok) callback.grant() else callback.reject() }
        }

        override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<out PermissionDelegate.MediaSource>?, audio: Array<out PermissionDelegate.MediaSource>?, callback: PermissionDelegate.MediaCallback) {
            val s = b.settings
            val host = hostOf(uri)
            val site = b.store.site(host)
            val cam = video?.firstOrNull { it.source == PermissionDelegate.MediaSource.SOURCE_CAMERA } ?: video?.firstOrNull()
            val mic = audio?.firstOrNull()
            val camMode = site?.camera ?: s.permCamera
            val micMode = site?.mic ?: s.permMic
            if ((cam != null && camMode == "block") || (mic != null && micMode == "block")) { callback.reject(); return }
            val what = listOfNotNull(cam?.let { "使用摄像头" }, mic?.let { "使用麦克风" }).joinToString("和")
            val allowAll = (cam == null || camMode == "allow") && (mic == null || micMode == "allow")
            fun grant() {
                val need = listOfNotNull(cam?.let { Manifest.permission.CAMERA }, mic?.let { Manifest.permission.RECORD_AUDIO })
                b.cb.requestAndroidPermissions(need.toTypedArray()) { ok -> if (ok) callback.grant(cam, mic) else callback.reject() }
            }
            if (allowAll) { grant(); return }
            ask(t, what) { ok, rem ->
                if (rem && host != null) b.store.setSite((site ?: SiteSetting(host)).copy(
                    camera = if (cam != null) (if (ok) "allow" else "block") else site?.camera,
                    mic = if (mic != null) (if (ok) "allow" else "block") else site?.mic))
                if (ok) grant() else callback.reject()
            }
        }
    }
}
