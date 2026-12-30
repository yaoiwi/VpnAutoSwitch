package com.vpnautoswitch.module

import android.Manifest
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.vpnautoswitch.module.ui.App
import com.vpnautoswitch.module.ui.AppState
import com.vpnautoswitch.module.ui.Diagnostics
import com.vpnautoswitch.module.ui.L
import com.vpnautoswitch.module.ui.L10n
import com.vpnautoswitch.module.ui.LocalNotifyPermissionRequester
import com.vpnautoswitch.module.ui.Screen
import com.vpnautoswitch.module.ui.isDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class MainActivity : ComponentActivity() {

    private var appState: AppState? = null

    /** 当前是否在前台；后台时停掉 15 秒兜底轮询，别让隐藏的 Activity 继续读设置和日志 */
    private var resumed by mutableStateOf(false)

    /** 通知权限申请：拒绝时把开关回弹并提示，避免「开关是开的、通知栏却空的」 */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            StatusNotifyReceiver.replay(this)
        } else {
            appState?.let { state ->
                if (state.config.statusNotification) {
                    state.save(state.config.copy(statusNotification = false))
                }
            }
            Toast.makeText(
                this,
                L("未获得通知权限，常驻状态通知已保持关闭"),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.init(this)
        // 语言以界面偏好（ui_prefs）为准，同时写进配置：模块跑在 system_server，
        // 读不到 ui_prefs，只能靠配置里这份语言值决定 Toast 用中文还是英文。
        // 首次启动还要生成通知广播签名密钥，供 Android 14 以下的接收器校验来源。
        val cfg = Config.load(this)
        if (cfg.language != L10n.chosenLanguage() || cfg.notifyKey.isEmpty()) {
            Config.save(
                this,
                cfg.copy(
                    language = L10n.chosenLanguage(),
                    notifyKey = cfg.notifyKey.ifEmpty { NotifySignature.newKey() },
                ),
            )
        }
        enableEdgeToEdge()
        // 模块可能在 App 没运行时更新过状态，广播收不到就只剩这一份记录，进门先补一次。
        // 开关已经关掉的情况不能照着旧快照发，那会让「关掉通知」看起来没生效。
        if (Config.load(this).statusNotification) {
            StatusNotifyReceiver.replay(this)
        } else {
            StatusNotifyReceiver.cancel(this)
        }
        setContent {
            val state = remember {
                AppState(this@MainActivity).also { appState = it }
            }

            // 停留本界面时的刷新策略：
            //  - Settings.Secure 里那几个键被写时系统会通知观察者 → 立刻刷新（事件驱动）
            //  - 15 秒的兜底只做两件不写设置的事：让「心跳 N 秒前」这个相对时间继续走，
            //    以及网络类型变化（Wi-Fi ↔ 移动数据）
            //  - 只在 Activity 处于前台（RESUMED）时跑：退到后台后 Activity 还活着，
            //    协程若不停，会一直读 Settings、解析日志、查 PackageManager
            // 以前是固定 5 秒整轮读一遍，一天上万次，每次都要解析日志、查 PackageManager。
            DisposableEffect(Unit) {
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        state.requestRefresh()
                    }
                }
                val resolver = contentResolver
                Diagnostics.WATCHED_KEYS.forEach { key ->
                    resolver.registerContentObserver(
                        Settings.Secure.getUriFor(key), false, observer,
                    )
                }
                onDispose { resolver.unregisterContentObserver(observer) }
            }

            LaunchedEffect(Unit) {
                // 1.9.3 起通知改由本应用发，Android 13 需要运行时授权。
                // 开关在旧版本就打开过的用户不会触发 onCheckedChange，这里补一次，
                // 否则升级上来会「开关是开的、通知栏什么都没有」。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    state.config.statusNotification &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            LaunchedEffect(resumed) {
                if (!resumed) return@LaunchedEffect
                while (isActive) {
                    delay(15_000)
                    if (resumed && state.screen is Screen.Main) {
                        state.refreshDiagnostics()
                    }
                }
            }

            // 应用内切换深浅色时，状态栏 / 导航栏图标也要跟着反色
            val dark = isDarkTheme(state.config.darkMode)
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = if (dark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (dark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
            }

            CompositionLocalProvider(
                LocalNotifyPermissionRequester provides {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
            ) {
                App(state)
            }
        }
    }

    override fun onDestroy() {
        appState?.dispose()
        appState = null
        super.onDestroy()
    }
}
