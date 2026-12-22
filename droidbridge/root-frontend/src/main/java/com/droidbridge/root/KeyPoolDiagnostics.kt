package com.droidbridge.root

// ============================================================================
// 模型池诊断（已接入 ChatDiagnosticsPage「连接与诊断」）
// ----------------------------------------------------------------------------
// 挂载点：ChatDiagnosticsPage.kt 的 ChatDiagnosticsPage() 里，「会话统计」
// DiagnosticsCard 之后、底部免责声明之前挂 KeyPoolDiagnosticsSection，
// 状态（poolSnapshot / poolChecking / poolCheckNote / poolFailover）
// 提升在该页顶部，进页时 LaunchedEffect 拉一次快照。
//
// 池引擎现状（2026-12-11 实测）：手机端没有多 Key 池引擎——Rust agent.rs
// 只有单个 api_key + 单个 base_url（agent-config.json / agent-api-key），
// 多 Key 路由与故障转移在云端 Kesally 代理侧。因此本页按以下「期望契约」
// 定义 UI，不在本机编造 Key 列表：
//   * 快照：GET {baseUrl}/router/health，期望含 `keys[]`（见
//     PoolCredentialState 字段说明）；代理未上报时退回既有 `endpoints`
//     对象做端点级展示，并明确提示“未上报逐 Key 明细”。
//   * 全池自检：POST {baseUrl}/router/health-check {"probe": true}，
//     代理侧对每个已启用 Key 做 GET /v1/models 存活检查 + max_tokens=1
//     流式 TTFT 探针（只烧 1 个 token 的探针量），并区分 401/403。
//   * 单 Key 探针：POST {baseUrl}/router/health-check
//     {"probe": true, "key_id": "<id>"}；代理不支持 key_id 时忽略该
//     字段返回全池结果，本页只取命中该 id 的一行（取不到则提示未测出）。
//   * 故障转移测试：一次最小请求走池路由 = 上述全池自检的探针请求；
//     代理路由负责“坏 Key → 好 Key”接管，本页只验证结果：自检前/后
//     各拉一次快照，坏 Key 探针失败 + 好 Key 命中数增加/在线 =
//     「已验证」；全部正常 = 「无需转移」；全部不通 = 「转移失败」。
//   * 凭据纪律：快照只含状态与数字；代理若回传完整 api_key，解析时
//     立即用 maskApiKey() 脱敏，只存掩码，永不写日志、不进复制摘要。
// baseUrl 来源：本机 agent-config.json 的 base_url（su 读，见
// readAgentPoolBaseUrl），默认 https://work.h.kesally.ren；云端代理
// 127.0.0.1:18765 不写死，手机走自身网络直连池地址。
// ============================================================================

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** 池 base_url 默认值（与 Rust agent.rs 的 DEFAULT_BASE_URL 一致）。 */
internal const val DEFAULT_POOL_BASE_URL = "https://work.h.kesally.ren"

/**
 * 读本机 agent-config.json 的 base_url（su cat，正则提取；失败用默认值）。
 * 只读 base_url，不读 api_key——key 永不回读到 UI 进程。
 */
internal fun readAgentPoolBaseUrl(): String = try {
    val process = ProcessBuilder(
        "su", "-c", "cat '$AGENT_CONFIG_PATH' 2>/dev/null",
    ).redirectErrorStream(true).start()
    process.outputStream.close()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    Regex("\"base_url\"\\s*:\\s*\"([^\"]*)\"").find(output)?.groupValues?.get(1)
        ?.takeIf { it.startsWith("https://") } ?: DEFAULT_POOL_BASE_URL
} catch (_: Throwable) {
    DEFAULT_POOL_BASE_URL
}

/**
 * Key 掩码：只留首 4 位 + 末 4 位，中间一律打码；短 key 留首 2 位；
 * 空 key 显示“未设置”。返回结果永不等于原 key（长度 > 8 时），调用方
 * 不得再拼接、记录或展示原值。
 */
