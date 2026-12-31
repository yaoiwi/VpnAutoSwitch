package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.VpnRule
import org.junit.Assert.assertEquals
import org.junit.Test

class ForcedGroupTest {

    private val cfg = Config(
        vpnPackage = "com.example.default",
        rules = listOf(
            VpnRule(id = "g1", label = "Clash", vpnPackage = "com.example.clash", targets = setOf("a")),
            VpnRule(id = "g2", label = "Mirror", vpnPackage = "com.example.mirror", targets = setOf("b")),
            VpnRule(id = "g3", label = "Off", enabled = false, vpnPackage = "com.example.off"),
            VpnRule(id = "g4", label = "NoClient", vpnPackage = ""),
        ),
    )

    @Test
    fun `empty and auto mean automatic`() {
        assertEquals(GroupTarget.Auto, resolveGroupTarget(cfg, null))
        assertEquals(GroupTarget.Auto, resolveGroupTarget(cfg, ""))
        assertEquals(GroupTarget.Auto, resolveGroupTarget(cfg, "  "))
        assertEquals(GroupTarget.Auto, resolveGroupTarget(cfg, "AUTO"))
    }

    @Test
    fun `default aliases map to the default group`() {
        assertEquals(GroupTarget.Default, resolveGroupTarget(cfg, "default"))
        assertEquals(GroupTarget.Default, resolveGroupTarget(cfg, "默认组"))
    }

    @Test
    fun `group resolves by id label or client display name`() {
        assertEquals(GroupTarget.Group("g1"), resolveGroupTarget(cfg, "g1"))
        assertEquals(GroupTarget.Group("g1"), resolveGroupTarget(cfg, "clash"))
        assertEquals(GroupTarget.Group("g1"), resolveGroupTarget(cfg, "com.example.clash"))
        assertEquals(GroupTarget.Group("g2"), resolveGroupTarget(cfg, "Mirror"))
    }

    @Test
    fun `disabled or clientless groups and unknown names are rejected`() {
        assertEquals(GroupTarget.Unknown, resolveGroupTarget(cfg, "g3"))
        assertEquals(GroupTarget.Unknown, resolveGroupTarget(cfg, "g4"))
        assertEquals(GroupTarget.Unknown, resolveGroupTarget(cfg, "does-not-exist"))
    }

    @Test
    fun `label falls back to client name when rule has no label`() {
        val noLabel = Config(
            rules = listOf(VpnRule(id = "g5", label = "", vpnPackage = "com.example.x")),
        )
        assertEquals(GroupTarget.Group("g5"), resolveGroupTarget(noLabel, "com.example.x"))
        assertEquals(GroupTarget.Unknown, resolveGroupTarget(noLabel, "g6"))
    }
}
