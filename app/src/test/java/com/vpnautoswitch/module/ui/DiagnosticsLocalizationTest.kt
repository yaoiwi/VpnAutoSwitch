package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.system.HookHealth
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsLocalizationTest {

    @After
    fun restore() {
        L10n.selectForTest(L10n.LANG_SYSTEM)
    }

    private val now = System.currentTimeMillis()

    private fun sampleDiagnostics() = Diagnostics(
        heartbeat = now - 2_000L,
        moduleVersion = BuildConfig.VERSION_CODE,
        moduleState = DiagnosticsPolicy.ModuleState.CURRENT,
        vpnPackage = "com.example.vpn",
        vpnInstalled = true,
        vpnEnabled = true,
        vpnHasService = true,
        activeRule = "target",
        ruleDetail = "目标应用在前台：YouTube 等 3 个",
        ruleTrace = "已排除：暂停 · Wi-Fi关",
        blocked = "已发出第 2 次启动请求，等隧道建立",
        readiness = "DISABLED",
        notifyPermission = true,
        notifyOn = true,
        notifyAt = now - 60_000L,
        notifyText = "VPN 已连接 · 目标应用在前台：YouTube",
        lastFailureAt = now - 30_000L,
        lastFailureStage = "enable",
        lastFailurePackage = "com.example.vpn",
        lastFailureStreak = 2,
        lastFailureHint = "连续 2 次没能建立 VPN，日志里看不出卡在启动、进程还是隧道哪一步。把完整日志发出来",
        lastOffReason = "com.chrome.canary task removed",
        lastOnMs = 1_500L,
        lastOffMs = 800L,
        log = "12:00:00  com.example.vpn -> foreground",
    )

    @Test
    fun `self check items are english in english mode`() {
        L10n.selectForTest(L10n.LANG_EN)
        val checks = DiagnosticsReport.buildChecks(
            sampleDiagnostics(),
            Config(vpnPackage = "com.example.vpn", targets = setOf("com.example.app")),
        )
        assertTrue(checks.any { it.title == "Module running" })
        assertTrue(checks.any { it.title == "VPN client" })
        assertTrue(checks.any { it.title == "Tunnel state" })
        val net = checks.first { it.title == "Current network & rule" }
        assertTrue(net.detail.contains("Target app in foreground: YouTube (3 total)"))
        val client = checks.first { it.title == "VPN client" }
        assertTrue(client.detail.contains("Disabled by system"))
        assertTrue(client.detail.contains("Client is disabled; enable it in App info"))
    }

    @Test
    fun `report text translates headers and module generated fields`() {
        L10n.selectForTest(L10n.LANG_EN)
        val text = DiagnosticsReport.buildText(
            sampleDiagnostics().copy(lastFailureAt = 0L),
            Config(
                vpnPackage = "com.example.vpn",
                targets = setOf("com.example.app"),
                statusNotification = true,
            ),
        )
        assertTrue(text.contains("VpnAutoSwitch status report"))
        assertTrue(text.contains("Conclusion: "))
        assertTrue(text.contains("Current rule: Target app in foreground · Target app in foreground: YouTube (3 total)"))
        assertTrue(text.contains("Decision trace: Excluded: paused · Wi-Fi off"))
        assertTrue(text.contains("Stuck at: Start request #2 sent; waiting for the tunnel"))
        assertTrue(text.contains("Last off: Task swiped away (com.chrome.canary)"))
        assertTrue(text.contains("Status notification: Updated "))
        assertTrue(text, text.contains("VPN connected · Target app in foreground: YouTube"))
        assertTrue(text.contains("Last timing: on 1.5 s · off 800 ms"))
        assertTrue(text.contains("Check results:"))
        assertFalse(text.contains("当前规则"))
    }

    @Test
    fun `diagnostics policy and log tabs are english`() {
        L10n.selectForTest(L10n.LANG_EN)
        assertEquals("Target app → should connect", DiagnosticsPolicy.ruleLabel("target"))
        assertEquals("Task swiped away (com.x)", DiagnosticsPolicy.offReasonLabel("com.x task removed"))
        assertEquals("Wi-Fi off", DiagnosticsPolicy.offReasonLabel("wifi off"))
        val conclusion = DiagnosticsPolicy.conclusion(
            DiagnosticsPolicy.VerdictInput(
                moduleState = DiagnosticsPolicy.ModuleState.CURRENT,
                hookHealth = HookHealth.OK,
                vpnInstalled = true,
                vpnHasService = true,
                vpnConnected = true,
                alwaysOnApp = "com.example.vpn",
                vpnPackage = "com.example.vpn",
                failureStreak = 0,
                paused = false,
            )
        )
        assertEquals("Everything looks good.", conclusion)
        val summary = DiagnosticsPolicy.summarize(
            heartbeat = now - 1_000L,
            moduleVersion = BuildConfig.VERSION_CODE,
            appVersion = BuildConfig.VERSION_CODE,
            paused = false,
            activeRule = "target",
            ruleDetail = "目标应用在前台：YouTube",
            foreground = "com.google.android.youtube",
            vpnConnected = true,
            network = "Wi-Fi",
            log = "",
            now = now,
        )
        assertEquals("Running", summary.headline)
        assertEquals("Connected", summary.actual)
        assertEquals("No records yet", summary.lastAction)
        assertEquals("All", LogFilter.Tab.ALL.label)
        assertEquals("Stop", LogFilter.Tab.STOP.label)
        assertEquals("Diagnostics", LogFilter.Tab.DIAG.label)
        // 中文环境下日志分类标签保持原样
        L10n.selectForTest(L10n.LANG_ZH)
        assertEquals("诊断", LogFilter.Tab.DIAG.label)
    }

    @Test
    fun `chinese mode keeps diagnostics and self check in original text`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val checks = DiagnosticsReport.buildChecks(
            sampleDiagnostics(),
            Config(vpnPackage = "com.example.vpn", targets = setOf("com.example.app")),
        )
        assertTrue(checks.any { it.title == "模块运行" })
        val net = checks.first { it.title == "当前网络与规则" }
        assertTrue(net.detail.contains("目标应用在前台：YouTube 等 3 个"))
        assertEquals("目标应用 → 应连接", DiagnosticsPolicy.ruleLabel("target"))
    }

    @Test
    fun `notification text and new verdict reasons translate to english`() {
        L10n.selectForTest(L10n.LANG_EN)
        assertEquals(
            "VPN connected · Target app in foreground: YouTube (3 total)",
            diagText("VPN 已连接 · 目标应用在前台：YouTube 等 3 个"),
        )
        assertEquals(
            "VPN disconnected · Idle",
            diagText("VPN 未连接 · 空闲"),
        )
        assertEquals(
            "Manually switched to group \"Clash\"",
            diagText("已手动切换到组「Clash」"),
        )
        assertEquals(
            "Not charging; connect only while charging",
            diagText("未在充电，仅充电时自动连接"),
        )
    }
}