fun maskApiKey(raw: String): String {
    val key = raw.trim()
    if (key.isEmpty()) return "未设置"
    if (key.length <= 8) return key.take(2) + "••••"
    return key.take(4) + "••••" + key.takeLast(4)
}

/** 单个池 Key 的状态（与期望的 PoolCredential.state 对应）。 */
enum class PoolKeyStatus(val label: String) {
    OK("正常"),
    AUTH_FAILED("鉴权失败"),
    UNREACHABLE("连不上"),
    COOLING("冷却中"),
    DISABLED("未启用"),
    UNKNOWN("未知"),
}

/**
 * 期望的 PoolCredential 状态字段（池引擎——云端代理 / 未来多 Key 引擎——
 * 经 GET /router/health 的 `keys[]` 上报；本机单 key agent 只有一行时，
 * 代理侧同样以该形状上报）。
 *   id: Key 标识（如 "kesally-1"；无 id 时用 label）
 *   maskedKey: 已掩码的 Key（如 "sk-••••abcd"），永不含完整 Key
 *   enabled: 是否启用（未启用不参与探针与故障转移）
 *   status: 当前状态
 *   latencyMs: 上次往返延迟（毫秒），未测过为 null
 *   lastErrorCode: 上次错误码（如 "401"/"403"/"TIMEOUT"/"HTTP 500"），无为 null
 *   hits: 累计命中次数（该 Key 上成功走过的请求 + 探针）
 *   lastCheckedAtEpochMs: 上次检测时间戳（毫秒），未上报为 null
 */
data class PoolCredentialState(
    val id: String,
    val maskedKey: String,
    val enabled: Boolean,
    val status: PoolKeyStatus,
    val latencyMs: Long?,
    val lastErrorCode: String?,
    val hits: Long,
    val lastCheckedAtEpochMs: Long?,
)

/** 解析一个 keys[] 元素为 PoolCredentialState（api_key 到手即掩码）。 */
private fun parsePoolKeyObject(id: String, o: JSONObject): PoolCredentialState {
    val masked = o.optString("api_key_masked").ifBlank { o.optString("masked_key") }
        .ifBlank {
            val raw = o.optString("api_key")
            if (raw.isBlank()) "未上报" else maskApiKey(raw)
        }
    val enabled = o.optBoolean("enabled", true)
    val status = when {
        !enabled -> PoolKeyStatus.DISABLED
        o.optString("status", "") in listOf("online", "ok") -> PoolKeyStatus.OK
        o.optString("status", "") == "auth_failed" || o.optBoolean("auth_failed", false) ->
            PoolKeyStatus.AUTH_FAILED
        o.optString("status", "") in listOf("unreachable", "offline", "failed") ->
            PoolKeyStatus.UNREACHABLE
        o.optString("status", "") == "cooling" -> PoolKeyStatus.COOLING
        o.optString("status", "") == "disabled" -> PoolKeyStatus.DISABLED
        else -> PoolKeyStatus.UNKNOWN
    }
    val latencyMs = when {
        o.has("latency_ms") && !o.isNull("latency_ms") -> o.optLong("latency_ms")
        o.has("last_latency_ms") && !o.isNull("last_latency_ms") ->
            o.optDouble("last_latency_ms").toLong()
        else -> null
    }
    val lastErrorCode = o.optString("last_error_code")
        .ifBlank { o.optString("error_code") }
        .ifBlank { if (status == PoolKeyStatus.AUTH_FAILED) "401" else "" }
        .ifBlank { null }
    val lastCheckedAt = if (o.has("last_checked_at_ms") && !o.isNull("last_checked_at_ms")) {
        o.optLong("last_checked_at_ms")
    } else {
        null
    }
    return PoolCredentialState(
        id = id,
        maskedKey = masked,
        enabled = enabled,
        status = status,
        latencyMs = latencyMs,
        lastErrorCode = lastErrorCode,
        hits = o.optLong("hits", 0),
        lastCheckedAtEpochMs = lastCheckedAt,
    )
}

