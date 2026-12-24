package com.droidbridge.root

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** 模型渠道分组。 */
enum class ChannelGroup { OFFICIAL, SUBSCRIPTION, CUSTOM }

/** 渠道连通性状态。 */
enum class ChannelStatus { UNCONFIGURED, UNTESTED, OK, FAILED }

/** 兼容协议：真实决定拉模型路径、鉴权头与响应解析。 */
enum class ChannelProtocol(val label: String) {
    OPENAI("OpenAI"),
    ANTHROPIC("Anthropic"),
    RESPONSES("Responses");

    companion object {
        fun fromNameOrDefault(name: String?): ChannelProtocol =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OPENAI
    }
}

/** 一个模型渠道配置（纯数据，无 Android 依赖）。 */
data class ModelChannel(
    val id: String,
    val name: String,
    val group: ChannelGroup,
    val baseUrl: String,
    val status: ChannelStatus,
    val lastTestedAtMs: Long? = null,
    val protocol: ChannelProtocol = ChannelProtocol.OPENAI,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/** 从 baseUrl 提取主机名；非法或无主机返回 null。 */
fun channelHost(baseUrl: String): String? {
    val uri = try {
        URI(baseUrl.trim())
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    val host = uri.host?.trim()
    return if (host.isNullOrEmpty()) null else host
}

/** 规范化 baseUrl：只接受 https、去尾部斜杠；非法返回失败。 */
fun normalizeBaseUrl(raw: String): Result<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("baseUrl 为空"))
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return Result.failure(IllegalArgumentException("baseUrl 格式非法"))
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) {
        return Result.failure(IllegalArgumentException("仅支持 https 协议"))
    }
    if (uri.host.isNullOrEmpty()) return Result.failure(IllegalArgumentException("缺少主机名"))
    val normalized = "https" + trimmed.substring(5).trimEnd('/')
    if (normalized.isEmpty() || normalized.equals("https:", ignoreCase = true)) {
        return Result.failure(IllegalArgumentException("baseUrl 格式非法"))
    }
    return Result.success(normalized)
}

/** 拼接 base 与 path，避免出现双斜杠。 */
fun joinUrl(base: String, path: String): String {
    val left = base.trim().trimEnd('/')
    val right = path.trim().trimStart('/')
    if (left.isEmpty()) return right
    if (right.isEmpty()) return left
    return "$left/$right"
}

/** 各协议拉取模型列表的相对路径。 */
fun modelsPathForProtocol(protocol: ChannelProtocol): String = "models"

/**
 * 解析各协议的模型列表 URL：
 * - OpenAI / Responses：{base}/models；
 * - Anthropic：Base URL 未带 /v1 时拼 /v1/models，已带 /v1 时直接拼 /models（避免 /v1/v1/models）。
 */
fun modelsUrlForProtocol(baseUrl: String, protocol: ChannelProtocol): String {
    val normalized = normalizeBaseUrl(baseUrl).getOrThrow()
    return when (protocol) {
        ChannelProtocol.OPENAI, ChannelProtocol.RESPONSES -> joinUrl(normalized, "models")
        ChannelProtocol.ANTHROPIC -> {
            val path = try { URI(normalized).rawPath.orEmpty().trimEnd('/') } catch (_: Exception) { "" }
            if (path == "/v1" || path.endsWith("/v1")) joinUrl(normalized, "models")
            else joinUrl(normalized, "v1/models")
        }
    }
}

/** 保留头（大小写不敏感）：自定义请求头不得覆盖鉴权/协议/Host 等头。 */
private val PROTECTED_HEADER_NAMES = setOf(
    "authorization", "x-api-key", "anthropic-version", "host", "content-length",
    "connection", "transfer-encoding",
)

fun isProtectedHeaderName(name: String): Boolean {
    val lower = name.trim().lowercase(Locale.ROOT)
    return lower in PROTECTED_HEADER_NAMES ||
        lower.startsWith("proxy-") ||
        lower.startsWith("sec-")
}

/**
 * 过滤并规范化自定义请求头：去除空名、换行注入与保留头，同名忽略大小写去重。
 */
