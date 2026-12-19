package com.droidbridge.root

// ============================================================================
// v7.0 小任务10：接待员模型选择器（号池模型列表拉取 + 任意切换持久化）。
// ----------------------------------------------------------------------------
// 数据契约（对照 runtime/src/agent.rs，不许凭印象改）：
// * 接待员/本地智能体的模型请求走 agent.rs 的 ask_model：POST
//   {base_url}/v1/chat/completions，body 的 "model" 取 agent-config.json 的
//   model 字段；agent.rs 每次 delegate()/delegate_and_wait() 都重新
//   load_config() 读盘（agent.rs:355 / 1621），所以写穿 agent-config.json
//   即刻生效——不需要重启 daemon、不需要任何"假开关"内存标志。
// * 模型列表：GET {base_url}/v1/models（OpenAI 兼容形状 {"data":[{id,…}]}），
//   带 agent-api-key 的 Bearer 头；base_url 与 Key 都来自机内 root-only 文件
//   （su 读，与 KeyPoolDiagnostics.readAgentPoolBaseUrl / AgentSections 同机制）。
//   Key 只在拉取函数内短暂持有：不落日志、不进 UI 状态、不写盘、不出错误文案。
// * 切换持久化：只改 agent-config.json 的 model 字段，enabled / base_url
//   原样保留（mergeAgentConfigModel 纯函数，单测钉住）；写回仍走
//   suWrite600（AgentSections.kt 既有实现，600 权限不变）。
// * 模型名合法性：与 AgentSettingsSection 保存校验一致（非空、无空白/引号），
//   写盘前先 validatePoolModelName，拒绝原样返回 false，不冒充成功。
// * 不碰 10 个 chmod 444 锁定文件；不改 Rust（编译产物属 SukiSU 模块构建，
//   本任务不出包）。
// ============================================================================

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一条号池模型（GET /v1/models 的 data[] 条目；只留 id/owned_by/created，无敏感字段）。 */
data class PoolModel(
    val id: String,
    val ownedBy: String? = null,
    val created: Long? = null,
)

/** 模型列表拉取结果：ok=false 时 errorText 给人话原因，绝不带 key 或响应原文。 */
data class PoolModelsResult(
    val ok: Boolean,
    val models: List<PoolModel> = emptyList(),
    val errorText: String? = null,
)

// ---- 纯函数（单测钉住；不依赖 org.json，本地单测无 Android 实现）-----------

/**
 * 从 JSON 里定位 `"arrayKey": [ … ]` 数组并按大括号配平逐个取出顶层对象原文。
 * 字符串内的 `{}` 与转义引号不参与配平；数组为空 / key 不存在 / 形状不符返回空表。
 */
internal fun extractJsonArrayObjects(json: String, arrayKey: String = "data"): List<String> {
    val keyIndex = json.indexOf("\"$arrayKey\"")
    if (keyIndex < 0) return emptyList()
    val arrayStart = json.indexOf('[', keyIndex)
    if (arrayStart < 0) return emptyList()
    val objects = ArrayList<String>()
    var depth = 0
    var objectStart = -1
    var inString = false
    var i = arrayStart + 1
    while (i < json.length) {
        val ch = json[i]
        if (inString) {
            if (ch == '\\') {
                i += 1 // 跳过转义后的字符
            } else if (ch == '"') {
                inString = false
            }
        } else {
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objectStart = i
                    depth += 1
                }
                '}' -> {
                    depth -= 1
                    if (depth == 0 && objectStart >= 0) {
                        objects.add(json.substring(objectStart, i + 1))
                        objectStart = -1
                    }
                    if (depth < 0) return objects // 形状坏掉就到此为止
                }
                ']' -> if (depth == 0) return objects // 数组结束
                else -> {}
            }
        }
        i += 1
    }
    return objects
}