/** 单个池端点的状态（与代理 GET /router/health 的 endpoints.*.status 对应）。 */
enum class PoolEndpointState(val label: String) {
    ONLINE("在线"),
    COOLING("冷却中"),
    AUTH_FAILED("鉴权失败"),
    DISABLED("未启用"),
    UNKNOWN("未知"),
}

/** 单个池端点的快照行：只有状态与数字，没有任何凭据。 */
data class PoolEndpointStatus(
    val providerId: String,
    val state: PoolEndpointState,
    val authFailed: Boolean,
    /** 上次 TTFT（首 token 耗时，毫秒）；未测过为 null。 */
    val lastTtftMs: Double?,
    /** 上次往返延迟（毫秒）；未测过为 null。 */
    val lastLatencyMs: Double?,
    /** 累计命中次数（该端点上成功走过的请求 + 探针）。 */
    val hits: Long,
    val priority: Int,
    val tags: List<String>,
)

/** GET /router/health 的机器可读快照（app 侧解析结果）。 */
data class PoolSnapshot(
    val authFailed: Boolean,
    val lastLivenessOk: Boolean?,
    val endpoints: List<PoolEndpointStatus>,
    /** 逐 Key 明细（代理上报 keys[] 时才有；为空表示只拿到端点级快照）。 */
    val keys: List<PoolCredentialState> = emptyList(),
)

/** POST /router/health-check（全池自检）的返回摘要。 */
data class PoolSelfCheckResult(
    val ok: Boolean,
    /** 人话摘要，如 "自检完成：2 个端点在线，TTFT 最快 45ms"。 */
    val summaryText: String,
    /** 原始 JSON（诊断复制用，不含密钥）。 */
    val rawJson: String?,
    /** 自检中在线的 Key/端点 id。 */
    val onlineIds: List<String> = emptyList(),
    /** 自检中不通的 Key/端点 id。 */
    val failedIds: List<String> = emptyList(),
)

/** 故障转移测试结论（只看结果，不编造过程）。 */
enum class FailoverVerdict(val label: String) {
    VERIFIED("已验证"),
    ALL_OK("全部正常"),
    FAILED_ALL("全部不通"),
    INCONCLUSIVE("未验证"),
}

/** 一次故障转移测试的结果：结论 + 人话 + 接到请求的 Key + 坏 Key 列表。 */
data class PoolFailoverResult(
    val verdict: FailoverVerdict,
    val summaryText: String,
    val servedKeyId: String?,
    val failedKeyIds: List<String>,
)

/**
 * 故障转移结论（纯函数，可单测）：只根据探针事实下结论。
 * @param failedKeyIds 自检中失败的 Key id（401/403/连不上/超时）
 * @param onlineKeyIds 自检中在线的 Key id
 * @param servedKeyId 最小请求后命中数增加最多的 Key id（无则 null）
 * @param servedHitsDelta 该 Key 的命中增加数
 * @param checkOk 全池自检请求本身是否通（false = 代理没响应，无法下结论）
 */
