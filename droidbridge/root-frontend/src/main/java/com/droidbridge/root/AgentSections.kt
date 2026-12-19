package com.droidbridge.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val AGENT_STATE_DIR = "/data/adb/droidbridge/muse-phone-agent"
internal const val AGENT_API_KEY_PATH = "$AGENT_STATE_DIR/agent-api-key"
internal const val AGENT_CONFIG_PATH = "$AGENT_STATE_DIR/agent-config.json"

/**
 * 本地智能体设置：粘贴账号池 API key、选择模型、启用开关。key 经 su stdin 写入
 * chmod 600 文件，永不出现在命令行/日志；配置写入 agent-config.json。
 */
@Composable
internal fun AgentSettingsSection(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    // v6.2：启用开关给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    var apiKey by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("glm-5.3-flash") }
    var enabled by remember { mutableStateOf(false) }
    var keySet by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val probe = withContext(Dispatchers.IO) { probeAgentSettings() }
        keySet = probe.first
        enabled = probe.second
        if (probe.third.isNotEmpty()) model = probe.third
    }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "本地智能体",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "手机本地观察-决策-行动循环，调用你的账号池模型干活，省 Muse 额度。粘贴 API key 并启用后，Muse 可通过 agent 工具委派任务。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseInput(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = if (keySet) "API key（已设置，留空不改）" else "API key",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("agent:apikey"),
            )
            MuseInput(
                value = model,
                onValueChange = { model = it },
                label = "模型",
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("agent:model"),
            )
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Switch(
                    checked = enabled,
                    onCheckedChange = { haptic(); enabled = it },
                    modifier = Modifier.testTag("agent:enabled"),
                )
                Text("启用本地智能体", style = MaterialTheme.typography.bodyMedium)
            }
            // 保存 + 重新自检并排：自检复用打开页时已跑的 probeAgentSettings，
            // 只报 Key/启用/模型三项状态，不回显 key 本身。
            androidx.compose.foundation.layout.Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
            MuseButton(
                onClick = {
                    if (saving) return@MuseButton
                    val key = apiKey.trim()
                    val modelName = model.trim()
                    when {
                        key.any { it.isWhitespace() } || key.length > 4096 -> {
                            message = "API key 格式不对，请检查粘贴内容"
                            messageIsError = true
                        }
                        modelName.isEmpty() || modelName.any { it.isWhitespace() || it == '"' } -> {
                            message = "模型名不能为空或含空白/引号"
                            messageIsError = true
                        }
                        else -> {
                            saving = true
                            message = null
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    saveAgentSettings(key, modelName, enabled)
                                }
                                if (ok) {
                                    if (key.isNotEmpty()) keySet = true
                                    apiKey = ""
                                    message = "已保存"
                                    messageIsError = false
                                } else {
                                    message = "保存失败，请在 SukiSU/Magisk 中给本 App 授予 root 权限后重试"
                                    messageIsError = true
                                }
                                saving = false
                            }
                        }
                    }
                },
                enabled = !saving,
                modifier = Modifier.testTag("agent:save"),
            ) {
                Text(if (saving) "保存中…" else "保存")
            }
            MuseButton(
                onClick = {
                    if (saving) return@MuseButton
                    scope.launch {
                        val probe = withContext(Dispatchers.IO) { probeAgentSettings() }
                        keySet = probe.first
                        enabled = probe.second
                        if (probe.third.isNotEmpty()) model = probe.third
                        message = "自检：Key ${if (probe.first) "已设置" else "未设置"} · " +
                            "${if (probe.second) "已启用" else "未启用"} · 模型 ${probe.third.ifEmpty { "未设置" }}"
                        messageIsError = false
                    }
                },
                enabled = !saving,
                modifier = Modifier.testTag("agent:selfcheck"),
            ) { Text("重新自检") }
            }
            message?.let { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("agent:message"),
                )
            }
        }
    }
}

/** Returns (keySet, enabled, model) read through su; never returns the key itself. */
internal fun probeAgentSettings(): Triple<Boolean, Boolean, String> = try {
    val command =
        "[ -s '$AGENT_API_KEY_PATH' ] && echo KEYSET || echo KEYUNSET; cat '$AGENT_CONFIG_PATH' 2>/dev/null"
    val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
    process.outputStream.close()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    val keySet = output.contains("KEYSET")
    val enabled = output.contains("\"enabled\":true") || output.contains("\"enabled\": true")
    val model = Regex("\"model\"\\s*:\\s*\"([^\"]*)\"").find(output)?.groupValues?.get(1) ?: ""
    Triple(keySet, enabled, model)
} catch (_: Throwable) {
    Triple(false, false, "")
}

