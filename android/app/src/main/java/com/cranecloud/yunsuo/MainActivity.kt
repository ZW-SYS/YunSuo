package com.cranecloud.yunsuo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cranecloud.yunsuo.YunsuoApp.Companion.app
import com.cranecloud.yunsuo.ui.AddDownloadSheet
import com.cranecloud.yunsuo.ui.DetailScreen
import com.cranecloud.yunsuo.ui.HomeScreen
import com.cranecloud.yunsuo.ui.SettingsScreen
import com.cranecloud.yunsuo.ui.YunsuoTheme
import com.cranecloud.yunsuo.ui.extractUrls

sealed class Screen {
    data object Home : Screen()
    data class Detail(val id: String) : Screen()
    data object Settings : Screen()
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Home)
    /** 待添加的链接（来自分享 / 外部打开 / 剪贴板） */
    private var pendingUrls by mutableStateOf<List<String>?>(null)
    private var pendingReferer: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestPermissions()
        handleIntent(intent)
        setContent {
            val s by app.settings.state.collectAsState()
            YunsuoTheme(s.theme, s.dynamicColor) { Root() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        i ?: return
        i.getStringExtra(EXTRA_TASK)?.let { screen = Screen.Detail(it); return }
        val urls = when (i.action) {
            Intent.ACTION_SEND -> extractUrls(i.getStringExtra(Intent.EXTRA_TEXT))
            Intent.ACTION_VIEW -> i.dataString?.let { d ->
                if (d.startsWith("yunsuo:")) extractUrls(d.removePrefix("yunsuo://").removePrefix("yunsuo:").let { java.net.URLDecoder.decode(it, "UTF-8") })
                else listOf(d)
            } ?: emptyList()
            else -> emptyList()
        }
        pendingReferer = i.getStringExtra("extra_referer") ?: i.getStringExtra(Intent.EXTRA_REFERRER)
        if (urls.isNotEmpty()) { pendingUrls = urls; screen = Screen.Home }
    }

    private fun requestPermissions() {
        val need = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    @Composable
    private fun Root() {
        BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                if (targetState != Screen.Home) (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (fadeOut())
                else fadeIn() togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
            },
            label = "nav",
        ) { sc ->
            when (sc) {
                Screen.Home -> HomeScreen(
                    onOpen = { screen = Screen.Detail(it) },
                    onSettings = { screen = Screen.Settings },
                    onAdd = { urls -> pendingUrls = urls },
                )
                is Screen.Detail -> DetailScreen(sc.id, onBack = { screen = Screen.Home })
                Screen.Settings -> SettingsScreen(onBack = { screen = Screen.Home })
            }
        }
        pendingUrls?.let { urls ->
            AddDownloadSheet(
                initialUrls = urls,
                referer = pendingReferer,
                onDismiss = { pendingUrls = null; pendingReferer = null },
            )
        }
    }

    companion object { const val EXTRA_TASK = "task_id" }
}