fun summarizeFailover(
    failedKeyIds: List<String>,
    onlineKeyIds: List<String>,
    servedKeyId: String?,
    servedHitsDelta: Long,
    checkOk: Boolean,
): PoolFailoverResult {
    if (!checkOk || (failedKeyIds.isEmpty() && onlineKeyIds.isEmpty())) {
        return PoolFailoverResult(
            verdict = FailoverVerdict.INCONCLUSIVE,
            summaryText = "这次没测出结论（代理没响应或没上报 Key 状态），等会儿再试。",
            servedKeyId = null,
            failedKeyIds = failedKeyIds,
        )
    }
    if (onlineKeyIds.isEmpty()) {
        return PoolFailoverResult(
            verdict = FailoverVerdict.FAILED_ALL,
            summaryText = "故障转移失败：全部 Key 都不通（${failedKeyIds.joinToString("、")}），" +
                "最小请求没人接，请检查池密钥与网络后重试。",
            servedKeyId = null,
            failedKeyIds = failedKeyIds,
        )
    }
    if (failedKeyIds.isEmpty()) {
        return PoolFailoverResult(
            verdict = FailoverVerdict.ALL_OK,
            summaryText = "全部 Key 正常，最小请求成功，无需转移" +
                if (servedKeyId != null && servedHitsDelta > 0) {
                    "（由 $servedKeyId 接到，命中 +$servedHitsDelta）"
                } else {
                    ""
                } + "。",
            servedKeyId = servedKeyId,
            failedKeyIds = emptyList(),
        )
    }
    return PoolFailoverResult(
        verdict = FailoverVerdict.VERIFIED,
        summaryText = "故障转移已验证：坏 Key ${failedKeyIds.joinToString("、")} 已被跳过，" +
            "好 Key 接到最小请求" +
            if (servedKeyId != null && servedHitsDelta > 0) {
                "（$servedKeyId 命中 +$servedHitsDelta）"
            } else if (servedKeyId != null) {
                "（$servedKeyId 在线）"
            } else {
                ""
            } + "。",
        servedKeyId = servedKeyId,
        failedKeyIds = failedKeyIds,
    )
}

/**
 * 解析 GET /router/health 的 JSON。
 * 容错：字段缺失时用 null/UNKNOWN 兜底，整段解析失败返回 null（调用方显示"未获取"）。
 */
fun parsePoolSnapshot(json: String): PoolSnapshot? {
    return try {
        val root = JSONObject(json)
        val keys = ArrayList<PoolCredentialState>()
        val keysArr = root.optJSONArray("keys")
        if (keysArr != null) {
            for (i in 0 until keysArr.length()) {
                val o = keysArr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { o.optString("label") }
                if (id.isBlank()) continue
                keys.add(parsePoolKeyObject(id, o))
            }
        }
        val eps = root.optJSONObject("endpoints") ?: return PoolSnapshot(
            authFailed = root.optBoolean("auth_failed", false),
            lastLivenessOk = if (root.has("last_liveness_ok") && !root.isNull("last_liveness_ok")) {
                root.optBoolean("last_liveness_ok")
            } else {
                null
            },
            endpoints = emptyList(),
            keys = keys,
        )
        val list = ArrayList<PoolEndpointStatus>()
        val epKeys = eps.keys()
        while (epKeys.hasNext()) {
            val id = epKeys.next()
            val o = eps.optJSONObject(id) ?: continue
            val state = when (o.optString("status", "")) {
                "online" -> PoolEndpointState.ONLINE
                "cooling" -> PoolEndpointState.COOLING
                "auth_failed" -> PoolEndpointState.AUTH_FAILED
                "disabled" -> PoolEndpointState.DISABLED
                else -> PoolEndpointState.UNKNOWN
            }
            val tags = ArrayList<String>()
            val arr = o.optJSONArray("tags")
            if (arr != null) {
                for (i in 0 until arr.length()) tags.add(arr.optString(i))
            }
            list.add(
                PoolEndpointStatus(
                    providerId = id,
                    state = state,
                    authFailed = o.optBoolean("auth_failed", false),
                    lastTtftMs = if (o.has("last_ttft_ms") && !o.isNull("last_ttft_ms")) {
                        o.optDouble("last_ttft_ms")
                    } else {
                        null
                    },
                    lastLatencyMs = if (o.has("last_latency_ms") && !o.isNull("last_latency_ms")) {
                        o.optDouble("last_latency_ms")
                    } else {
                        null
                    },
                    hits = o.optLong("hits", 0),
                    priority = o.optInt("priority", 0),
                    tags = tags,
                ),
            )
        }
        // 优先级高的端点排前面，和代理路由顺序一致。
        list.sortByDescending { it.priority }
        PoolSnapshot(
            authFailed = root.optBoolean("auth_failed", false),
            lastLivenessOk = if (root.has("last_liveness_ok") && !root.isNull("last_liveness_ok")) {
                root.optBoolean("last_liveness_ok")
            } else {
                null
            },
            endpoints = list,
            keys = keys,
        )
    } catch (_: Exception) {
        null
    }
}