/** 从一个 JSON 对象原文里取字符串字段（转义还原走 McpJson.unescape）；缺失返回 null。 */
internal fun jsonStringField(objJson: String, key: String): String? {
    val match = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""").find(objJson) ?: return null
    return McpJson.unescape(match.groupValues[1])
}

/** 解析 GET /v1/models 的响应体；data[] 缺失、条目无 id 都跳过，id 去重保序。 */
fun parsePoolModels(json: String): List<PoolModel> {
    val models = ArrayList<PoolModel>()
    for (entry in extractJsonArrayObjects(json, "data")) {
        val id = jsonStringField(entry, "id")?.trim().orEmpty()
        if (id.isEmpty()) continue
        val ownedBy = jsonStringField(entry, "owned_by")?.trim()?.ifEmpty { null }
        val created = Regex(""""created"\s*:\s*(\d+)""").find(entry)
            ?.groupValues?.get(1)?.toLongOrNull()
        models.add(PoolModel(id = id, ownedBy = ownedBy, created = created))
    }
    return models.distinctBy { it.id }
}

/** 模型名合法性（与 AgentSettingsSection 保存校验一致）：非空、无空白、无引号。 */
fun validatePoolModelName(name: String): Boolean =
    name.isNotEmpty() && name.none { it.isWhitespace() || it == '"' }

/**
 * 写穿模型选择：把现有 agent-config.json 的 model 字段换成 newModel，
 * enabled / base_url 原样保留（读不到时回落 DEFAULT_POOL_BASE_URL / false，
 * 与 agent.rs load_config 的默认一致）。返回新的 JSON 原文，纯函数可单测。
 */
internal fun mergeAgentConfigModel(
    existingJson: String,
    newModel: String,
    fallbackBaseUrl: String = DEFAULT_POOL_BASE_URL,
): String {
    val baseUrl = Regex(""""base_url"\s*:\s*"([^"]*)"""").find(existingJson)
        ?.groupValues?.get(1)
        ?.takeIf { it.startsWith("https://") }
        ?: fallbackBaseUrl
    val enabled = Regex(""""enabled"\s*:\s*(true|false)""").find(existingJson)
        ?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: false
    return """{"enabled":$enabled,"base_url":"${McpJson.escape(baseUrl)}","model":"${McpJson.escape(newModel)}"}"""
}

// ---- 网络 / 落盘（IO 层，真机生效路径）-------------------------------------

/** 读 agent-api-key（su cat）。只在 fetchPoolModels 内短暂持有，永不外泄。 */
internal fun readAgentApiKeyRaw(): String = suRead(AGENT_API_KEY_PATH).trim()

/**
 * 拉取号池模型列表：GET {baseUrl}/v1/models，Bearer 用机内 agent-api-key。
 * 只报状态与人话原因（HTTP 码 / 网络不通 / 列表为空），不带 key、不带响应原文。
 */
suspend fun fetchPoolModels(baseUrl: String): PoolModelsResult {
    return withContext(Dispatchers.IO) {
        var conn: java.net.HttpURLConnection? = null
        try {
            val key = readAgentApiKeyRaw()
            conn = (java.net.URL("${baseUrl.trimEnd('/')}/v1/models")
                .openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
                if (key.isNotEmpty()) setRequestProperty("Authorization", "Bearer $key")
            }
            val code = conn.responseCode
            if (code == 401 || code == 403) {
                return@withContext PoolModelsResult(
                    ok = false,
                    errorText = "池鉴权失败（HTTP $code），请检查 API key 后重试",
                )
            }
            if (code != 200) {
                return@withContext PoolModelsResult(
                    ok = false,
                    errorText = "池返回 HTTP $code，等会儿再试",
                )
            }
            val body = conn.inputStream.bufferedReader().readText()
            val models = parsePoolModels(body)
            if (models.isEmpty()) {
                PoolModelsResult(
                    ok = false,
                    errorText = "池响应里没有模型列表（data 为空或形状不符）",
                )
            } else {
                PoolModelsResult(ok = true, models = models)
            }
        } catch (_: Throwable) {
            PoolModelsResult(ok = false, errorText = "连不上池（网络不通或地址不对）")
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * 持久化接待员模型选择：写穿 agent-config.json 的 model 字段
 * （enabled/base_url 原样保留），写回走 suWrite600（600 权限不变）。
 * agent.rs 每次请求重读该文件 → 下一次接待员请求即用所选模型，真实生效。
 * 非法模型名 / su 写盘失败都返回 false，调用方如实报错，不冒充成功。
 */
suspend fun saveReceptionistModel(model: String): Boolean {
    val name = model.trim()
    if (!validatePoolModelName(name)) return false
    return withContext(Dispatchers.IO) {
        val existing = suRead(AGENT_CONFIG_PATH)
        val merged = mergeAgentConfigModel(existing, name)
        suWrite600(AGENT_CONFIG_PATH, merged)
    }
}
