package com.k1taproject.chatwith

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Settings(context: Context, val id: Int = 1) {
    // Keep the original preferences and Keystore entry for upgrades.
    private val prefs = context.getSharedPreferences(if (id == 1) "profile" else "profile_$id", Context.MODE_PRIVATE)
    val version get() = prefs.getLong("version", 0)
    val hasKey get() = prefs.contains("secret")

    fun profile(): Profile {
        val defaults = Profile()
        return Profile(
            prefs.getString("endpoint", defaults.endpoint)!!,
            prefs.getString("model", defaults.model)!!,
            prefs.getString("name", defaults.name)!!,
            prefs.getString("persona", defaults.persona)!!,
            prefs.getString("memory", "")!!,
            prefs.getInt("budget", DEFAULT_BUDGET),
            prefs.getString("avatar", null)
        )
    }

    fun save(profile: Profile, newKey: String, removeKey: Boolean) {
        if (profile == profile() && newKey.isEmpty() && !removeKey) return
        if (profile.chatUrl() == null) throw ChatError("请输入 HTTPS 接口地址，不含账号、查询参数或片段")
        if (profile.model.isBlank() || profile.name.isBlank()) throw ChatError("模型和昵称不能为空")
        if (profile.budget <= 0) throw ChatError("请输入正整数 Token 预算")
        if (newKey.any { it.code !in 33..126 }) throw ChatError("密钥包含无效字符")
        if (hasKey && !removeKey && newKey.isEmpty() && profile.endpoint != profile().endpoint)
            throw ChatError("更换地址后须重新输入密钥，或先删除原密钥")
        val edit = prefs.edit().putString("endpoint", profile.endpoint)
            .putString("model", profile.model).putString("name", profile.name)
            .putString("persona", profile.persona).putString("memory", profile.memory)
            .putInt("budget", profile.budget).putString("avatar", profile.avatar)
            .putLong("version", version + 1)
        if (removeKey) edit.remove("secret")
        else if (newKey.isNotEmpty()) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deviceKey())
            val bytes = cipher.iv + cipher.doFinal(newKey.toByteArray())
            edit.putString("secret", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        if (!edit.commit()) throw ChatError("无法保存配置")
    }

    fun clear() {
        val edit = prefs.edit().clear()
        if (!edit.commit()) throw ChatError("无法删除角色配置")
    }

    fun key(): String {
        val saved = prefs.getString("secret", null) ?: throw ChatError("请先配置 API Key")
        val bytes = Base64.decode(saved, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    private fun deviceKey(): SecretKey = synchronized(Settings::class.java) {
        val alias = "cw_api"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
    }
}
