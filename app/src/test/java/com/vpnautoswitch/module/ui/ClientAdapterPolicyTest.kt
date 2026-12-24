package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.apps.VpnClientInspection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientAdapterPolicyTest {

    @Test
    fun `empty and missing clients return setup guidance`() {
        assertEquals("先选择默认 VPN 客户端", recommendation("", null))
        assertTrue(recommendation("com.example.vpn", null).contains("未安装"))
    }

    @Test
    fun `disabled client is called out first`() {
        val inspection = VpnClientInspection(
            installed = true,
            enabled = false,
            hasVpnService = true,
            hasExternalStart = true,
        )
        assertTrue(recommendation("com.example.vpn", inspection).contains("禁用"))
    }

    @Test
    fun `external control is preferred over vpn service`() {
        val inspection = VpnClientInspection(
            installed = true,
            enabled = true,
            hasVpnService = true,
            hasExternalStart = true,
        )
        assertTrue(recommendation("com.example.vpn", inspection).contains("外部控制"))
    }

    @Test
    fun `no external control is not a blocker when vpn service exists`() {
        val inspection = VpnClientInspection(
            installed = true,
            enabled = true,
            hasVpnService = true,
            hasExternalStart = false,
        )
        val text = recommendation("com.example.vpn", inspection)
        assertTrue(text.contains("always-on"))
        assertTrue(text.contains("外部控制不可用不影响"))
        assertTrue(text.contains("允许短暂打开 VPN 客户端界面"))
    }

    @Test
    fun `client without vpn service names the root or transparent proxy limitation`() {
        val inspection = VpnClientInspection(
            installed = true,
            enabled = true,
            hasVpnService = false,
            hasExternalStart = false,
        )
        val text = recommendation("com.example.vpn", inspection)
        assertTrue(text.contains("没有声明 VpnService"))
        assertTrue(text.contains("透明代理"))
    }
}
