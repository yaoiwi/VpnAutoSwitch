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
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.LauncherIcon
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.ui.hyper.SectionTitle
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LogBody(
    state: AppState,
    lines: List<String>,
    context: Context,
    onRefresh: () -> Unit,
) {
    var onlyAbnormal by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(LogFilter.Tab.ALL) }
    val shown = LogFilter.select(lines, onlyAbnormal, tab)
    val copyText = shown.joinToString("\n")
    val copyLog = {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("VpnAutoSwitch", copyText))
        Toast.makeText(context, Lf("已复制 %s 条", shown.size), Toast.LENGTH_SHORT).show()
    }
    // 导出走系统的「新建文档」：不需要存储权限，位置由用户自己选。
    // 导出的是模块内存里的完整日志（最多 1500 行），不是界面上这 60 条——
    // 「打开应用 → 连不上 → 又试了几轮」的全过程往往前面几十行才是关键，
    // 只导界面这一屏，等于让用户把最重要的部分截掉再发出来。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        state.requestFullLog { full ->
            // 模块没响应（没注入 / 旧版本）时退回界面这一份，别让用户什么都没拿到
            val text = full.ifBlank { copyText }
            val ok = try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray())
                }
                true
            } catch (t: Throwable) {
                false
            }
            val count = text.lines().count { it.isNotBlank() }
            Toast.makeText(
                context,
                when {
                    !ok -> L("导出失败")
                    full.isBlank() -> Lf("模块未响应，已导出界面上这 %s 条", count)
                    else -> Lf("已导出完整日志（%s 条）", count)
                },
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    // 英文界面下日志正文仍是模块写的中文，先说明一下，免得用户以为漏翻
    if (L10n.usesEnglish()) {
        Text(
            text = L("运行日志正文始终为中文，便于对照排查；界面上的标签与按钮会随语言切换。"),
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 「复制」带上是多少条：「导出完整日志」和它拿到的量差得很远，
        // 两个都叫「复制/导出」时用户分不清哪个是全的
        AppButton(
            text = if (shown.isEmpty()) L("复制 0 条") else Lf("复制 %s 条", shown.size),
            onClick = copyLog,
            modifier = Modifier.weight(1f),
        )
        AppButton(
            text = L("分享"),
            onClick = {
                shareText(
                    context,
                    L("VpnAutoSwitch 运行日志"),
                    // 只发筛选后正在看的那部分；用户点「只看异常」时，发出去的也就是异常行
                    copyText,
                )
            },
            modifier = Modifier.weight(1f),
        )
    }
    // 两行之间要留空：miuix 按钮自带高度，贴着排会连成一整块
    Spacer(modifier = Modifier.height(2.dp))
    // 拆成两行：改名后比原来的「导出全部」长两个字，四个挤一行窄屏会被截成「导出完整…」
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppButton(
            text = L("导出完整日志"),
            onClick = { exportLauncher.launch("vpn-autoswitch-log.txt") },
            modifier = Modifier.weight(1f),
        )
        AppButton(
            text = L("刷新"),
            onClick = onRefresh,
            modifier = Modifier.weight(1f),
        )
    }
    // 类别只用文字标签：五个按钮在窄屏上会挤成一团，标签点起来更快也更安静
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LogFilter.Tab.values().forEach { candidate ->
            val selected = candidate == tab
            Text(
                text = candidate.label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MiuixTheme.colorScheme.onSurface
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                modifier = Modifier
                    .selectable(
                        selected = selected,
                        role = Role.Tab,
                    ) { tab = candidate }
                    .padding(vertical = 4.dp),
            )
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppButton(
            text = if (onlyAbnormal) L("只看异常 ✓") else L("只看异常"),
            onClick = { onlyAbnormal = !onlyAbnormal },
        )
        Text(
            text = if (onlyAbnormal || tab != LogFilter.Tab.ALL) {
                Lf("筛出 %s / %s 条", shown.size, lines.size)
            } else {
                Lf("共 %s 条，显示最近 60 条", lines.size)
            },
            fontSize = 11.sp,
            // weight 把「清空」推到最右，按钮不会跟着文字长度左右乱跳
            modifier = Modifier.weight(1f).align(Alignment.CenterVertically),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AppButton(
            text = L("清空"),
            onClick = {
                state.clearLog()
                Toast.makeText(context, L("日志已清空"), Toast.LENGTH_SHORT).show()
            },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = {}, onLongClick = copyLog)
            .padding(horizontal = 18.dp, vertical = 4.dp),
    ) {
        Text(
            text = L("长按复制当前列表"),
            fontSize = 10.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = when {
                lines.isEmpty() -> L("暂无日志。模块加载 / 开关 VPN / 进程结束都会记录在这里。")
                shown.isEmpty() -> L("没有匹配的异常行，点「只看异常」可切回全部日志。")
                else -> LogPolicy.tailWithHeader(shown, 60).joinToString("\n")
            },
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