/** 拉取一次池快照：GET {baseUrl}/router/health（不带任何凭据）。 */
suspend fun fetchPoolSnapshot(baseUrl: String): PoolSnapshot? {
    return withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("${baseUrl.trimEnd('/')}/router/health")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) return@withContext null
            parsePoolSnapshot(conn.inputStream.bufferedReader().readText())
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/** 从一次 health-check 响应体里收集在线/不通的 Key/端点 id（keys[] 优先，次选 endpoints）。 */
private fun collectCheckIds(body: String): Pair<List<String>, List<String>> {
    val online = ArrayList<String>()
    val failed = ArrayList<String>()
    try {
        val root = JSONObject(body)
        val arr = root.optJSONArray("keys")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { o.optString("label") }
                if (id.isBlank()) continue
                val reachable = o.optBoolean("reachable", o.optString("status", "") in listOf("online", "ok"))
                if (reachable) online.add(id) else failed.add(id)
            }
            return online to failed
        }
        val eps = root.optJSONObject("endpoints") ?: return online to failed
        val epKeys = eps.keys()
        while (epKeys.hasNext()) {
            val id = epKeys.next()
            val o = eps.optJSONObject(id) ?: continue
            if (o.optBoolean("reachable", false)) online.add(id) else failed.add(id)
        }
    } catch (_: Exception) {
        // 解析失败不影响摘要文案，只丢 id 明细。
    }
    return online to failed
}

/**
 * 手动「全池自检」：POST {baseUrl}/router/health-check {"probe": true}。
 * 代理侧对每个端点做免费 GET /v1/models 存活检查 + max_tokens=1 流式
 * TTFT 探针（只烧 1 个 token 的探针量），并区分 401/403。
 * 返回人话摘要；调用方随后应再调 fetchPoolSnapshot() 刷新本节数字。
 */
