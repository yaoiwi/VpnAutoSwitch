package com.vpnautoswitch.module.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vpnautoswitch.module.apps.AppInfo
import com.vpnautoswitch.module.ui.hyper.BarBackdropContent
import com.vpnautoswitch.module.ui.hyper.BarBlurHost
import com.vpnautoswitch.module.ui.hyper.IslandTopBar
import com.vpnautoswitch.module.ui.hyper.PageList
import com.vpnautoswitch.module.ui.hyper.SectionTitle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AppPickerScreen(state: AppState) {
    BackHandler { state.closePicker() }

    var query by remember { mutableStateOf("") }
    val single = state.pickerMode == AppState.MODE_SINGLE ||
        state.pickerMode == AppState.MODE_RULE_CLIENT
    val offMode = state.pickerMode == AppState.MODE_OFF
    val bgMode = state.pickerMode == AppState.MODE_BG_APPS
    val ruleMode = state.pickerMode == AppState.MODE_RULE_TARGETS ||
        state.pickerMode == AppState.MODE_RULE_CLIENT
    val bgEditable = bgMode && state.config.closeOnBackground

    val title = when {
        state.pickerMode == AppState.MODE_RULE_CLIENT -> L("选择这一组的 VPN")
        state.pickerMode == AppState.MODE_RULE_TARGETS -> L("这一组的目标应用")
        bgMode -> L("退出后自动断开 · 生效应用")
        single -> L("选择默认 VPN")
        offMode -> L("打开时关闭 VPN")
        else -> L("选择目标应用")
    }

    val allowedTargets = remember(state.config) { state.config.allTargets() }
    val shown = remember(state.apps, query, single, state.pickerSelection, bgMode, allowedTargets) {
        val q = query.trim().lowercase()
        val candidates = if (bgMode) state.apps.filter { it.packageName in allowedTargets } else state.apps
        val filtered = if (q.isEmpty()) {
            candidates
        } else {
            candidates.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        // 已选中的应用置顶：勾选后立刻跳到最前面，取消后回到原来的位置。
        val picked = state.pickerSelection
        filtered.sortedWith(
            compareBy<AppInfo> { if (picked.contains(it.packageName)) 0 else 1 }
                .thenBy { if (single) !it.hasVpnService else false }
        )
    }

    val scrollBehavior = MiuixScrollBehavior()

    BarBlurHost(enabled = true, captureForEffects = true, liquidGlassEnabled = true) {
        Scaffold(
            containerColor = MiuixTheme.colorScheme.surface,
            topBar = {
                IslandTopBar(
                    title = title,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        IconButton(onClick = { state.closePicker() }) {
                            Icon(MiuixIcons.Back, contentDescription = L("返回"))
                        }
                    },
                    actions = {
                        AppButton(text = L("完成"), onClick = { state.confirmPicker() })
                    },
                )
            },
        ) { padding ->
            BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                PageList(
                    scrollBehavior = scrollBehavior,
                    padding = padding,
                    bottomInset = 0.dp,
                ) {
                    item {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            label = L("搜索应用"),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp),
                        )
                        if (bgMode) {
                            Text(
                                text = if (bgEditable) {
                                    L("只有勾选的应用退到后台时才会自动断开；未勾选（包括从未设置过）的应用不会生效。") +
                                        L("这里只列出已配置的目标应用。")
                                } else {
                                    L("总开关还没打开：请先到「设置 → 退出后自动断开」打开总开关，再回来勾选。") +
                                        L("现在可以查看名单，但不能修改。")
                                },
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                fontSize = 12.sp,
                                color = if (bgEditable) {
                                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                                } else {
                                    MiuixTheme.colorScheme.primary
                                },
                            )
                        }
                        if (offMode) {
                            Text(
                                text = L("打开这些应用时，如果 VPN 正在连接就自动断开，并在它们退出前保持关闭。") +
                                    L("与「目标应用」重叠时以关闭为准。"),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        if (ruleMode) {
                            Text(
                                text = L("打开这些应用时改用这一组的客户端。同一个应用只能属于一个组，") +
                                    L("选中后会从别的组里移出。"),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }

                    // 选默认 VPN 时，把已安装的常见客户端提到最前面，
                    // 省得在几百个应用里翻包名
                    if (single && query.isBlank()) {
                        val presets = VpnClientPresets.installed(state.apps.map { it.packageName })
                        if (presets.isNotEmpty()) {
                            item {
                                SectionTitle(L("已安装的常见客户端"))
                                AppCard(modifier = Modifier.fillMaxWidth()) {
                                    presets.forEach { preset ->
                                        val app = state.apps.firstOrNull {
                                            it.packageName == preset.packageName
                                        }
                                        if (app != null) {
                                            AppRow(
                                                app = app,
                                                selected = state.pickerSelection
                                                    .contains(preset.packageName),
                                                showCheckbox = false,
                                                onClick = {
                                                    state.toggleSelection(preset.packageName)
                                                    state.confirmPicker()
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.appsLoading && state.apps.isEmpty()) {
                        item {
                            Text(
                                text = L("正在加载应用列表…"),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    } else if (shown.isEmpty()) {
                        item {
                            Text(
                                text = if (bgMode && allowedTargets.isEmpty()) {
                                    L("还没有目标应用，请先到「应用」页或规则组里添加目标应用")
                                } else {
                                    L("没有匹配的应用")
                                },
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }

                    // 多选时按「第三方 / 系统」分两组：几百个预装应用堆在一起，
                    // 找自己的 App 要翻很久。单选（选 VPN 客户端）保持一张表，
                    // 否则「已安装的常见客户端」会被拆散。
                    val userApps = if (single) shown else shown.filter { !it.isSystem }
                    val systemApps = if (single) emptyList() else shown.filter { it.isSystem }

                    if (userApps.isNotEmpty() || single) {
                        item {
                            SectionTitle(if (single) L("全部应用") else L("应用"))
                            AppCard(modifier = Modifier.fillMaxWidth()) {
                                userApps.forEach { app ->
                                    Box(modifier = Modifier.alpha(if (bgMode && !bgEditable) 0.45f else 1f)) {
                                        AppRow(
                                            app = app,
                                            selected = state.pickerSelection.contains(app.packageName),
                                            showCheckbox = !single,
                                            onClick = {
                                                if (!bgMode || bgEditable) {
                                                    state.toggleSelection(app.packageName)
                                                    if (single) state.confirmPicker()
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (systemApps.isNotEmpty()) {
                        item {
                            SectionTitle(L("系统应用"))
                            AppCard(modifier = Modifier.fillMaxWidth()) {
                                systemApps.forEach { app ->
                                    Box(modifier = Modifier.alpha(if (bgMode && !bgEditable) 0.45f else 1f)) {
                                        AppRow(
                                            app = app,
                                            selected = state.pickerSelection.contains(app.packageName),
                                            showCheckbox = true,
                                            onClick = {
                                                if (!bgMode || bgEditable) {
                                                    state.toggleSelection(app.packageName)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(
    app: AppInfo,
    selected: Boolean,
    showCheckbox: Boolean,
    onClick: () -> Unit,
) {
    val icon = rememberAppIcon(app.packageName, app.activityName)
    BasicComponent(
        title = app.label,
        summary = if (app.hasVpnService) Lf("%s · 支持 VpnService", app.packageName) else app.packageName,
        startAction = {
            if (icon != null) {
                Icon(
                    bitmap = icon,
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(38.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = app.label.firstOrNull()?.toString() ?: "?",
                        fontSize = 16.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        },
        endActions = {
            if (showCheckbox) {
                Checkbox(
                    state = if (selected) ToggleableState.On else ToggleableState.Off,
                    onClick = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        },
        insideMargin = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        onClick = onClick,
    )
}