/** Writes key (when non-empty) and config in separate su invocations; both 600. */
internal fun saveAgentSettings(key: String, model: String, enabled: Boolean): Boolean = try {
    val config =
        "{\"enabled\":$enabled,\"base_url\":\"https://work.h.kesally.ren\",\"model\":\"$model\"}"
    fun write(path: String, content: String): Boolean {
        val process = ProcessBuilder(
            "su", "-c",
            "mkdir -p '$AGENT_STATE_DIR' && cat > '$path' && chmod 600 '$path'",
        ).redirectErrorStream(false).start()
        process.outputStream.bufferedWriter().use { it.write(content) }
        val finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        return finished && process.exitValue() == 0
    }
    (key.isEmpty() || write(AGENT_API_KEY_PATH, key)) && write(AGENT_CONFIG_PATH, config)
} catch (_: Throwable) {
    false
}

/**
 * 接待员模型选择器（v7.0 小任务10）：从号池 GET /v1/models 拉真实模型列表，
 * 点选任意一个写穿 agent-config.json 的 model 字段（600 权限不变）。
 * agent.rs 每次 delegate 都重读该文件（agent.rs:355/1621），所以下一次
 * 接待员/本地智能体请求即用所选模型——真开关，非内存假状态。
 * 另留手输兜底：池地址临时拉不到列表时，模型名仍可手动填（同一校验）。
 */
@Composable
internal fun ReceptionistModelSection(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf(DEFAULT_POOL_BASE_URL) }
    var currentModel by remember { mutableStateOf("") }
    var models by remember { mutableStateOf<List<PoolModel>>(emptyList()) }
    var loadingModels by remember { mutableStateOf(false) }
    var fetchNote by remember { mutableStateOf<String?>(null) }
    var savingModel by remember { mutableStateOf(false) }
    var saveNote by remember { mutableStateOf<String?>(null) }
    var saveNoteIsError by remember { mutableStateOf(false) }
    var manualModel by remember { mutableStateOf("") }

    suspend fun refreshConfig() {
        val probe = probeAgentSettings()
        if (probe.third.isNotEmpty()) currentModel = probe.third
    }

    LaunchedEffect(Unit) {
        baseUrl = withContext(Dispatchers.IO) { readAgentPoolBaseUrl() }
        refreshConfig()
    }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "接待员模型",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "接待员用账号池里的哪个模型回复，在这里任意切换：列表从池接口拉取，选中即写盘生效，无需重启。当前：${currentModel.ifEmpty { "未设置（用池默认）" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseButton(
                onClick = {
                    if (loadingModels || savingModel) return@MuseButton
                    loadingModels = true
                    fetchNote = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { fetchPoolModels(baseUrl) }
                        models = if (result.ok) result.models else emptyList()
                        fetchNote = if (result.ok) {
                            "拉到 ${result.models.size} 个模型，点一个即切换"
                        } else {
                            result.errorText
                        }
                        loadingModels = false
                    }
                },
                enabled = !loadingModels && !savingModel,
                modifier = Modifier.testTag("receptionist:fetch-models"),
            ) {
                Text(if (loadingModels) "拉取中…" else "拉取池模型列表")
            }
            if (models.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    models.forEach { poolModel ->
                        val selected = poolModel.id == currentModel
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("receptionist:model-${poolModel.id}"),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    poolModel.id,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                                poolModel.ownedBy?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            MuseButton(
                                onClick = {
                                    if (savingModel || loadingModels) return@MuseButton
                                    savingModel = true
                                    saveNote = null
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { saveReceptionistModel(poolModel.id) }
                                        if (ok) {
                                            currentModel = poolModel.id
                                            saveNote = "已切换并写盘：${poolModel.id}"
                                            saveNoteIsError = false
                                        } else {
                                            saveNote = "切换失败（写盘没成功，请授予 root 后重试）"
                                            saveNoteIsError = true
                                        }
                                        savingModel = false
                                    }
                                },
                                enabled = !savingModel && !loadingModels && poolModel.id != currentModel,
                                style = if (selected) MuseButtonStyle.Tonal else MuseButtonStyle.Outline,
                                modifier = Modifier.testTag("receptionist:select-${poolModel.id}"),
                            ) {
                                Text(if (selected) "当前" else "切换")
                            }
                        }
                    }
                }
            }
            fetchNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (models.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("receptionist:fetch-note"),
                )
            }
            Text(
                "池列表拉不到时手动填模型名（同一校验：非空、无空白/引号）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MuseInput(
                    value = manualModel,
                    onValueChange = { manualModel = it },
                    label = "手动指定模型",
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("receptionist:manual-model"),
                )
                MuseButton(
                    onClick = {
                        if (savingModel) return@MuseButton
                        val name = manualModel.trim()
                        if (!validatePoolModelName(name)) {
                            saveNote = "模型名不能为空或含空白/引号"
                            saveNoteIsError = true
                            return@MuseButton
                        }
                        savingModel = true
                        saveNote = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { saveReceptionistModel(name) }
                            if (ok) {
                                currentModel = name
                                manualModel = ""
                                saveNote = "已切换并写盘：$name"
                                saveNoteIsError = false
                            } else {
                                saveNote = "切换失败（写盘没成功，请授予 root 后重试）"
                                saveNoteIsError = true
                            }
                            savingModel = false
                        }
                    },
                    enabled = !savingModel,
                    modifier = Modifier.testTag("receptionist:save-manual"),
                ) { Text("保存") }
            }
            saveNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (saveNoteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("receptionist:save-note"),
                )
            }
        }
    }
}

