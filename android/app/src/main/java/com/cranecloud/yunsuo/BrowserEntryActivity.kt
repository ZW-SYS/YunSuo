package com.cranecloud.yunsuo

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.cranecloud.yunsuo.ui.extractUrls

/**
 * 系统分享面板 / 「用…打开」里的第二个入口「云梭浏览器」：
 * 收到 ACTION_SEND（text/plain）或 ACTION_VIEW（http/https）后，转给 MainActivity 在内置浏览器新标签打开。
 * 分享的文字里没有链接时，按搜索词打开。
 */
class BrowserEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val target = when (i?.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND -> {
                val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                extractUrls(text).firstOrNull() ?: text.takeIf { it.isNotBlank() }?.take(500)
            }
            else -> null
        }
        if (!target.isNullOrBlank()) {
            startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_URL).putExtra("url", target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
        finish()
    }
}
