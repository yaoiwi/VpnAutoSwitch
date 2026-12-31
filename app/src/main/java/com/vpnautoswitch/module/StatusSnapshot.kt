package com.vpnautoswitch.module

import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 常驻通知状态快照的存储格式。
 *
 * system_server 把通知正文写在全局可读的 Settings.Secure 里，App 启动时读出来补发。
 * 正文里带着当前规则说明（例如正在用哪个应用），直接明文落盘等于把使用习惯摊给
 * 本机任意能读设置的进程。这里用 App 与模块共享的随机密钥（[Config.notifyKey]）
 * 做 AES-GCM 加密，输出 `{"enc":"<base64 iv+ciphertext>"}`。
 *
 * 兼容旧版本写下的明文 JSON：没有 `enc` 字段时原样返回，密钥为空时也能读旧快照。
 */
internal object StatusSnapshot {

    private const val IV_SIZE = 12
    private const val TAG_BITS = 128

    fun encode(json: JSONObject, key: String): String {
        if (key.isEmpty()) return json.toString()
        return try {
            val iv = ByteArray(IV_SIZE)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                secretKey(key),
                GCMParameterSpec(TAG_BITS, iv),
            )
            val encrypted = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            val packed = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, packed, 0, iv.size)
            System.arraycopy(encrypted, 0, packed, iv.size, encrypted.size)
            JSONObject()
                .put("enc", Base64.encodeToString(packed, Base64.NO_WRAP))
                .toString()
        } catch (t: Throwable) {
            // 加密失败就不落这份快照：宁可 App 下次收广播，也不能退回明文写设置
            JSONObject().put("on", false).toString()
        }
    }

    fun decode(raw: String?, key: String): JSONObject? {
        if (raw.isNullOrEmpty()) return null
        val outer = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            return null
        }
        val enc = outer.optString("enc", "")
        if (enc.isEmpty()) return outer
        if (key.isEmpty()) return null
        return try {
            val packed = Base64.decode(enc, Base64.NO_WRAP)
            if (packed.size <= IV_SIZE) return null
            val iv = packed.copyOfRange(0, IV_SIZE)
            val body = packed.copyOfRange(IV_SIZE, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(key), GCMParameterSpec(TAG_BITS, iv))
            JSONObject(String(cipher.doFinal(body), Charsets.UTF_8))
        } catch (t: Throwable) {
            null
        }
    }

    private fun secretKey(key: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }
}