fun sanitizeExtraHeaders(headers: Map<String, String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for ((rawName, rawValue) in headers) {
        val name = rawName.trim()
        val value = rawValue.trim()
        if (name.isEmpty() || isProtectedHeaderName(name)) continue
        if (name.any { it.isISOControl() } || value.any { it == '\n' || it == '\r' || it == '\u0000' }) continue
        val existingKey = out.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existingKey != null) out.remove(existingKey)
        out[name] = value
    }
    return out
}

/** 解析「每行 Key: Value」请求头文本。 */
fun parseExtraHeadersText(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    raw.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@forEach
        val idx = trimmed.indexOf(':')
        if (idx <= 0) return@forEach
        val name = trimmed.substring(0, idx).trim()
        val value = trimmed.substring(idx + 1).trim()
        if (name.isNotEmpty()) {
            val existingKey = out.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            if (existingKey != null) out.remove(existingKey)
            out[name] = value
        }
    }
    return sanitizeExtraHeaders(out)
}

fun formatExtraHeadersText(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }

/** 渠道下的单个模型。缺失字段保持 null，不编造默认值。 */
data class ChannelModel(
    val id: String,
    val displayName: String? = null,
    val contextLength: Int? = null,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
)

/** 解析 /models 响应 JSON：读取 data 数组、按 id 去重（保留首次）、缺失字段为 null。 */
fun parseModelsJson(json: String): List<ChannelModel> = parseModelsJsonOrNull(json).orEmpty()

/** 按协议解析模型列表响应；非法 JSON 或缺少对应数组字段返回 null。 */
fun parseModelsJsonOrNull(json: String): List<ChannelModel>? =
    parseModelsJsonOrNull(json, ChannelProtocol.OPENAI)

fun parseModelsJsonOrNull(json: String, protocol: ChannelProtocol): List<ChannelModel>? {
    val root: JSONObject = try {
        JSONObject(json)
    } catch (_: Exception) {
        return null
    }
    // OpenAI / Responses 模型列表为 { "data": [...] }；Anthropic 为 { "data": [...], "has_more": ... }，
    // 若部分网关返回裸数组或非标准结构则明确视为解析失败（Responses 不做假成功）。
    val data: JSONArray = root.optJSONArray("data") ?: return null
    val seen = HashSet<String>()
    val out = ArrayList<ChannelModel>(data.length())
    for (i in 0 until data.length()) {
        val obj = data.optJSONObject(i) ?: continue
        val id = obj.optString("id", "").trim()
        if (id.isEmpty() || !seen.add(id)) continue
        val displayName = (obj.optString("display_name", "").trim()
            .ifEmpty { obj.optString("name", "").trim() })
            .takeIf { it.isNotEmpty() }
        val contextLength = when {
            obj.has("context_length") && !obj.isNull("context_length") ->
                obj.optInt("context_length", -1).takeIf { it > 0 }
            obj.has("contextWindow") && !obj.isNull("contextWindow") ->
                obj.optInt("contextWindow", -1).takeIf { it > 0 }
            obj.has("max_input_tokens") && !obj.isNull("max_input_tokens") ->
                obj.optInt("max_input_tokens", -1).takeIf { it > 0 }
            else -> null
        }
        val capabilities = obj.optJSONObject("capabilities")
        val vision = optNullableBool(obj, "vision")
            ?: optNullableBool(obj, "supports_vision")
            ?: capabilities?.let { cap ->
                optNullableBool(cap, "image_input") ?: optNullableBool(cap, "vision")
            }
        val reasoning = optNullableBool(obj, "reasoning")
            ?: optNullableBool(obj, "supports_reasoning")
            ?: capabilities?.let { cap ->
                optNullableBool(cap, "thinking") ?: optNullableBool(cap, "reasoning")
            }
        out.add(ChannelModel(id, displayName, contextLength, vision, reasoning))
    }
    return out
}

/**
 * 本地已知模型元数据目录（纯本地静态映射，仅命中明确已知模型，未知绝不瞎标）。
 */
data class LocalModelCatalogEntry(
    val displayName: String? = null,
    val contextLength: Int? = null,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
)