suspend fun runFullPoolSelfCheck(baseUrl: String): PoolSelfCheckResult {
    return withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("${baseUrl.trimEnd('/')}/router/health-check")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 60_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.bufferedWriter().use { it.write("""{"probe": true}""") }
            val code = conn.responseCode
            val body = try {
                (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText()
            } catch (_: Exception) {
                null
            } ?: ""
            if (code !in 200..299) {
                return@withContext PoolSelfCheckResult(
                    ok = false,
                    summaryText = "自检没通（HTTP $code），等会儿再试。",
                    rawJson = body.ifBlank { null },
                )
            }
            val (onlineIds, failedIds) = collectCheckIds(body)
            val summary = try {
                val root = JSONObject(body)
                val eps = root.optJSONObject("endpoints")
                var online = 0
                var failed = 0
                var bestTtft: Double? = null
                if (eps != null) {
                    val keys = eps.keys()
                    while (keys.hasNext()) {
                        val o = eps.optJSONObject(keys.next()) ?: continue
                        if (o.optBoolean("reachable", false)) online++ else failed++
                        val probes = o.optJSONObject("probes")
                        if (probes != null) {
                            val pKeys = probes.keys()
                            while (pKeys.hasNext()) {
                                val p = probes.optJSONObject(pKeys.next())
                                if (p != null && p.optBoolean("ok", false) &&
                                    p.has("ttft_ms") && !p.isNull("ttft_ms")
                                ) {
                                    val t = p.optDouble("ttft_ms")
                                    bestTtft = if (bestTtft == null) t else minOf(bestTtft, t)
                                }
                            }
                        }
                    }
                }
                // 只有 keys[] 形状时用 id 明细计数。
                if (eps == null && (onlineIds.isNotEmpty() || failedIds.isNotEmpty())) {
                    online = onlineIds.size
                    failed = failedIds.size
                }
                buildString {
                    append("自检完成：$online 个端点在线")
                    if (failed > 0) append("，$failed 个不通")
                    if (bestTtft != null) append("，首 token 最快 ${bestTtft.toInt()}ms")
                }
            } catch (_: Exception) {
                "自检完成（摘要解析失败，数字见下方）"
            }
            PoolSelfCheckResult(
                ok = true, summaryText = summary, rawJson = body,
                onlineIds = onlineIds, failedIds = failedIds,
            )
        } catch (_: Exception) {
            PoolSelfCheckResult(
                ok = false,
                summaryText = "自检没通（网络或代理未响应），等会儿再试。",
                rawJson = null,
            )
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * 单 Key 探针：POST {baseUrl}/router/health-check {"probe": true, "key_id": id}，
 * 只取命中该 id 的一行返回；代理不支持 key_id 或取不到该行时返回 null
 *（调用方保留旧行并提示“没测出结果”）。不带任何凭据。
 */
suspend fun probeSinglePoolKey(baseUrl: String, keyId: String): PoolCredentialState? {
    return withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("${baseUrl.trimEnd('/')}/router/health-check")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 60_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
            }
            val safeId = keyId.replace("\"", "").replace("\\", "")
            conn.outputStream.bufferedWriter().use {
                it.write("""{"probe": true, "key_id": "$safeId"}""")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val body = conn.inputStream.bufferedReader().readText()
            val root = JSONObject(body)
            val arr = root.optJSONArray("keys")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { o.optString("label") }
                    if (id == keyId) return@withContext parsePoolKeyObject(id, o)
                }
                return@withContext null
            }
            // 端点级回退：endpoints 里同名端点转成一行 Key 状态。
            val eps = root.optJSONObject("endpoints") ?: return@withContext null
            val o = eps.optJSONObject(keyId) ?: return@withContext null
            val reachable = o.optBoolean("reachable", false)
            val probes = o.optJSONObject("probes")
            var ttft: Double? = null
            if (probes != null) {
                val pKeys = probes.keys()
                while (pKeys.hasNext()) {
                    val p = probes.optJSONObject(pKeys.next())
                    if (p != null && p.has("ttft_ms") && !p.isNull("ttft_ms")) {
                        val t = p.optDouble("ttft_ms")
                        ttft = if (ttft == null) t else minOf(ttft, t)
                    }
                }
            }
            PoolCredentialState(
                id = keyId,
                maskedKey = "未上报",
                enabled = true,
                status = if (reachable) PoolKeyStatus.OK else PoolKeyStatus.UNREACHABLE,
                latencyMs = ttft?.toLong(),
                lastErrorCode = null,
                hits = 0,
                lastCheckedAtEpochMs = System.currentTimeMillis(),
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * 故障转移测试（最小请求走池路由）：自检前/后各拉一次快照，全池自检的
 * max_tokens=1 探针就是那次最小请求；结论只看探针事实（见 summarizeFailover）。
 * 不带任何凭据，不读本机 key。
 */
suspend fun runFailoverTest(baseUrl: String): PoolFailoverResult {
    val before = fetchPoolSnapshot(baseUrl)
    val check = runFullPoolSelfCheck(baseUrl)
    val after = fetchPoolSnapshot(baseUrl)
    val keys = (after?.keys ?: before?.keys).orEmpty()
    val failedIds = when {
        check.failedIds.isNotEmpty() -> check.failedIds
        keys.isNotEmpty() -> keys.filter {
            it.enabled && (it.status == PoolKeyStatus.AUTH_FAILED ||
                it.status == PoolKeyStatus.UNREACHABLE)
        }.map { it.id }
        else -> emptyList()
    }
    val onlineIds = when {
        check.onlineIds.isNotEmpty() -> check.onlineIds
        keys.isNotEmpty() -> keys.filter {
            it.enabled && it.status == PoolKeyStatus.OK
        }.map { it.id }
        else -> emptyList()
    }
    // 接到最小请求的 Key：自检前后命中数增加最多的一个（keys 未上报时看端点）。
    var servedId: String? = null
    var servedDelta = 0L
    if (before != null && after != null) {
        val beforeHits = (before.keys.associate { it.id to it.hits } +
            before.endpoints.associate { it.providerId to it.hits })
        val afterHits = (after.keys.associate { it.id to it.hits } +
            after.endpoints.associate { it.providerId to it.hits })
        for ((id, hits) in afterHits) {
            val delta = hits - (beforeHits[id] ?: 0L)
            if (delta > servedDelta) {
                servedDelta = delta
                servedId = id
            }
        }
    }
    if (servedId == null && onlineIds.size == 1) servedId = onlineIds.first()
    return summarizeFailover(
        failedKeyIds = failedIds,
        onlineKeyIds = onlineIds,
        servedKeyId = servedId,
        servedHitsDelta = servedDelta,
        checkOk = check.ok,
    )
}

/**
 * 模型池诊断区（COMMERCIAL-UI-SPEC §1–2：只用 palette 颜色，卡片 16dp
 * 圆角 + 轻阴影不描边，正文 16sp/行高 1.4，标题 20sp 半粗）。
 * 每行只显示掩码 Key（maskApiKey），永不显示完整 Key。
 */
@Composable
fun KeyPoolDiagnosticsSection(
    snapshot: PoolSnapshot?,
    checking: Boolean,
    checkNote: String?,
    onRunSelfCheck: () -> Unit,
    failover: PoolFailoverResult? = null,
    failoverRunning: Boolean = false,
    onRunFailoverTest: () -> Unit = {},
    onProbeKey: ((String) -> Unit)? = null,
    probingKeyId: String? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .shadow(1.dp, shape, clip = false)
            .clip(shape)
            // v7.1.2 step3：卡片底色走公共玻璃口径 museCardFillAlphaV70，不再直接用 palette.cardAlpha。
.background(palette.card.copy(alpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, 0.6f, palette.glass, 1f)), shape),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "模型池",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = palette.text,
            )
            Text(
                "云端代理上各模型池 Key 的在线状态、延迟与命中数；只显示状态与数字、掩码 Key，不含完整密钥。",
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                color = palette.subText,
            )
            if (snapshot == null) {
                Text(
                    "还没拿到池状态，点下面「全池自检」试一次。",
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                    color = palette.subText,
                )
            } else if (snapshot.keys.isNotEmpty()) {
                for (key in snapshot.keys) {
                    Row(
                        Modifier.fillMaxWidth().testTag("keypool:key-${key.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when (key.status) {
                                        PoolKeyStatus.OK -> palette.ok
                                        PoolKeyStatus.AUTH_FAILED -> palette.danger
                                        PoolKeyStatus.UNREACHABLE -> palette.danger
                                        PoolKeyStatus.COOLING -> palette.accent
                                        else -> palette.faint
                                    },
                                ),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${key.id} · ${key.maskedKey}",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    lineHeight = 22.4.sp,
                                ),
                                color = palette.text,
                            )
                            Text(
                                buildString {
                                    append(key.status.label)
                                    if (!key.enabled) append("（已停用，不参与探针）")
                                    if (key.latencyMs != null) {
                                        append(" · 延迟 ${key.latencyMs}ms")
                                    }
                                    append(" · 上次错误 ${key.lastErrorCode ?: "无"}")
                                    append(" · 累计 ${key.hits} 次")
                                },
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    lineHeight = 22.4.sp,
                                ),
                                color = when (key.status) {
                                    PoolKeyStatus.AUTH_FAILED,
                                    PoolKeyStatus.UNREACHABLE -> palette.danger
                                    else -> palette.subText
                                },
                            )
                        }
                        if (onProbeKey != null && key.enabled) {
                            MuseButton(
                                onClick = { onProbeKey(key.id) },
                                enabled = probingKeyId == null && !checking && !failoverRunning,
                                style = MuseButtonStyle.Outline,
                                modifier = Modifier.testTag("keypool:probe-key-${key.id}"),
                            ) {
                                Text(
                                    if (probingKeyId == key.id) "测中…" else "测一次",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                if (snapshot.authFailed) {
                    Text(
                        "主池鉴权失败（401/403），请检查池密钥后重新自检。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.danger,
                    )
                }
            } else if (snapshot.endpoints.isEmpty()) {
                Text(
                    "代理没配任何池端点。",
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                    color = palette.subText,
                )
            } else {
                Text(
                    "池未上报逐 Key 明细，下面是端点级状态（同一个 Key 可能对应多个端点）。",
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                    color = palette.subText,
                )
                for (ep in snapshot.endpoints) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when (ep.state) {
                                        PoolEndpointState.ONLINE -> palette.ok
                                        PoolEndpointState.AUTH_FAILED -> palette.danger
                                        PoolEndpointState.COOLING -> palette.accent
                                        else -> palette.faint
                                    },
                                ),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                ep.providerId +
                                    if (ep.tags.isNotEmpty()) {
                                        " · ${ep.tags.joinToString(" / ")}"
                                    } else {
                                        ""
                                    },
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    lineHeight = 22.4.sp,
                                ),
                                color = palette.text,
                            )
                            Text(
                                buildString {
                                    append(ep.state.label)
                                    if (ep.lastTtftMs != null) {
                                        append(" · 首 token ${ep.lastTtftMs.toInt()}ms")
                                    }
                                    if (ep.lastLatencyMs != null) {
                                        append(" · 延迟 ${ep.lastLatencyMs.toInt()}ms")
                                    }
                                    append(" · 累计 ${ep.hits} 次")
                                },
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    lineHeight = 22.4.sp,
                                ),
                                color = when (ep.state) {
                                    PoolEndpointState.AUTH_FAILED -> palette.danger
                                    else -> palette.subText
                                },
                            )
                        }
                    }
                }
                if (snapshot.authFailed) {
                    Text(
                        "主池鉴权失败（401/403），请检查池密钥后重新自检。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.danger,
                    )
                }
            }
            if (checkNote != null) {
                Text(
                    checkNote,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                    color = palette.subText,
                )
            }
            MuseButton(
                onClick = onRunSelfCheck,
                enabled = !checking && !failoverRunning,
                modifier = Modifier.testTag("keypool:self-check"),
            ) {
                Text(if (checking) "自检中…" else "全池自检")
            }
            Text(
                "故障转移测试：发一次最小请求（max_tokens=1 探针）走池路由；" +
                    "若有坏 Key，路由应跳过它由好 Key 接到请求。只烧 1 个 token 的探针量。",
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                color = palette.subText,
            )
            if (failover != null) {
                Text(
                    "故障转移：${failover.verdict.label}——${failover.summaryText}",
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                    color = when (failover.verdict) {
                        FailoverVerdict.VERIFIED, FailoverVerdict.ALL_OK -> palette.ok
                        FailoverVerdict.FAILED_ALL -> palette.danger
                        FailoverVerdict.INCONCLUSIVE -> palette.subText
                    },
                    modifier = Modifier.testTag("keypool:failover-result"),
                )
            }
            MuseButton(
                onClick = onRunFailoverTest,
                enabled = !checking && !failoverRunning,
                modifier = Modifier.testTag("keypool:failover-test"),
            ) {
                Text(if (failoverRunning) "测试中…" else "故障转移测试")
            }
            Spacer(Modifier.size(4.dp))
        }
    }
}
