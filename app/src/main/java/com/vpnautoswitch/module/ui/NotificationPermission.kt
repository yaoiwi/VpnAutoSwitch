package com.vpnautoswitch.module.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 通知权限申请入口：由 MainActivity 用 ActivityResultContracts 注册并提供。
 *
 * 默认空实现，避免预览/单测里直接调用过时 API；设置页打开通知开关时通过这里弹授权框，
 * 拒绝后的回弹与提示统一在 MainActivity 的结果回调里处理。
 */
internal val LocalNotifyPermissionRequester = staticCompositionLocalOf<() -> Unit> { {} }

/** 在 Composable 作用域取出一个可传给非 Composable 回调的权限申请函数 */
@Composable
internal fun rememberNotificationPermissionRequester(context: Context): () -> Unit {
    val launch = LocalNotifyPermissionRequester.current
    return request@{
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@request
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return@request
        }
        launch()
    }
}
