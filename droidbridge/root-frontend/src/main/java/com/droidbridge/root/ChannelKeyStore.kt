package com.droidbridge.root

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 模型渠道 API Key 的 Android Keystore AES-GCM 加密存储（清月 C8）。
 *
 * - 密钥由 AndroidKeyStore 生成并保管，别名固定，不可导出；
 * - 每次保存生成随机 IV，密文与 IV 以 Base64 存入
 *   SharedPreferences("model_channels_secure")，AAD 绑定 channelId，
 *   防止密文在渠道之间挪用；
 * - 明文 API Key 只存在于调用方与内存中的短暂副本，绝不落盘、绝不日志打印；
 * - 空 key 保存等价于清除；
 * - 读取/解密失败（密钥丢失、数据损坏、被篡改）一律返回 null，不崩溃、不泄漏细节。
 *
 * 渠道配置（名称 / baseUrl / 默认模型选择）不含密钥，明文存普通 prefs
 * （"model_channels"），由 [saveChannelConfig] / [loadChannelConfig] 读写。
 */
object ChannelKeyStore {

    /** 加密存储文件名（仅密文 + IV）。 */
    const val SECURE_PREFS: String = "model_channels_secure"

    /** 普通配置文件名（名称 / baseUrl / 默认模型选择，无密钥）。 */
    const val CONFIG_PREFS: String = "model_channels"

    /** 全局默认模型选择存放的伪配置 id（真实渠道 id 另存于 .defaultChannelId）。 */
    const val DEFAULT_SELECTION_ID: String = "__default__"

    private const val KEY_ALIAS: String = "droidbridge_model_channel_key_v1"
    private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
    private const val TRANSFORMATION: String = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS: Int = 128
    private const val IV_BYTES: Int = 12

    private const val SUFFIX_IV: String = ".iv"
    private const val SUFFIX_CT: String = ".ct"

    private const val CFG_SUFFIX_NAME: String = ".name"
    private const val CFG_SUFFIX_BASE_URL: String = ".baseUrl"
    private const val CFG_SUFFIX_DEFAULT_MODE: String = ".defaultMode"
    private const val CFG_SUFFIX_DEFAULT_MODEL: String = ".defaultModelId"
    private const val CFG_SUFFIX_DEFAULT_CHANNEL: String = ".defaultChannelId"
    private const val CFG_SUFFIX_PROTOCOL: String = ".protocol"
    private const val CFG_SUFFIX_HEADERS: String = ".extraHeaders"
    private const val KEY_CUSTOM_CHANNEL_IDS: String = "customChannelIds"

    /** 各渠道最近一次成功拉取的模型列表缓存（非密钥）。 */
    const val MODEL_CACHE_PREFS: String = "model_channel_models_cache"

    private val lock = Any()

