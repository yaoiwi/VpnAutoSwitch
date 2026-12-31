package com.vpnautoswitch.module

import java.security.MessageDigest
import java.util.Locale

/**
 * 外部控制口令的本地存储。
 *
 * 只落 SHA-256 哈希：配置写进 SharedPreferences 后，被备份工具、root 文件管理器
 * 或调试环境读到也拿不到口令原文；用户输入的明文只存在于设置对话框的输入框里。
 * 校验时对输入做同样的哈希，再用 [MessageDigest.isEqual] 常量时间比较，
 * 不因为「第几个字符不对」提前返回。
 */
internal object ExternalTokens {

    /** 空串表示关闭；非空一律是小写十六进制 SHA-256 */
    fun hash(raw: String): String {
        if (raw.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.US, it) }
    }

    /** @param storedHash 配置里的摘要；为空表示功能未启用，任何输入都不匹配 */
    fun matches(input: String, storedHash: String): Boolean {
        if (storedHash.isEmpty()) return false
        val actual = hash(input)
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.UTF_8),
            storedHash.toByteArray(Charsets.UTF_8),
        )
    }
}
