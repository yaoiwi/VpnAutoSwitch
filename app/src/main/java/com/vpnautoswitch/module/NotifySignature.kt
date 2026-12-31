package com.vpnautoswitch.module

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 常驻状态通知广播的签名。
 *
 * Android 14 起接收方能拿到 `sentFromUid`，直接校验是否 system_server；
 * 更低版本拿不到发送方 uid，而接收器又是 exported（模块在 system_server 里要能发过来），
 * 于是用 App 与模块共享的随机密钥做 HMAC 式签名：密钥只存在 App 私有配置里，
 * 只经限制调用方的 ConfigProvider 交给 system_server，不进全局可读的 Settings.Secure 镜像。
 *
 * 签名覆盖广播的全部字段，任何一项被改动都会校验失败。字段用「长度:内容」编码，
 * 避免正文里的分隔符制造碰撞。
 */
internal object NotifySignature {

    /** 256 位随机密钥，编码成十六进制 */
    fun newKey(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun sign(
        key: String,
        on: Boolean,
        title: String,
        text: String,
        pkg: String,
        since: Long,
        paused: Boolean,
    ): String {
        if (key.isEmpty()) return ""
        val payload = canonical(on, title, text, pkg, since, paused)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((key + "\n" + payload).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verify(
        key: String,
        signature: String?,
        on: Boolean,
        title: String,
        text: String,
        pkg: String,
        since: Long,
        paused: Boolean,
    ): Boolean {
        if (key.isEmpty() || signature.isNullOrEmpty()) return false
        val expected = sign(key, on, title, text, pkg, since, paused)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            signature.toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * 对任意一组字段做同样的 HMAC 式签名（状态广播等其它通道复用）。
     * 空密钥或空字段列表返回空串（表示不具备可校验能力）。
     */
    fun signFields(key: String, fields: List<String>): String {
        if (key.isEmpty()) return ""
        val payload = buildString { fields.forEach { appendField(it) } }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((key + "\n" + payload).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifyFields(key: String, signature: String?, fields: List<String>): Boolean {
        if (key.isEmpty() || signature.isNullOrEmpty()) return false
        val expected = signFields(key, fields)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            signature.toByteArray(Charsets.UTF_8),
        )
    }

    private fun canonical(
        on: Boolean,
        title: String,
        text: String,
        pkg: String,
        since: Long,
        paused: Boolean,
    ): String = buildString {
        append(if (on) '1' else '0')
        append('|')
        append(if (paused) '1' else '0')
        append('|')
        append(since)
        append('|')
        appendField(title)
        appendField(text)
        appendField(pkg)
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length).append(':').append(value).append('|')
    }
}