private val LOCAL_MODEL_CATALOG: List<Pair<List<String>, LocalModelCatalogEntry>> = listOf(
    listOf("deepseek-chat", "deepseek-v3") to LocalModelCatalogEntry("DeepSeek Chat", 64_000, false, false),
    listOf("deepseek-reasoner", "deepseek-r1") to LocalModelCatalogEntry("DeepSeek Reasoner", 64_000, false, true),
    listOf("gpt-4o") to LocalModelCatalogEntry("GPT-4o", 128_000, true, false),
    listOf("gpt-4.1") to LocalModelCatalogEntry("GPT-4.1", 1_047_576, true, false),
    listOf("gpt-5") to LocalModelCatalogEntry("GPT-5", 400_000, true, true),
    listOf("o3") to LocalModelCatalogEntry("o3", 200_000, true, true),
    listOf("claude-3-5-sonnet", "claude-sonnet-4", "claude-3-7-sonnet") to
        LocalModelCatalogEntry(null, 200_000, true, true),
    listOf("claude-opus-4", "claude-3-opus") to LocalModelCatalogEntry(null, 200_000, true, true),
    listOf("glm-4-flash", "glm-4-air") to LocalModelCatalogEntry(null, 128_000, false, null),
    listOf("glm-4v", "glm-4.1v") to LocalModelCatalogEntry(null, null, true, null),
)

/**
 * 合并接口返回与本地目录：接口已明确给出的字段优先；接口未给的字段用本地目录补齐，
 * 本地也不认识则保持 null（UI 显示「未知」而非编造）。
 */
fun applyLocalModelCatalog(model: ChannelModel): ChannelModel {
    val idLower = model.id.trim().lowercase(Locale.ROOT)
    val match = LOCAL_MODEL_CATALOG.firstOrNull { (prefixes, _) ->
        prefixes.any { prefix -> idLower == prefix || idLower.startsWith("$prefix-") || idLower.startsWith("${prefix}:") }
    }?.second ?: return model
    return model.copy(
        displayName = model.displayName?.takeIf { it.isNotBlank() } ?: match.displayName,
        contextLength = model.contextLength ?: match.contextLength,
        vision = model.vision ?: match.vision,
        reasoning = model.reasoning ?: match.reasoning,
    )
}

fun enrichModelsWithCatalog(models: List<ChannelModel>): List<ChannelModel> =
    models.map(::applyLocalModelCatalog)

private fun optNullableBool(obj: JSONObject, key: String): Boolean? = when {
    !obj.has(key) || obj.isNull(key) -> null
    else -> {
        val v = obj.opt(key)
        when (v) {
            is Boolean -> v
            is String -> when (v.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }
    }
}

/** 将 HTTP 状态码映射为中文提示。 */
fun classifyHttpError(code: Int): String = when (code) {
    401, 403 -> "鉴权失败：API Key 无效或无权访问（HTTP $code）"
    404 -> "接口路径不存在：请检查 Base URL 是否正确（HTTP 404）"
    429 -> "请求过于频繁或额度不足：已被限流，请稍后重试（HTTP 429）"
    in 500..599 -> "服务端异常：远端服务暂时不可用，请稍后重试（HTTP $code）"
    else -> "请求失败（HTTP $code）"
}

/** 脱敏展示渠道 API Key：空 -> 未配置，非空 -> 已保存，绝不返回明文。 */
fun maskChannelKey(key: String?): String =
    if (key.isNullOrBlank()) "未配置" else "已保存"

/** 默认模型选择模式。 */
enum class DefaultModelMode { LAST_USED, FIXED }

/** 默认模型选择结果。 */
data class DefaultModelSelection(
    val mode: DefaultModelMode,
    val channelId: String,
    val modelId: String,
)

/**
 * 解析默认模型：models 为 渠道 id -> 该渠道可用模型 的映射。
 * 渠道不存在、模型不在该渠道列表中或选择为空时返回 null（失效回退）。
 */
fun resolveDefault(
    sel: DefaultModelSelection?,
    channels: List<ModelChannel>,
    models: Map<String, List<ChannelModel>>,
): DefaultModelSelection? {
    if (sel == null) return null
    if (sel.channelId.isBlank() || sel.modelId.isBlank()) return null
    if (channels.none { it.id == sel.channelId }) return null
    val list = models[sel.channelId] ?: return null
    if (list.none { it.id == sel.modelId }) return null
    return sel
}
