package com.vpnautoswitch.module.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ConfigCleaner
import com.vpnautoswitch.module.ModuleContract
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.VpnRule
import com.vpnautoswitch.module.apps.AppInfo
import com.vpnautoswitch.module.apps.AppsRepository
import com.vpnautoswitch.module.system.Engine
import com.vpnautoswitch.module.system.ExternalControl
import com.vpnautoswitch.module.system.HookCounts
import com.vpnautoswitch.module.system.LaunchProbeRecord
import com.vpnautoswitch.module.system.ModuleLog
import com.vpnautoswitch.module.system.RuntimeDiagnostics
import com.vpnautoswitch.module.system.hookCountsFromMap
import com.vpnautoswitch.module.withoutPackages
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * 配置备份的导入与导出。
 *
 * 导出剔除外部控制口令与通知签名密钥；导入保留本机口令、签名密钥与语言偏好，
 * 并从扩展函数挂到 [AppState] 上，调用方仍是 state.exportConfig / importConfig。
 */

/** 导出配置到 SAF 选定的文件；返回是否成功。口令与通知签名密钥不随备份文件外流 */
@SuppressLint("Recycle") // Kotlin use 已关闭流，Lint 误报
internal fun AppState.exportConfig(uri: Uri): Boolean = try {
    val json = JSONObject(config.redactedForMirror().toJson()).toString(2)
    val out = context.contentResolver.openOutputStream(uri) ?: return false
    out.use {
        it.write(json.toByteArray(Charsets.UTF_8))
        it.flush()
    }
    true
} catch (t: Throwable) {
    false
}

/** 从 SAF 选定的文件导入配置；返回是否成功 */
internal fun AppState.importConfig(uri: Uri): Boolean = try {
    val text = context.contentResolver.openInputStream(uri)
        ?.bufferedReader()
        ?.use { it.readText() }
    val parsed = Config.parse(text)
    if (parsed == null) {
        false
    } else {
        // 导入的配置可能来自旧设备，里面会有这台手机没装的应用，先摘掉
        val gone = ConfigCleaner.findMissing(context, parsed)
        val trimmed = if (gone.isEmpty()) parsed else parsed.withoutPackages(gone)
        // 旧配置里可能同一个应用同时在「开」「关」两边，导入时按「关优先」清一次
        val (cleaned, conflicts) = RuleConflicts.normalize(trimmed)
        // 语言属于本机界面偏好，不跟着备份文件走；口令与通知签名密钥已不在导出文件里，
        // 保留本机当前值，避免导入自己的备份反而把凭据清掉
        save(
            cleaned.copy(
                language = L10n.chosenLanguage(),
                externalTokenHash = config.externalTokenHash,
                notifyKey = config.notifyKey,
            )
        )
        refreshDiagnostics()
        if (!conflicts.isEmpty) {
            Toast.makeText(
                context,
                Lf("已清理 %s 个应用 / %s 个 Wi-Fi 的冲突规则", conflicts.apps.size, conflicts.wifi.size),
                Toast.LENGTH_LONG,
            ).show()
        }
        true
    }
} catch (t: Throwable) {
    false
}
