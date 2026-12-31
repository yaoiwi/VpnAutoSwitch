package com.vpnautoswitch.module.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.LauncherIcon
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.StatusNotifyReceiver
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.ui.hyper.SectionTitle
import com.vpnautoswitch.module.ui.hyper.SettingsAction
import com.vpnautoswitch.module.ui.hyper.SettingsActionWithArrow
import com.vpnautoswitch.module.ui.hyper.SettingsItemMargin
import com.vpnautoswitch.module.ui.hyper.SettingsSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Album
import top.yukonga.miuix.kmp.icon.extended.Background
import top.yukonga.miuix.kmp.icon.extended.Blocklist
import top.yukonga.miuix.kmp.icon.extended.Carrier
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.HorizontalSplit
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Layers
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Messages
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Pin
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.icon.extended.Theme
import top.yukonga.miuix.kmp.icon.extended.UploadCloud
import top.yukonga.miuix.kmp.icon.extended.VolumeUp
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun LazyListScope.settingsToolsSections(p: SettingsSectionParams) {
    if (p.visible("自动化接口")) item {
        SectionTitle(L("自动化接口"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionWithArrow(
                title = L("Tasker / MacroDroid 控制"),
                icon = MiuixIcons.Notes,
                summary = if (p.state.config.externalTokenHash.isEmpty()) {
                    L("未启用 · 设口令后可用外部广播开关 VPN")
                } else {
                    L("已启用 · 外部广播需带匹配口令")
                },
                onClick = p.onEditExternal,
            )
            SettingsActionWithArrow(
                title = L("探测客户端启动方式"),
                icon = MiuixIcons.Share,
                summary = L("手动连一次客户端，让模块记住它用的启动入口"),
                onClick = p.onProbe,
            )
        }
    }

    if (p.visible("备份与恢复")) item {
        SectionTitle(L("备份与恢复"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionWithArrow(
                title = L("导出配置"),
                icon = MiuixIcons.UploadCloud,
                summary = L("保存为 JSON 文件，方便备份或换机（不含外部控制口令）"),
                onClick = p.onExport,
            )
            SettingsActionWithArrow(
                title = L("导入配置"),
                icon = MiuixIcons.Download,
                summary = L("从备份的 JSON 文件恢复"),
                onClick = p.onImport,
            )
        }
    }

    // 自检和日志挤在同一张卡里：先看结论，结论不够再往下翻原始日志。
    // 分成两个分组时用户会犹豫「发报告该点哪个」，合成一个就没有这个岔路。
    if (p.visible("诊断")) item {
        SectionTitle(L("诊断"))
        var showSelfCheck by remember { mutableStateOf(false) }
        // 自检里点「去客户端适配」时，先关掉自检再开这个弹窗：两个 Dialog 叠着，
        // 返回键只会关掉上面那个，用户会以为下面那份还开着
        var showClientAdapter by remember { mutableStateOf(false) }
        AppCard(modifier = Modifier.fillMaxWidth()) {
            // 三处「复制」拿到的东西不一样，标题里带行数：
            // 点之前就知道这份是不是全的，不用点完再猜
            val lines = p.state.diagnostics.log.lines().filter { it.isNotBlank() }
            // 一键拿走：结论、检查项、设备信息和全部日志都在这一份里，
            // 不用先开弹窗复制、再滚到日志区复制一次
            SettingsActionWithArrow(
                title = Lf("复制全部（报告 + %s 行日志）", lines.size),
                icon = MiuixIcons.Copy,
                summary = L("结论、检查项、设备信息和全部日志，一份贴进 issue"),
                onClick = {
                    p.state.refreshDiagnostics()
                    val logCount = p.state.diagnostics.log.lines().count { it.isNotBlank() }
                    val text = DiagnosticsReport.buildText(
                        p.state.diagnostics,
                        p.state.config,
                        fullLog = true,
                    )
                    val cm = p.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    // 剪贴板偶尔会被系统拒绝（个别 ROM 在后台限制），
                    // 失败时别让用户以为已经复制好了
                    val copied = try {
                        cm.setPrimaryClip(ClipData.newPlainText("VpnAutoSwitch", text))
                        true
                    } catch (t: Throwable) {
                        false
                    }
                    Toast.makeText(
                        p.context,
                        if (copied) {
                            Lf("已复制：报告 + 全部日志（%s 行）", logCount)
                        } else {
                            L("复制失败，可以改用日志区的导出")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            // 排在自检前面：用户最该点的是它，放下面还得先滚过去
            SettingsActionWithArrow(
                title = L("一键自检"),
                icon = MiuixIcons.Info,
                summary = L("检查模块、VPN 客户端、网络规则与最近失败"),
                onClick = {
                    p.state.refreshDiagnostics()
                    showSelfCheck = true
                },
            )
            SettingsActionWithArrow(
                title = if (p.showLog) L("收起运行日志") else L("展开运行日志"),
                icon = MiuixIcons.Notes,
                // 这个数字是日志总行数，不是界面上能看到的行数——写「最近」会被理解成
                // 「只显示这么多」，和「复制了全部」对不上
                summary = if (lines.isEmpty()) L("暂无记录") else Lf("共 %s 条", lines.size),
                onClick = p.onToggleLog,
            )
            // 日志和报告常常被贴进 issue，而 SSID 里带着姓名、房号、公司名。
            // 默认遮起来，需要自己看原文时再打开
            SettingsSwitch(
                title = L("显示完整 Wi-Fi 名称"),
                summary = if (p.state.config.fullSsid) {
                    L("日志和报告里写完整名称。贴到公开场合前留意一下")
                } else {
                    L("日志和报告里遮成 Ho***Fi(8)，避免贴出去时带上家庭或公司名称")
                },
                icon = MiuixIcons.Show,
                checked = p.state.config.fullSsid,
                onCheckedChange = { p.state.save(p.state.config.copy(fullSsid = it)) },
            )
            if (p.showLog) {
                // 从自检弹窗点「看全部日志」过来时，日志刚展开、还在屏幕外，
                // 这里把它顶进视野，不然用户会以为按钮没反应
                val bring = remember { BringIntoViewRequester() }
                LaunchedEffect(p.openLogSignal) {
                    if (p.openLogSignal > 0) {
                        try {
                            // 等一帧，让展开后的日志块先完成布局，不然没东西可顶
                            withFrameNanos { }
                            bring.bringIntoView()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 顶不动就算了，用户往下滚一下也能看到
                        }
                    }
                }
                // 必须是 Column 不是 Box：LogBody 的根级元素有好几个，
                // 放进 Box 会全部叠在同一位置
                Column(modifier = Modifier.bringIntoViewRequester(bring)) {
                    LogBody(state = p.state, lines = lines, context = p.context, onRefresh = p.onRefresh)
                }
            }
        }
        if (showSelfCheck) {
            SelfCheckDialog(
                state = p.state,
                onDismiss = { showSelfCheck = false },
                onOpenLog = p.onOpenLog,
                onAction = { action ->
                    when (action) {
                        CheckAction.OpenLog -> {
                            showSelfCheck = false
                            p.onOpenLog()
                        }
                        CheckAction.OpenLsposed -> {
                            if (!p.state.openLsposed()) {
                                Toast.makeText(p.context, L("没有找到框架管理器（LSPosed / Vector）"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        CheckAction.OpenClientAdapter -> {
                            showSelfCheck = false
                            showClientAdapter = true
                        }
                        CheckAction.OpenVpnSettings -> {
                            if (!p.state.openVpnSettings()) {
                                Toast.makeText(p.context, L("打不开系统 VPN 设置"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        is CheckAction.OpenAppDetails -> {
                            if (!p.state.openAppDetails(action.pkg)) {
                                Toast.makeText(p.context, L("打不开应用信息"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        CheckAction.OpenBatteryOptimization -> {
                            if (!p.state.openBatteryOptimization()) {
                                Toast.makeText(p.context, L("打不开电池优化设置"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        is CheckAction.OpenNotificationSettings -> {
                            if (!p.state.openNotificationSettings(action.pkg)) {
                                Toast.makeText(p.context, L("打不开通知设置"), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            )
        }
        if (showClientAdapter) {
            ClientAdapterDialog(p.state) { showClientAdapter = false }
        }
    }
}
