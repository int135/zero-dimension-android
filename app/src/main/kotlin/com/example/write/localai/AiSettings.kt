package com.example.write.localai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.ourworld.core.data.ApiError
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal const val DEEPSEEK = "https://api.deepseek.com"
internal const val DEFAULT_MODEL = "deepseek-flash"

/** Metadata only. Never put the token into UI snapshots, archives, logs, or data class toString. */
internal data class AiProfile(
    val address: String = DEEPSEEK,
    val model: String = DEFAULT_MODEL,
    val hasKey: Boolean = false,
    val enabled: Boolean = false,
    val revision: String = "",
) {
    fun online(localOnly: Boolean) = !localOnly && enabled && hasKey
    fun sameService(address: String) = hasKey && runCatching {
        chatEndpoint(this.address) == chatEndpoint(address)
    }.getOrDefault(false)
}

internal fun chatEndpoint(address: String): String {
    val base = address.trim().trimEnd('/')
    val error = "请填写有效的 HTTPS 地址，不含账号、参数或片段。"
    val uri = try { URI(base) } catch (_: Exception) { throw ApiError(400, error) }
    if (base.length > 512 || !uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.port != -1 && uri.port !in 1..65535 || uri.rawAuthority.endsWith(':') ||
        !uri.rawPath.matches(Regex("(/[a-zA-Z0-9._~-]+)*")) || uri.rawPath.split('/').any { it == "." || it == ".." }
    ) throw ApiError(400, error)
    return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
}

internal object AiSettings {
    private const val NAME = "write_api_v1"
    private const val STORE = "AndroidKeyStore"
    private const val CIPHER = "AES/GCM/NoPadding"
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // 只保留当前服务实际保存过的模型 ID。未配置时不把表单默认值当成可用模型。
    fun savedModels(context: Context, profile: AiProfile): List<String> {
        if (!profile.hasKey) return emptyList()
        val ids = prefs(context).getStringSet("models", emptySet()).orEmpty()
        return (listOf(profile.model) + ids.sorted()).distinct()
    }

    fun read(context: Context): AiProfile {
        val data = prefs(context).all
        val stored = !((data["sealed"] as? String).isNullOrBlank())
        return AiProfile(
            address = data["address"] as? String ?: DEEPSEEK,
            model = data["model"] as? String ?: DEFAULT_MODEL,
            hasKey = stored, enabled = stored && data["enabled"] == true,
            revision = data["revision"] as? String ?: "",
        )
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private fun seal(token: String, endpoint: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(endpoint.toByteArray())
        val value = cipher.iv + cipher.doFinal(token.toByteArray())
        return Base64.encodeToString(value, Base64.NO_WRAP)
    }

    private fun open(context: Context, endpoint: String): String = try {
        val value = Base64.decode(prefs(context).getString("sealed", ""), Base64.NO_WRAP)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, value, 0, 12))
        cipher.updateAAD(endpoint.toByteArray())
        cipher.doFinal(value, 12, value.size - 12).toString(Charsets.UTF_8)
    } catch (_: Exception) {
        throw ApiError(401, "无法读取已保存的密钥，请在 AI 配置中重新填写。")
    }

    /** Called on IO at request time, never when a screen opens or a mode changes. */
    fun token(context: Context, profile: AiProfile): String {
        if (!profile.online(false) || profile != read(context)) throw ApiError(409, "AI 配置已更改，请重新生成。")
        return open(context, chatEndpoint(profile.address))
    }

    private fun commit(context: Context, enabled: Boolean, address: String? = null,
                       model: String? = null, sealedValue: String? = null, clear: Boolean = false) {
        val editor = prefs(context).edit()
        if (clear) editor.clear()
        if (address != null && model != null) {
            val old = read(context)
            val ids = if (old.sameService(address)) savedModels(context,old) else emptyList()
            editor.putString("address", address).putString("model", model)
                .putStringSet("models", (ids + model).toSet())
        }
        if (sealedValue != null) editor.putString("sealed", sealedValue)
        val saved = editor.putBoolean("enabled", enabled).putString("revision", UUID.randomUUID().toString()).commit()
        if (!saved) prefs(context).edit().putBoolean("enabled", false).apply()
        revision.value++
        if (!saved) throw ApiError(500, "配置未保存，请检查设备空间。")
    }

    suspend fun enable(context: Context, address: String, model: String, keyInput: String) = withContext(Dispatchers.IO) {
        val endpoint = chatEndpoint(address)
        if (!model.trim().matches(Regex("[A-Za-z0-9_.:/-]{1,160}"))) throw ApiError(400, "请检查模型名称。")
        val token = keyInput.trim()
        val encrypted = if (token.isEmpty()) {
            if (!read(context).sameService(address)) throw ApiError(400, "请填写此服务的 API 密钥。")
            open(context, endpoint) // Detect a missing Keystore entry before enabling the service.
            null
        } else {
            if (token.length > 2048 || token.any { it !in '!'..'~' }) throw ApiError(400, "请检查密钥是否含空格或换行。")
            seal(token, endpoint)
        }
        commit(context, true, address.trim().trimEnd('/'), model.trim(), encrypted)
    }

    suspend fun offline(context: Context, forget: Boolean = false) = withContext(Dispatchers.IO) {
        commit(context, false, clear = forget)
    }
}