/**
 * MCP 服务器设置：用户添加远程 HTTP MCP 服务器（名称+URL+可选鉴权头），
 * 写入 state/mcp-servers.json（chmod 600）。本地智能体按需发现/选择工具，
 * 不全量塞提示词；无预置第三方服务器。
 */
@Composable
internal fun McpServersSection(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var auth by rememberSaveable { mutableStateOf("") }
    var servers by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            servers = withContext(Dispatchers.IO) { readMcpServers() }
        }
    }
    LaunchedEffect(Unit) { refresh() }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Skill 能力", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                "给本地模型装上 Skill：添加远程工具服务后，智能体会按任务挑选相关能力（不全量加载）；只读能力自动执行，写操作需确认。鉴权信息只保存在本机，不上传。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            servers.forEach { (serverName, serverUrl) ->
                androidx.compose.foundation.layout.Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("$serverName\n$serverUrl", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    MuseButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { removeMcpServer(serverName) }
                            refresh()
                        }
                    }) { Text("删除") }
                }
            }
            MuseInput(
                value = name, onValueChange = { name = it },
                label = "名称", singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("mcp:name"),
            )
            MuseInput(
                value = url, onValueChange = { url = it },
                label = "URL（https://…/mcp）", singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("mcp:url"),
            )
            MuseInput(
                value = auth, onValueChange = { auth = it },
                label = "鉴权头（可选，如 Authorization: Bearer …）", singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("mcp:auth"),
            )
            MuseButton(
                onClick = {
                    val n = name.trim(); val u = url.trim(); val a = auth.trim()
                    when {
                        n.isEmpty() || n.any { it.isWhitespace() || it == '"' } ->
                            message = "名称不能为空或含空白/引号"
                        !(u.startsWith("https://") || u.startsWith("http://")) || u.any { it.isWhitespace() || it == '"' } ->
                            message = "URL 需以 http(s):// 开头且无空白"
                        a.contains('"') -> message = "鉴权头不能含引号"
                        else -> scope.launch {
                            val ok = withContext(Dispatchers.IO) { addMcpServer(n, u, a) }
                            message = if (ok) "已添加" else "保存失败，请授予 root 后重试"
                            if (ok) { name = ""; url = ""; auth = ""; refresh() }
                        }
                    }
                },
                modifier = Modifier.testTag("mcp:add"),
            ) { Text("添加 Skill") }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

internal const val MCP_SERVERS_PATH = "$AGENT_STATE_DIR/mcp-servers.json"

internal fun suRead(path: String): String = try {
    val process = ProcessBuilder("su", "-c", "cat '$path' 2>/dev/null").redirectErrorStream(true).start()
    process.outputStream.close()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    output
} catch (_: Throwable) { "" }

internal fun suWrite600(path: String, content: String): Boolean = try {
    val process = ProcessBuilder(
        "su", "-c",
        "mkdir -p '$AGENT_STATE_DIR' && cat > '$path' && chmod 600 '$path'",
    ).redirectErrorStream(false).start()
    process.outputStream.bufferedWriter().use { it.write(content) }
    val finished = process.waitFor(20, TimeUnit.SECONDS)
    if (!finished) process.destroyForcibly()
    finished && process.exitValue() == 0
} catch (_: Throwable) { false }

/** Returns (name, url) pairs; auth headers are never read back into the UI. */
internal fun readMcpServers(): List<Pair<String, String>> {
    val text = suRead(MCP_SERVERS_PATH)
    val names = Regex(""""name"\s*:\s*"([^"]*)"""").findAll(text).map { it.groupValues[1] }.toList()
    val urls = Regex(""""url"\s*:\s*"([^"]*)"""").findAll(text).map { it.groupValues[1] }.toList()
    return names.zip(urls)
}

internal fun addMcpServer(name: String, url: String, auth: String): Boolean {
    val existing = suRead(MCP_SERVERS_PATH).trim()
    val entry = if (auth.isEmpty()) {
        """{"name":"$name","url":"$url"}"""
    } else {
        """{"name":"$name","url":"$url","auth_header":"$auth"}"""
    }
    val merged = when {
        existing.isEmpty() || existing == "[]" -> "[$entry]"
        existing.endsWith("]") -> existing.dropLast(1) + ",$entry]"
        else -> "[$entry]"
    }
    return suWrite600(MCP_SERVERS_PATH, merged)
}

internal fun removeMcpServer(name: String): Boolean {
    val text = suRead(MCP_SERVERS_PATH)
    val entries = Regex("""\{[^{}]*\}""").findAll(text).map { it.value }
        .filterNot { it.contains(""""name":"$name"""") || it.contains(""""name": "$name"""") }
        .toList()
    return suWrite600(MCP_SERVERS_PATH, entries.joinToString(",", "[", "]"))
}