    /**
     * 保存渠道 API Key（AES-GCM 加密后落盘）。
     * 空 key（或纯空白）按清除语义处理，直接返回 [clearKey] 的结果。
     * 加密/写入失败返回 false，不抛出、不打印明文。
     */
    fun saveKey(context: Context, channelId: String, key: String): Boolean {
        val id = channelId.trim()
        if (id.isEmpty()) return false
        val plain = key.trim()
        if (plain.isEmpty()) {
            return clearKey(context, id)
        }
        return synchronized(lock) {
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                // 不传 IV：由 AndroidKeyStore 在随机加密模式下自动生成随机 IV。
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
                cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
                val iv = cipher.iv
                val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
                if (iv == null || iv.size < IV_BYTES) return@synchronized false
                val prefs = context.applicationContext
                    .getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
                val ok = prefs.edit()
                    .putString(id + SUFFIX_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(id + SUFFIX_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
                    .commit()
                ok
            } catch (_: Exception) {
                // 不记录异常消息（可能携带敏感上下文），只返回失败。
                false
            }
        }
    }

    /**
     * 读取并解密渠道 API Key；未配置、密钥不可用或数据损坏时返回 null。
     */
    fun loadKey(context: Context, channelId: String): String? {
        val id = channelId.trim()
        if (id.isEmpty()) return null
        return synchronized(lock) {
            try {
                val prefs = context.applicationContext
                    .getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
                val ivB64 = prefs.getString(id + SUFFIX_IV, null) ?: return@synchronized null
                val ctB64 = prefs.getString(id + SUFFIX_CT, null) ?: return@synchronized null
                if (ivB64.isEmpty() || ctB64.isEmpty()) return@synchronized null
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                val ct = Base64.decode(ctB64, Base64.NO_WRAP)
                if (iv.size < IV_BYTES || ct.isEmpty()) return@synchronized null
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, existingSecretKey() ?: return@synchronized null, gcmSpec(iv))
                cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
                val plain = cipher.doFinal(ct)
                String(plain, Charsets.UTF_8).takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 清除渠道 API Key（密文与 IV 一并删除）；commit() 成功且未发生异常返回 true，否则 false。 */
    fun clearKey(context: Context, channelId: String): Boolean {
        val id = channelId.trim()
        if (id.isEmpty()) return false
        return synchronized(lock) {
            try {
                val prefs = context.applicationContext
                    .getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
                prefs.edit()
                    .remove(id + SUFFIX_IV)
                    .remove(id + SUFFIX_CT)
                    .commit()
            } catch (_: Exception) {
                // 清除失败不抛出；由调用方据 false 决定提示或重试。
                false
            }
        }
    }

    /** 渠道是否已保存 API Key（只看密文条目是否存在，不触发解密）。 */
    fun hasKey(context: Context, channelId: String): Boolean {
        val id = channelId.trim()
        if (id.isEmpty()) return false
        return try {
            val prefs = context.applicationContext
                .getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
            val iv = prefs.getString(id + SUFFIX_IV, null)
            val ct = prefs.getString(id + SUFFIX_CT, null)
            !iv.isNullOrEmpty() && !ct.isNullOrEmpty()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 渠道明文配置（名称 / baseUrl / 默认模型选择）。不含任何密钥。
     */
    data class ChannelConfig(
        val name: String = "",
        val baseUrl: String = "",
        val defaultModel: DefaultModelSelection? = null,
        val defaultMode: DefaultModelMode = defaultModel?.mode ?: DefaultModelMode.LAST_USED,
        val protocol: ChannelProtocol = ChannelProtocol.OPENAI,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    /** 保存渠道明文配置（名称 / baseUrl / 协议 / 自定义请求头；绝不包含 API Key 明文）。 */
    fun saveChannelConfig(context: Context, channelId: String, config: ChannelConfig) {
        val id = channelId.trim()
        if (id.isEmpty()) return
        val prefs = context.applicationContext
            .getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val sel = config.defaultModel
        val effectiveMode = sel?.mode ?: config.defaultMode
        val cleanHeaders = sanitizeExtraHeaders(config.extraHeaders)
        val headersJson = JSONObject()
        cleanHeaders.forEach { (k, v) -> headersJson.put(k, v) }
        val editor = prefs.edit()
            .putString(id + CFG_SUFFIX_NAME, config.name.trim())
            .putString(id + CFG_SUFFIX_BASE_URL, config.baseUrl.trim())
            .putString(id + CFG_SUFFIX_DEFAULT_MODE, effectiveMode.name)
            .putString(id + CFG_SUFFIX_PROTOCOL, config.protocol.name)
            .putString(id + CFG_SUFFIX_HEADERS, headersJson.toString())
        if (sel == null || sel.modelId.isBlank()) {
            editor.remove(id + CFG_SUFFIX_DEFAULT_MODEL)
            editor.remove(id + CFG_SUFFIX_DEFAULT_CHANNEL)
        } else {
            editor.putString(id + CFG_SUFFIX_DEFAULT_MODEL, sel.modelId.trim())
            // 持久化真实渠道 id，读取时不再用存储键名（如 "__default__"）冒充。
            editor.putString(id + CFG_SUFFIX_DEFAULT_CHANNEL, sel.channelId.trim())
        }
        editor.apply()
    }

    /** 读取渠道明文配置；从未保存过返回 null。 */
    fun loadChannelConfig(context: Context, channelId: String): ChannelConfig? {
        val id = channelId.trim()
        if (id.isEmpty()) return null
        val prefs = context.applicationContext
            .getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val nameKey = id + CFG_SUFFIX_NAME
        val urlKey = id + CFG_SUFFIX_BASE_URL
        val modeKey = id + CFG_SUFFIX_DEFAULT_MODE
        val modelKey = id + CFG_SUFFIX_DEFAULT_MODEL
        val channelKey = id + CFG_SUFFIX_DEFAULT_CHANNEL
        val protocolKey = id + CFG_SUFFIX_PROTOCOL
        val headersKey = id + CFG_SUFFIX_HEADERS
        if (!prefs.contains(nameKey) && !prefs.contains(urlKey) &&
            !prefs.contains(modeKey) && !prefs.contains(modelKey) && !prefs.contains(protocolKey)
        ) {
            return null
        }
        val mode = when (prefs.getString(modeKey, null)) {
            DefaultModelMode.FIXED.name -> DefaultModelMode.FIXED
            else -> DefaultModelMode.LAST_USED
        }
        val modelId = prefs.getString(modelKey, null)?.trim().orEmpty()
        val savedChannelId = prefs.getString(channelKey, null)?.trim()
            .takeUnless { it.isNullOrEmpty() } ?: id
        val defaultModel = if (modelId.isEmpty()) {
            null
        } else {
            DefaultModelSelection(mode = mode, channelId = savedChannelId, modelId = modelId)
        }
        val protocol = ChannelProtocol.fromNameOrDefault(prefs.getString(protocolKey, null))
        val headers = readHeadersJson(prefs.getString(headersKey, null))
        return ChannelConfig(
            name = prefs.getString(nameKey, null).orEmpty(),
            baseUrl = prefs.getString(urlKey, null).orEmpty(),
            defaultModel = defaultModel,
            defaultMode = mode,
            protocol = protocol,
            extraHeaders = headers,
        )
    }

    /** 清除渠道残留明文配置，并同步移出自定义渠道索引。 */
    fun clearChannelConfig(context: Context, channelId: String) {
        val id = channelId.trim()
        if (id.isEmpty()) return
        val prefs = context.applicationContext
            .getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(id + CFG_SUFFIX_NAME)
            .remove(id + CFG_SUFFIX_BASE_URL)
            .remove(id + CFG_SUFFIX_DEFAULT_MODE)
            .remove(id + CFG_SUFFIX_DEFAULT_MODEL)
            .remove(id + CFG_SUFFIX_DEFAULT_CHANNEL)
            .remove(id + CFG_SUFFIX_PROTOCOL)
            .remove(id + CFG_SUFFIX_HEADERS)
            .apply()
        val existingIds = readCustomChannelIds(prefs.getString(KEY_CUSTOM_CHANNEL_IDS, null))
        if (id in existingIds) {
            writeCustomChannelIds(prefs, existingIds.filter { it != id })
        }
    }

    /** 持久化自定义渠道有序 id 索引及各渠道的 name/baseUrl。 */
    fun saveCustomChannels(context: Context, channels: List<ModelChannel>) {
        val appContext = context.applicationContext
        val ids = channels.map { it.id.trim() }.filter { it.isNotEmpty() }.distinct()
        val prefs = appContext.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        writeCustomChannelIds(prefs, ids)
        for (channel in channels) {
            val existing = loadChannelConfig(appContext, channel.id)
            saveChannelConfig(
                appContext,
                channel.id,
                ChannelConfig(
                    name = channel.name,
                    baseUrl = channel.baseUrl,
                    defaultModel = existing?.defaultModel,
                    defaultMode = existing?.defaultMode ?: DefaultModelMode.LAST_USED,
                    protocol = channel.protocol,
                    extraHeaders = channel.extraHeaders,
                ),
            )
        }
    }

    /**
     * 从持久化索引恢复自定义渠道列表。
     * 索引从未写入过返回 null（调用方可用初始内置自定义渠道兜底）；已清空则返回空列表。
     */
    fun loadCustomChannels(context: Context): List<ModelChannel>? {
        val prefs = context.applicationContext
            .getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_CHANNEL_IDS, null) ?: return null
        return readCustomChannelIds(raw).mapNotNull { id ->
            val cfg = loadChannelConfig(context, id) ?: return@mapNotNull null
            val url = cfg.baseUrl.trim()
            if (url.isEmpty()) return@mapNotNull null
            ModelChannel(
                id = id,
                name = cfg.name.trim().ifEmpty { id },
                group = ChannelGroup.CUSTOM,
                baseUrl = url,
                status = ChannelStatus.UNTESTED,
                protocol = cfg.protocol,
                extraHeaders = cfg.extraHeaders,
            )
        }
    }

    private fun readHeadersJson(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            obj.keys().forEach { key -> map[key] = obj.optString(key, "") }
            sanitizeExtraHeaders(map)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun readCustomChannelIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i, "").trim().takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeCustomChannelIds(
        prefs: android.content.SharedPreferences,
        ids: List<String>,
    ) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs.edit().putString(KEY_CUSTOM_CHANNEL_IDS, arr.toString()).apply()
    }

    /** 清除渠道缓存的模型列表。 */
    fun clearCachedModels(context: Context, channelId: String) {
        val id = channelId.trim()
        if (id.isEmpty()) return
        try {
            context.applicationContext
                .getSharedPreferences(MODEL_CACHE_PREFS, Context.MODE_PRIVATE)
                .edit().remove(id).apply()
        } catch (_: Exception) {
            // 忽略缓存清理异常
        }
    }

    private fun gcmSpec(iv: ByteArray): GCMParameterSpec = GCMParameterSpec(GCM_TAG_BITS, iv)

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).also { it.load(null) }

    private fun existingSecretKey(): SecretKey? {
        val ks = keyStore()
        if (!ks.containsAlias(KEY_ALIAS)) return null
        return (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun getOrCreateSecretKey(): SecretKey {
        existingSecretKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
