package com.cranecloud.yunsuo.data

import android.content.Context
import android.os.Environment
import com.cranecloud.yunsuo.engine.EngineSettings
import com.cranecloud.yunsuo.engine.ProxyConfig
import com.cranecloud.yunsuo.engine.ProxyType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val engine: EngineSettings = EngineSettings(),
    val downloadDir: String = defaultDir(),
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val speedInBits: Boolean = false,
    val wifiOnly: Boolean = false,
    val wakeLock: Boolean = true,
    val wifiLock: Boolean = true,
    val notifyOnComplete: Boolean = true,
    val clipboardPrompt: Boolean = true,
    val desktopUa: Boolean = false,
) {
    companion object {
        fun defaultDir(): String =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "云梭").absolutePath
    }
}

class SettingsRepo(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state
    val value get() = _state.value

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_state.value)
        _state.value = n
        save(n)
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val e = d.engine
        val desktop = sp.getBoolean("desktopUa", false)
        return AppSettings(
            engine = EngineSettings(
                threads = sp.getInt("threads", e.threads),
                maxConcurrent = sp.getInt("maxConcurrent", e.maxConcurrent),
                advancedMethod = sp.getBoolean("advancedMethod", e.advancedMethod),
                partsPerThread = sp.getInt("partsPerThread", e.partsPerThread),
                workStealing = sp.getBoolean("workStealing", e.workStealing),
                minSplitBytes = sp.getLong("minSplitBytes", e.minSplitBytes),
                globalSpeedLimit = sp.getLong("globalSpeedLimit", 0),
                maxRetries = sp.getInt("maxRetries", e.maxRetries),
                retryDelayMs = sp.getLong("retryDelayMs", e.retryDelayMs),
                stallTimeoutMs = sp.getLong("stallTimeoutMs", e.stallTimeoutMs),
                forceHttp11 = sp.getBoolean("forceHttp11", e.forceHttp11),
                preallocate = sp.getBoolean("preallocate", e.preallocate),
                bufferBytes = sp.getInt("bufferBytes", e.bufferBytes),
                autoRename = sp.getBoolean("autoRename", e.autoRename),
                adaptiveThreads = sp.getBoolean("adaptiveThreads", e.adaptiveThreads),
                userAgent = sp.getString("customUa", null)?.takeIf { it.isNotBlank() }
                    ?: if (desktop) EngineSettings.UA_DESKTOP else EngineSettings.UA_MOBILE,
                proxy = ProxyConfig(
                    type = runCatching { ProxyType.valueOf(sp.getString("proxyType", "NONE")!!) }.getOrDefault(ProxyType.NONE),
                    host = sp.getString("proxyHost", "")!!, port = sp.getInt("proxyPort", 0),
                    user = sp.getString("proxyUser", "")!!, password = sp.getString("proxyPass", "")!!,
                ),
                trustAllCerts = sp.getBoolean("trustAllCerts", false),
            ),
            downloadDir = sp.getString("downloadDir", d.downloadDir)!!,
            theme = runCatching { ThemeMode.valueOf(sp.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM),
            dynamicColor = sp.getBoolean("dynamicColor", true),
            speedInBits = sp.getBoolean("speedInBits", false),
            wifiOnly = sp.getBoolean("wifiOnly", false),
            wakeLock = sp.getBoolean("wakeLock", true),
            wifiLock = sp.getBoolean("wifiLock", true),
            notifyOnComplete = sp.getBoolean("notifyOnComplete", true),
            clipboardPrompt = sp.getBoolean("clipboardPrompt", true),
            desktopUa = desktop,
        )
    }

    private fun save(s: AppSettings) {
        val e = s.engine
        val customUa = e.userAgent.takeIf { it != EngineSettings.UA_DESKTOP && it != EngineSettings.UA_MOBILE } ?: ""
        sp.edit()
            .putInt("threads", e.threads).putInt("maxConcurrent", e.maxConcurrent)
            .putBoolean("advancedMethod", e.advancedMethod).putInt("partsPerThread", e.partsPerThread)
            .putBoolean("workStealing", e.workStealing).putLong("minSplitBytes", e.minSplitBytes)
            .putLong("globalSpeedLimit", e.globalSpeedLimit).putInt("maxRetries", e.maxRetries)
            .putLong("retryDelayMs", e.retryDelayMs).putLong("stallTimeoutMs", e.stallTimeoutMs)
            .putBoolean("forceHttp11", e.forceHttp11).putBoolean("preallocate", e.preallocate)
            .putInt("bufferBytes", e.bufferBytes).putBoolean("autoRename", e.autoRename)
            .putBoolean("adaptiveThreads", e.adaptiveThreads).putString("customUa", customUa)
            .putString("proxyType", e.proxy.type.name).putString("proxyHost", e.proxy.host).putInt("proxyPort", e.proxy.port)
            .putString("proxyUser", e.proxy.user).putString("proxyPass", e.proxy.password)
            .putBoolean("trustAllCerts", e.trustAllCerts)
            .putString("downloadDir", s.downloadDir).putString("theme", s.theme.name)
            .putBoolean("dynamicColor", s.dynamicColor).putBoolean("speedInBits", s.speedInBits)
            .putBoolean("wifiOnly", s.wifiOnly).putBoolean("wakeLock", s.wakeLock).putBoolean("wifiLock", s.wifiLock)
            .putBoolean("notifyOnComplete", s.notifyOnComplete).putBoolean("clipboardPrompt", s.clipboardPrompt)
            .putBoolean("desktopUa", s.desktopUa)
            .apply()
    }
}
