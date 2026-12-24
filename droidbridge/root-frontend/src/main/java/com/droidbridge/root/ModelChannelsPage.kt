package com.droidbridge.root

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbridge.ui.R
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 模型渠道页 / 详情页 / 编辑页 / 添加渠道页。
 *
 * 原则：
 * - 自定义渠道名称完全由用户自填（WorkBuddy 只是参考图里的一个示例自定义名，绝非预置）；
 * - 兼容协议 OpenAI / Anthropic / Responses 三选真实适配：拉模型路径、鉴权头与响应解析分别处理，
 *   Responses 端点若不支持拉模型列表则如实报错，绝不假成功；
 * - API Key 只存 Android Keystore AES-GCM 加密存储；已保存只显示「已保存」，留空表示不修改、不回显明文，
 *   眼睛/粘贴只作用于本次输入；
 * - 自定义请求头可选折叠、持久化、保留头不被覆盖，测试与拉模型请求真实带上；
 * - 模型标签：接口明确返回优先，缺失字段由本地目录映射补齐，仍未知显示「未知」，不瞎标。
 */
@Composable
internal fun ModelChannelsPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var channels by remember { mutableStateOf(loadInitialModelChannels(context)) }
    var modelsByChannel by remember {
        mutableStateOf<Map<String, List<ChannelModel>>>(
            loadCachedModels(context, loadInitialModelChannels(context)),
        )
    }
    var fetchErrors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var hasKeyByChannel by remember {
        mutableStateOf(channels.associate { it.id to ChannelKeyStore.hasKey(context, it.id) })
    }
    val savedSelection = remember {
        ChannelKeyStore.loadChannelConfig(context, ChannelKeyStore.DEFAULT_SELECTION_ID)
    }
    var selection by remember { mutableStateOf(savedSelection?.defaultModel) }
    var mode by remember {
        mutableStateOf(savedSelection?.defaultMode ?: DefaultModelMode.LAST_USED)
    }
    var screen by remember { mutableStateOf<ChannelScreen>(ChannelScreen.List) }

    val resolvedSelection = resolveDefault(selection, channels, modelsByChannel)
    val activeChannel = when (val s = screen) {
        is ChannelScreen.Detail -> channels.firstOrNull { it.id == s.channelId }
        is ChannelScreen.Edit -> channels.firstOrNull { it.id == s.channelId }
        else -> null
    }
    // 若编辑/详情期间渠道被外部删除，自动退回列表
    LaunchedEffectFallback(screen, activeChannel, onReset = { screen = ChannelScreen.List })

    val onBackPressed: () -> Unit = {
        screen = when (val s = screen) {
            is ChannelScreen.Edit -> ChannelScreen.Detail(s.channelId)
            is ChannelScreen.Add -> ChannelScreen.List
            is ChannelScreen.Detail -> ChannelScreen.List
            ChannelScreen.List -> {
                onBack()
                ChannelScreen.List
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .museHazeSource()
            .museBounceOverscroll()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = 18.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        when (val s = screen) {
            ChannelScreen.List -> {
                ChannelListHome(
                    channels = channels,
                    modelsByChannel = modelsByChannel,
                    mode = mode,
                    resolvedSelection = resolvedSelection,
                    onModeChange = { newMode ->
                        mode = newMode
                        val nextSel = selection?.copy(mode = newMode)
                        selection = nextSel
                        saveDefaultSelection(context, nextSel, newMode)
                    },
                    onSelectModel = { channelId, modelId ->
                        val nextSel = DefaultModelSelection(DefaultModelMode.FIXED, channelId, modelId)
                        selection = nextSel
                        mode = DefaultModelMode.FIXED
                        saveDefaultSelection(context, nextSel)
                    },
                    onOpenChannel = { ch -> screen = ChannelScreen.Detail(ch.id) },
                    onAddChannel = { screen = ChannelScreen.Add },
                )
            }

            is ChannelScreen.Detail -> {
                val ch = activeChannel
                if (ch != null) {
                    val detailModels = modelsByChannel[ch.id].orEmpty()
                    ChannelDetailScreen(
                        channel = ch,
                        models = detailModels,
                        fetchError = fetchErrors[ch.id],
                        savedKeyPresent = hasKeyByChannel[ch.id] == true,
                        defaultSelection = resolvedSelection,
                                                onBack = { screen = ChannelScreen.List },
                        onEdit = { screen = ChannelScreen.Edit(ch.id) },
                        onTestResult = { result, testedBaseUrl, testedKey, testedProtocol, testedHeaders ->
                            val currentHeaders = ChannelKeyStore.loadChannelConfig(context, ch.id)?.extraHeaders
                                ?: ch.extraHeaders
                            if (isChannelTestSnapshotCurrent(
                                    currentChannels = channels,
                                    channelId = ch.id,
                                    testedBaseUrl = testedBaseUrl,
                                    testedKey = testedKey,
                                    currentKey = ChannelKeyStore.loadKey(context, ch.id),
                                    testedProtocol = testedProtocol,
                                    currentProtocol = channels.first { it.id == ch.id }.protocol,
                                    testedHeaders = testedHeaders,
                                    currentHeaders = currentHeaders,
                                )
                            ) {
                                val enriched = enrichModelsWithCatalog(result.models)
                                channels = channels.map { c ->
                                    if (c.id == ch.id) {
                                        if (result.ok) {
                                            c.copy(status = ChannelStatus.OK, lastTestedAtMs = System.currentTimeMillis())
                                        } else {
                                            c.copy(status = ChannelStatus.FAILED)
                                        }
                                    } else c
                                }
                                persistChannelStatuses(context, channels)
                                if (result.ok) {
                                    modelsByChannel = modelsByChannel + (ch.id to enriched)
                                    fetchErrors = fetchErrors - ch.id
                                    saveCachedModels(context, ch.id, enriched)
                                                                } else {
                                    modelsByChannel = modelsByChannel - ch.id
                                    fetchErrors = fetchErrors + (ch.id to (result.errorText ?: "连接失败"))
                                                                }
                            }
                        },
                        onSelectDefault = { model ->
                            val nextSel = DefaultModelSelection(DefaultModelMode.FIXED, ch.id, model.id)
                            selection = nextSel
                            mode = DefaultModelMode.FIXED
                            saveDefaultSelection(context, nextSel)
                        },
                        onDeleteChannel = {
                            ChannelKeyStore.clearKey(context, ch.id)
                            ChannelKeyStore.clearChannelConfig(context, ch.id)
                            ChannelKeyStore.clearCachedModels(context, ch.id)
                            val updated = channels.filter { it.id != ch.id }
                            ChannelKeyStore.saveCustomChannels(
                                context,
                                updated.filter { it.group == ChannelGroup.CUSTOM },
                            )
                            if (selection?.channelId == ch.id) {
                                selection = null
                                saveDefaultSelection(context, null)
                            }
                            hasKeyByChannel = hasKeyByChannel - ch.id
                            modelsByChannel = modelsByChannel - ch.id
                            channels = updated
                            screen = ChannelScreen.List
                        },
                    )
                }
            }

            is ChannelScreen.Edit -> {
                val ch = activeChannel
                if (ch != null) {
                    ChannelEditScreen(
                        title = "编辑渠道",
                        initialChannel = ch,
                        savedKeyPresent = hasKeyByChannel[ch.id] == true,
                        existingChannels = channels.filter { it.id != ch.id },
                        initialModelCount = modelsByChannel[ch.id]?.size ?: 0,
                        onModelsFetched = { list -> modelsByChannel = modelsByChannel + (ch.id to list) },
                        onCancel = { screen = ChannelScreen.Detail(ch.id) },
                        onSave = { name, protocol, baseUrl, newKeyOrNull, clearKey, headers ->
                            val normalized = normalizeBaseUrl(baseUrl).getOrElse {
                                return@ChannelEditScreen false
                            }
                            if (newKeyOrNull != null) {
                                if (!ChannelKeyStore.saveKey(context, ch.id, newKeyOrNull)) return@ChannelEditScreen false
                            } else if (clearKey) {
                                if (!ChannelKeyStore.clearKey(context, ch.id)) return@ChannelEditScreen false
                            }
                            val endpointChanged = ch.baseUrl != normalized || ch.protocol != protocol
                            val updated = channels.map { c ->
                                if (c.id == ch.id) {
                                    c.copy(
                                        name = name.trim(),
                                        protocol = protocol,
                                        baseUrl = normalized,
                                        extraHeaders = sanitizeExtraHeaders(headers),
                                        status = if (endpointChanged) ChannelStatus.UNTESTED else c.status,
                                        lastTestedAtMs = if (endpointChanged) null else c.lastTestedAtMs,
                                    )
                                } else c
                            }
                            channels = updated
                            persistChannelList(context, updated)
                            hasKeyByChannel = hasKeyByChannel + (ch.id to ChannelKeyStore.hasKey(context, ch.id))
                            if (endpointChanged || clearKey || newKeyOrNull != null) {
                                modelsByChannel = modelsByChannel - ch.id
                                ChannelKeyStore.clearCachedModels(context, ch.id)
                            }
                            screen = ChannelScreen.Detail(ch.id)
                            true
                        },
                    )
                }
            }

            ChannelScreen.Add -> {
                ChannelEditScreen(
                    title = "添加渠道",
                    initialChannel = null,
                    savedKeyPresent = false,
                    existingChannels = channels,
                    initialModelCount = 0,
                    onCancel = { screen = ChannelScreen.List },
                    onSave = { name, protocol, baseUrl, newKeyOrNull, clearKey, headers ->
                        if (ChannelKeyStore.loadCustomChannels(context) == null) {
                            // 首次添加自定义渠道时，把索引落盘（不预置任何自定义渠道）
                            ChannelKeyStore.saveCustomChannels(context, emptyList())
                        }
                        val newId = nextCustomChannelId(channels)
                        val built = buildCustomChannel(
                            rawName = name,
                            rawBaseUrl = baseUrl,
                            channels = channels,
                            newId = newId,
                            protocol = protocol,
                            extraHeaders = headers,
                        ).getOrElse { return@ChannelEditScreen false }
                        val newKey = newKeyOrNull
                        if (!newKey.isNullOrBlank()) {
                            if (!ChannelKeyStore.saveKey(context, newId, newKey)) return@ChannelEditScreen false
                        } else if (clearKey) {
                            ChannelKeyStore.clearKey(context, newId)
                        }
                        val updated = channels + built
                        channels = updated
                        persistChannelList(context, updated)
                        hasKeyByChannel = hasKeyByChannel + (newId to ChannelKeyStore.hasKey(context, newId))
                        screen = ChannelScreen.Detail(newId)
                        true
                    },
                )
            }
        }
    }
}

internal sealed class ChannelScreen {
    data object List : ChannelScreen()
    data class Detail(val channelId: String) : ChannelScreen()
    data class Edit(val channelId: String) : ChannelScreen()
    data object Add : ChannelScreen()
}

@Composable
private fun LaunchedEffectFallback(
    screen: ChannelScreen,
    activeChannel: ModelChannel?,
    onReset: () -> Unit,
) {
    androidx.compose.runtime.LaunchedEffect(screen, activeChannel) {
        if ((screen is ChannelScreen.Detail || screen is ChannelScreen.Edit) && activeChannel == null) {
            onReset()
        }
    }
}

// ---- 本地状态种子与持久化恢复 ----------------------------------------------

internal fun loadInitialModelChannels(context: Context): List<ModelChannel> {
    val savedCustom = ChannelKeyStore.loadCustomChannels(context)
    val builtIns = initialModelChannels().filter { it.group != ChannelGroup.CUSTOM }.map { base ->
        val cfg = ChannelKeyStore.loadChannelConfig(context, base.id)
        if (cfg != null) {
            base.copy(
                baseUrl = cfg.baseUrl.ifBlank { base.baseUrl },
                name = cfg.name.ifBlank { base.name },
                protocol = cfg.protocol,
                extraHeaders = cfg.extraHeaders,
            )
        } else {
            base
        }
    }
    // 自定义分组绝不预置 WorkBuddy 或任何其他渠道：仅来自用户自建的持久化索引。
    val custom = savedCustom.orEmpty()
    return builtIns + custom
}

internal fun persistChannelList(context: Context, channels: List<ModelChannel>) {
    ChannelKeyStore.saveCustomChannels(context, channels.filter { it.group == ChannelGroup.CUSTOM })
    channels.filter { it.group != ChannelGroup.CUSTOM }.forEach { c ->
        val existing = ChannelKeyStore.loadChannelConfig(context, c.id)
        ChannelKeyStore.saveChannelConfig(
            context,
            c.id,
            ChannelKeyStore.ChannelConfig(
                name = c.name,
                baseUrl = c.baseUrl,
                defaultModel = existing?.defaultModel,
                defaultMode = existing?.defaultMode ?: DefaultModelMode.LAST_USED,
                protocol = c.protocol,
                extraHeaders = c.extraHeaders,
            ),
        )
    }
}

private fun persistChannelStatuses(context: Context, channels: List<ModelChannel>) {
    persistChannelList(context, channels)
}

internal fun saveDefaultSelection(
    context: Context,
    selection: DefaultModelSelection?,
    mode: DefaultModelMode = selection?.mode ?: DefaultModelMode.LAST_USED,
) {
    ChannelKeyStore.saveChannelConfig(
        context,
        ChannelKeyStore.DEFAULT_SELECTION_ID,
        ChannelKeyStore.ChannelConfig(defaultModel = selection, defaultMode = mode),
    )
}

/** 初始内置渠道：官方与订阅占位（未接入）；自定义分组初始为空，不预置任何自定义渠道名。 */
internal fun initialModelChannels(): List<ModelChannel> = listOf(
    ModelChannel(
        id = "deepseek",
        name = "DeepSeek",
        group = ChannelGroup.OFFICIAL,
        baseUrl = "https://api.deepseek.com/v1",
        status = ChannelStatus.UNCONFIGURED,
    ),
    ModelChannel(
        id = "openai",
        name = "OpenAI",
        group = ChannelGroup.OFFICIAL,
        baseUrl = "https://api.openai.com/v1",
        status = ChannelStatus.UNCONFIGURED,
    ),
    ModelChannel(
        id = "chatgpt",
        name = "ChatGPT",
        group = ChannelGroup.SUBSCRIPTION,
        baseUrl = "https://api.openai.com/v1",
        status = ChannelStatus.UNCONFIGURED,
    ),
    ModelChannel(
        id = "claude",
        name = "Claude",
        group = ChannelGroup.SUBSCRIPTION,
        baseUrl = "https://api.anthropic.com",
        protocol = ChannelProtocol.ANTHROPIC,
        status = ChannelStatus.UNCONFIGURED,
    ),
)

internal fun canOpenChannel(channel: ModelChannel): Boolean =
    channel.group == ChannelGroup.CUSTOM && channel.status != ChannelStatus.UNCONFIGURED

internal fun nextCustomChannelId(channels: List<ModelChannel>): String {
    val used = channels.map { it.id }.toSet()
    var n = 1
    while (used.contains("custom-$n")) n++
    return "custom-$n"
}

internal fun buildCustomChannel(
    rawName: String,
    rawBaseUrl: String,
    channels: List<ModelChannel>,
    newId: String,
    protocol: ChannelProtocol = ChannelProtocol.OPENAI,
    extraHeaders: Map<String, String> = emptyMap(),
): Result<ModelChannel> {
    val name = rawName.trim()
    if (name.isEmpty()) return Result.failure(IllegalArgumentException("请输入渠道名称"))
    if (channels.any { it.name.trim().equals(name, ignoreCase = true) }) {
        return Result.failure(IllegalArgumentException("名称已存在，请换一个名称"))
    }
    val normalized = normalizeBaseUrl(rawBaseUrl).getOrElse { error ->
        return Result.failure(IllegalArgumentException(error.message ?: "Base URL 格式非法"))
    }
    val duplicatedBase = channels.any { existing ->
        val existingNormalized = normalizeBaseUrl(existing.baseUrl).getOrNull()
            ?: existing.baseUrl.trim().trimEnd('/')
        existingNormalized.equals(normalized, ignoreCase = true)
    }
    if (duplicatedBase) {
        return Result.failure(IllegalArgumentException("该 Base URL 已存在，请勿重复添加"))
    }
    return Result.success(
        ModelChannel(
            id = newId,
            name = name,
            group = ChannelGroup.CUSTOM,
            baseUrl = normalized,
            status = ChannelStatus.UNTESTED,
            protocol = protocol,
            extraHeaders = sanitizeExtraHeaders(extraHeaders),
        ),
    )
}

// ---- 测试连接与协议适配 ------------------------------------------------------

data class ChannelTestResult(
    val ok: Boolean,
    val models: List<ChannelModel>,
    val errorText: String?,
)

internal fun channelTestResultFromBody(
    body: String,
    protocol: ChannelProtocol = ChannelProtocol.OPENAI,
): ChannelTestResult {
    val models = parseModelsJsonOrNull(body, protocol)
        ?: return ChannelTestResult(
            false,
            emptyList(),
            if (protocol == ChannelProtocol.RESPONSES) {
                "Responses 端点未返回有效模型列表（该接口可能不支持 /models），请改用 OpenAI 或 Anthropic 协议"
            } else {
                "响应格式非预期：未找到模型列表 data"
            },
        )
    return ChannelTestResult(true, enrichModelsWithCatalog(models), null)
}

internal fun buildProtocolAuthHeaders(
    protocol: ChannelProtocol,
    apiKey: String?,
    extraHeaders: Map<String, String> = emptyMap(),
): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    out["Accept"] = "application/json"
    out.putAll(sanitizeExtraHeaders(extraHeaders))
    val key = apiKey?.trim().orEmpty()
    if (protocol == ChannelProtocol.ANTHROPIC) {
        out["anthropic-version"] = "2023-06-01"
        if (key.isNotEmpty()) out["x-api-key"] = key
    } else {
        if (key.isNotEmpty()) out["Authorization"] = "Bearer $key"
    }
    return out
}

internal fun testChannelConnection(
    baseUrl: String,
    apiKey: String?,
    protocol: ChannelProtocol = ChannelProtocol.OPENAI,
    extraHeaders: Map<String, String> = emptyMap(),
    connectionFactory: ((String) -> HttpURLConnection)? = null,
): ChannelTestResult {
    val normalized = normalizeBaseUrl(baseUrl).getOrElse { error ->
        return ChannelTestResult(false, emptyList(), error.message ?: "Base URL 格式非法")
    }
    val url = modelsUrlForProtocol(normalized, protocol)
    var connection: HttpURLConnection? = null
    return try {
        connection = if (connectionFactory != null) {
            connectionFactory(url)
        } else {
            URL(url).openConnection() as? HttpURLConnection
        } ?: return ChannelTestResult(false, emptyList(), "不支持的连接类型")
        connection.requestMethod = "GET"
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = false
        buildProtocolAuthHeaders(protocol, apiKey, extraHeaders).forEach { (k, v) ->
            connection.setRequestProperty(k, v)
        }
        val code = connection.responseCode
        if (code !in 200..299) {
            val suffix = if (protocol == ChannelProtocol.RESPONSES && code == 404) {
                "；Responses 协议端点可能不提供 /models 拉模型接口"
            } else ""
            ChannelTestResult(false, emptyList(), classifyHttpError(code) + suffix)
        } else {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            channelTestResultFromBody(body, protocol)
        }
    } catch (_: SocketTimeoutException) {
        ChannelTestResult(false, emptyList(), "连接超时（10 秒），请检查网络或 Base URL")
    } catch (_: Exception) {
        ChannelTestResult(false, emptyList(), "无法连接：请检查网络或 Base URL")
    } finally {
        connection?.disconnect()
    }
}

internal fun formatChannelTestTime(ms: Long?): String =
    if (ms == null) "尚未测试" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

internal fun isChannelTestSnapshotCurrent(
    currentChannels: List<ModelChannel>,
    channelId: String,
    testedBaseUrl: String,
    testedKey: String?,
    currentKey: String?,
    testedProtocol: ChannelProtocol? = null,
    currentProtocol: ChannelProtocol? = null,
    testedHeaders: Map<String, String>? = null,
    currentHeaders: Map<String, String>? = null,
): Boolean {
    val current = currentChannels.firstOrNull { it.id == channelId } ?: return false
    if (current.baseUrl != testedBaseUrl) return false
    if (testedKey != currentKey) return false
    if (testedProtocol != null && currentProtocol != null && testedProtocol != currentProtocol) return false
    if (testedHeaders != null && currentHeaders != null &&
        sanitizeExtraHeaders(testedHeaders) != sanitizeExtraHeaders(currentHeaders)
    ) return false
    return true
}

// ---- 缓存的模型列表（重启后保留默认模型解析与模型数展示） ------------------------



internal fun saveCachedModels(context: Context, channelId: String, models: List<ChannelModel>) {
    try {
        val arr = org.json.JSONArray()
        models.forEach { m ->
            val o = org.json.JSONObject().put("id", m.id)
            if (m.displayName != null) o.put("display_name", m.displayName)
            if (m.contextLength != null) o.put("context_length", m.contextLength)
            if (m.vision != null) o.put("vision", m.vision)
            if (m.reasoning != null) o.put("reasoning", m.reasoning)
            arr.put(o)
        }
        context.getSharedPreferences(ChannelKeyStore.MODEL_CACHE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(channelId, arr.toString()).apply()
    } catch (_: Exception) {
        // 缓存失败不影响主流程
    }
}

private fun loadCachedModels(context: Context, channels: List<ModelChannel>): Map<String, List<ChannelModel>> {
    val prefs = context.getSharedPreferences(ChannelKeyStore.MODEL_CACHE_PREFS, Context.MODE_PRIVATE)
    val out = mutableMapOf<String, List<ChannelModel>>()
    channels.forEach { ch ->
        val raw = prefs.getString(ch.id, null) ?: return@forEach
        val parsed = parseModelsJsonOrNull(raw)?.let(::enrichModelsWithCatalog)
        if (parsed != null) out[ch.id] = parsed
    }
    return out
}

// ---- UI：模型页（列表） --------------------------------------------------------

@Composable
private fun ChannelListHome(
    channels: List<ModelChannel>,
    modelsByChannel: Map<String, List<ChannelModel>>,
    mode: DefaultModelMode,
    resolvedSelection: DefaultModelSelection?,
    onModeChange: (DefaultModelMode) -> Unit,
    onSelectModel: (channelId: String, modelId: String) -> Unit,
    onOpenChannel: (ModelChannel) -> Unit,
    onAddChannel: () -> Unit,
) {
    val haptic = rememberMuseHaptics()
    var pickerOpen by remember { mutableStateOf(false) }
    val availableCount = channels.count { it.status == ChannelStatus.OK }

    PageHeader(title = "模型", subtitle = "${channels.size} 个渠道 · $availableCount 个可用", onBack = null)
    DefaultModelSection(
        mode = mode,
        selection = resolvedSelection,
        channels = channels,
        modelsByChannel = modelsByChannel,
        pickerOpen = pickerOpen,
        onTogglePicker = {
            haptic()
            pickerOpen = !pickerOpen
        },
        onModeChange = onModeChange,
        onSelectModel = onSelectModel,
    )
    ChannelGroupSection(
        title = "官方",
        channels = channels.filter { it.group == ChannelGroup.OFFICIAL },
        modelsByChannel = modelsByChannel,
        onOpen = { ch -> if (canOpenChannel(ch)) onOpenChannel(ch) },
    )
    ChannelGroupSection(
        title = "订阅",
        channels = channels.filter { it.group == ChannelGroup.SUBSCRIPTION },
        modelsByChannel = modelsByChannel,
        onOpen = { ch -> if (canOpenChannel(ch)) onOpenChannel(ch) },
    )
    ChannelGroupSection(
        title = "自定义",
        channels = channels.filter { it.group == ChannelGroup.CUSTOM },
        modelsByChannel = modelsByChannel,
        onOpen = onOpenChannel,
    )
    val palette = LocalMuseAppearance.current.palette
    MuseButton(
        onClick = {
            haptic()
            onAddChannel()
        },
        style = MuseButtonStyle.Filled,
        modifier = Modifier.fillMaxWidth().testTag("channel:add-custom"),
    ) {
        Text("+  添加渠道")
    }
    Text(
        text = "自定义渠道名称由你自填（例如参考图中的 WorkBuddy），不会预置。",
        fontSize = 12.sp,
        color = palette.subText,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun PageHeader(title: String, subtitle: String, onBack: (() -> Unit)?, trailing: (@Composable () -> Unit)? = null) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) {
            MuseCircleButton(
                iconRes = R.drawable.ic_arrow_back,
                description = "返回",
                onClick = {
                    haptic()
                    onBack()
                },
            )
        }
        Column(Modifier.weight(1f)) {
            Text(text = title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = palette.text)
            if (subtitle.isNotBlank()) {
                Text(text = subtitle, fontSize = 13.sp, color = palette.subText)
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun ChannelGroupTitle(text: String) {
    val palette = LocalMuseAppearance.current.palette
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.subText,
        modifier = Modifier.padding(start = 8.dp),
    )
}

@Composable
private fun ChannelGroupSection(
    title: String,
    channels: List<ModelChannel>,
    modelsByChannel: Map<String, List<ChannelModel>>,
    onOpen: (ModelChannel) -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle(title)
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                if (channels.isEmpty()) {
                    Text(
                        "暂无渠道，点击下方「添加渠道」自填名称创建",
                        fontSize = 13.sp,
                        color = palette.subText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                } else {
                    channels.forEachIndexed { index, channel ->
                        ChannelRow(
                            channel = channel,
                            modelCount = modelsByChannel[channel.id]?.size,
                            onClick = if (canOpenChannel(channel)) ({ onOpen(channel) }) else null,
                        )
                        if (index != channels.lastIndex) {
                            HorizontalDivider(
                                color = palette.subText.copy(alpha = 0.14f),
                                modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: ModelChannel,
    modelCount: Int?,
    onClick: (() -> Unit)?,
) {
    val palette = LocalMuseAppearance.current.palette
    val statusLabel = when (channel.status) {
        ChannelStatus.OK -> "可用"
        ChannelStatus.FAILED -> "不可用"
        ChannelStatus.UNTESTED -> "未测试"
        ChannelStatus.UNCONFIGURED -> "未接入"
    }
    val groupLabel = when (channel.group) {
        ChannelGroup.OFFICIAL -> "账号"
        ChannelGroup.SUBSCRIPTION -> "官方订阅"
        ChannelGroup.CUSTOM -> "${channel.protocol.label} 兼容"
    }
    val subtitle = buildString {
        append(groupLabel)
        if (modelCount != null) append(" · $modelCount 个模型")
        append(" · $statusLabel")
    }
    val dotColor = if (channel.status == ChannelStatus.OK) palette.ok else palette.subText
    val initial = channel.name.trim().take(1).uppercase(Locale.getDefault())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("channel:row-${channel.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.16f)),
        ) {
            Text(text = initial, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = channel.name, fontSize = 16.sp, color = if (onClick != null) palette.text else palette.subText)
            Text(text = subtitle, fontSize = 13.sp, color = palette.subText)
        }
        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
    }
}

@Composable
private fun DefaultModelSection(
    mode: DefaultModelMode,
    selection: DefaultModelSelection?,
    channels: List<ModelChannel>,
    modelsByChannel: Map<String, List<ChannelModel>>,
    pickerOpen: Boolean,
    onTogglePicker: () -> Unit,
    onModeChange: (DefaultModelMode) -> Unit,
    onSelectModel: (channelId: String, modelId: String) -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val selectedChannel = selection?.let { sel -> channels.firstOrNull { it.id == sel.channelId } }
    val selectedModel = selection?.let { sel ->
        modelsByChannel[sel.channelId]?.firstOrNull { it.id == sel.modelId }
    }
    val currentModelLabel = if (selectedModel == null) null else {
        val name = selectedModel.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: selectedModel.id
        selectedChannel?.let { "${it.name} · $name" } ?: name
    }
    val pickable = channels.mapNotNull { channel ->
        val models = modelsByChannel[channel.id].orEmpty()
        if (models.isEmpty()) null else channel to models
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle("新对话默认")
        MuseCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MuseSegmentedToggle(
                    options = listOf("沿用上次", "固定默认"),
                    selectedIndex = if (mode == DefaultModelMode.FIXED) 1 else 0,
                    onSelect = { index ->
                        val newMode = if (index == 1) DefaultModelMode.FIXED else DefaultModelMode.LAST_USED
                        if (newMode != mode) onModeChange(newMode)
                    },
                    modifier = Modifier.fillMaxWidth().testTag("channel:default-mode"),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable { onTogglePicker() }
                        .testTag("channel:default-model"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("当前默认模型", fontSize = 13.sp, color = palette.subText)
                        Text(
                            text = currentModelLabel ?: "未选择",
                            fontSize = 16.sp,
                            color = if (currentModelLabel != null) palette.text else palette.subText,
                        )
                    }
                    Text(text = if (pickerOpen) "收起" else "选择", fontSize = 13.sp, color = palette.accent)
                }
                if (pickerOpen) {
                    HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                    if (pickable.isEmpty()) {
                        Text(
                            text = "尚未获取到模型，请先在渠道详情页测试连接或获取模型",
                            fontSize = 13.sp,
                            color = palette.subText,
                            modifier = Modifier.testTag("channel:default-picker-empty"),
                        )
                    } else {
                        pickable.forEach { (channel, models) ->
                            Text(text = channel.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.subText)
                            models.forEachIndexed { index, model ->
                                ChannelModelRow(
                                    model = model,
                                    selected = selection?.channelId == channel.id && selection.modelId == model.id,
                                    onClick = { onSelectModel(channel.id, model.id) },
                                )
                                if (index != models.lastIndex) {
                                    HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---- UI：详情页 ---------------------------------------------------------------

@Composable
private fun ChannelDetailScreen(
    channel: ModelChannel,
    models: List<ChannelModel>,
    fetchError: String?,
    savedKeyPresent: Boolean,
    defaultSelection: DefaultModelSelection?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onTestResult: (result: ChannelTestResult, testedBaseUrl: String, testedKey: String?, testedProtocol: ChannelProtocol, testedHeaders: Map<String, String>) -> Unit,
    onSelectDefault: (ChannelModel) -> Unit,
    onDeleteChannel: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val host = channelHost(channel.baseUrl)
    val statusLabel = when (channel.status) {
        ChannelStatus.OK -> "可用"
        ChannelStatus.FAILED -> "不可用"
        ChannelStatus.UNTESTED -> "未测试"
        ChannelStatus.UNCONFIGURED -> "未接入"
    }
    val statusColor = if (channel.status == ChannelStatus.OK) palette.ok else palette.subText

    PageHeader(
        title = channel.name,
        subtitle = "渠道详情",
        onBack = onBack,
        trailing = {
            MuseButton(onClick = onEdit, style = MuseButtonStyle.Tonal, modifier = Modifier.testTag("channel:detail-edit")) {
                Text("编辑")
            }
        },
    )

    MuseCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                Text(text = "可用状态：$statusLabel${host?.let { " · $it" }.orEmpty()}", fontSize = 14.sp, color = palette.text)
            }
            Text(
                text = "模型数：${models.size} · 协议：${channel.protocol.label}",
                fontSize = 13.sp,
                color = palette.subText,
                modifier = Modifier.testTag("channel:detail-summary"),
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle("连接")
        MuseCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DetailValueRow(label = "Base URL", value = channel.baseUrl, testTag = "channel:detail-baseurl", onClick = onEdit)
                HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("API Key", fontSize = 15.sp, color = palette.text)
                        Text(
                            text = maskChannelKey(if (savedKeyPresent) "saved" else null),
                            fontSize = 12.sp,
                            color = palette.subText,
                            modifier = Modifier.testTag("channel:key-state"),
                        )
                    }
                    MuseButton(onClick = onEdit, style = MuseButtonStyle.Outline, modifier = Modifier.testTag("channel:edit-key")) {
                        Text(if (savedKeyPresent) "进入编辑 ›" else "去设置 ›")
                    }
                }
                HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                ChannelTestSection(
                    channel = channel,
                    onTestResult = onTestResult,
                )
                if (channel.status == ChannelStatus.OK && fetchError == null) {
                    Text(
                        text = "连接正常 · 列出 ${models.size} 个模型（${formatChannelTestTime(channel.lastTestedAtMs)}）",
                        fontSize = 13.sp,
                        color = palette.ok,
                        modifier = Modifier.testTag("channel:test-success"),
                    )
                }
                fetchError?.let {
                    Text(text = it, fontSize = 12.sp, color = palette.danger, modifier = Modifier.testTag("channel:detail-test-error"))
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle("模型 · ${models.size}")
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                when {
                    fetchError != null -> Text(
                        text = fetchError,
                        fontSize = 13.sp,
                        color = palette.danger,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp).testTag("channel:fetch-error"),
                    )
                    models.isEmpty() -> Text(
                        text = "尚未获取到模型，点击上方「测试连接」拉取模型列表",
                        fontSize = 13.sp,
                        color = palette.subText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp).testTag("channel:models-empty"),
                    )
                    else -> models.forEachIndexed { index, model ->
                        val selected = defaultSelection?.channelId == channel.id && defaultSelection.modelId == model.id
                        ChannelModelRow(model = model, selected = selected, onClick = { onSelectDefault(model) })
                        if (index != models.lastIndex) {
                            HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                        }
                    }
                }
            }
        }
    }

    MuseButton(
        onClick = onDeleteChannel,
        style = MuseButtonStyle.Danger,
        modifier = Modifier.fillMaxWidth().testTag("channel:delete"),
    ) {
        Text("删除渠道")
    }
}

@Composable
private fun DetailValueRow(label: String, value: String, testTag: String, onClick: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = palette.text)
            Text(value, fontSize = 12.sp, color = palette.subText)
        }
        Text("编辑 ›", fontSize = 13.sp, color = palette.accent)
    }
}

@Composable
private fun ChannelTestSection(
    channel: ModelChannel,
    onTestResult: (ChannelTestResult, String, String?, ChannelProtocol, Map<String, String>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var testing by remember(channel.id) { mutableStateOf(false) }
    var testJob by remember(channel.id) { mutableStateOf<Job?>(null) }
    var testGeneration by remember(channel.id) { mutableStateOf(0L) }
    val currentOnTestResult by rememberUpdatedState(onTestResult)

    DisposableEffect(channel.id, channel.baseUrl, channel.protocol, channel.extraHeaders) {
        onDispose {
            testJob?.cancel()
            testJob = null
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MuseButton(
            onClick = {
                if (testing) return@MuseButton
                val testedBaseUrl = channel.baseUrl
                val testedProtocol = channel.protocol
                val testedHeaders = channel.extraHeaders
                val generation = ++testGeneration
                testing = true
                testJob = scope.launch {
                    try {
                        val key = withContext(Dispatchers.IO) { ChannelKeyStore.loadKey(context, channel.id) }
                        ensureActive()
                        val result = withContext(Dispatchers.IO) {
                            testChannelConnection(testedBaseUrl, key, testedProtocol, testedHeaders)
                        }
                        ensureActive()
                        if (isActive && generation == testGeneration) {
                            currentOnTestResult(result, testedBaseUrl, key, testedProtocol, testedHeaders)
                        }
                    } finally {
                        if (generation == testGeneration) testing = false
                    }
                }
            },
            enabled = !testing,
            style = MuseButtonStyle.Tonal,
            modifier = Modifier.testTag("channel:test"),
        ) {
            Text(if (testing) "测试中…" else "测试连接")
        }
        Text(
            text = "上次测试：${formatChannelTestTime(channel.lastTestedAtMs)}",
            fontSize = 12.sp,
            color = LocalMuseAppearance.current.palette.subText,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun formatContextLength(contextLength: Int?): String? {
    if (contextLength == null || contextLength <= 0) return null
    return when {
        contextLength >= 1_000_000 -> "${contextLength / 1_000_000}M"
        contextLength >= 1_000 -> "${contextLength / 1_000}K"
        else -> "$contextLength"
    }
}

/** 标签文案纯函数：上下文/识图/思考只按已知值标注，未知明确写「未知」。 */
internal fun modelTagLabels(model: ChannelModel): List<String> {
    val ctx = formatContextLength(model.contextLength)?.let { "上下文 $it" } ?: "上下文 未知"
    val vision = when (model.vision) {
        true -> "识图"
        false -> "不识图"
        null -> "识图 未知"
    }
    val reasoning = when (model.reasoning) {
        true -> "思考"
        false -> "非思考"
        null -> "思考 未知"
    }
    return listOf(ctx, vision, reasoning)
}

@Composable
private fun ChannelModelRow(model: ChannelModel, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val title = model.displayName?.trim()?.takeIf { it.isNotEmpty() }
    val meta = buildList {
        if (title != null) add(model.id)
        addAll(modelTagLabels(model))
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable { onClick() }
            .testTag("channel:model-${model.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title ?: model.id, fontSize = 16.sp, color = palette.text)
            Text(text = meta, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = palette.subText)
        }
        if (selected) {
            Text(
                text = "默认",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                modifier = Modifier.padding(end = 16.dp),
            )
        }
    }
}

// ---- UI：编辑页与添加渠道页（同结构） ------------------------------------------

/**
 * 编辑页表单纯校验：名称非空、Base URL 合法；编辑时不允许与其它渠道同名/同 Base URL。
 * API Key 留空 => 不修改（除非用户显式点了清除）；返回可展示错误或保存后的规范化结果。
 */
internal data class ChannelFormValidation(
    val name: String,
    val baseUrl: String,
    val protocol: ChannelProtocol,
    val extraHeaders: Map<String, String>,
    val effectiveKeyToSave: String?,
    val clearKey: Boolean,
)

internal fun validateChannelForm(
    rawName: String,
    rawBaseUrl: String,
    protocol: ChannelProtocol,
    rawHeadersText: String,
    newKeyInput: String,
    clearKey: Boolean,
    existingChannelsExcludingSelf: List<ModelChannel>,
): Result<ChannelFormValidation> {
    val name = rawName.trim()
    if (name.isEmpty()) return Result.failure(IllegalArgumentException("请输入渠道名称"))
    if (existingChannelsExcludingSelf.any { it.name.trim().equals(name, ignoreCase = true) }) {
        return Result.failure(IllegalArgumentException("名称已存在，请换一个名称"))
    }
    val normalized = normalizeBaseUrl(rawBaseUrl).getOrElse { err ->
        return Result.failure(IllegalArgumentException(err.message ?: "Base URL 格式非法"))
    }
    val cleanHeaders = parseExtraHeadersText(rawHeadersText)
    val keyInput = newKeyInput.trim()
    return Result.success(
        ChannelFormValidation(
            name = name,
            baseUrl = normalized,
            protocol = protocol,
            extraHeaders = cleanHeaders,
            effectiveKeyToSave = keyInput.takeIf { it.isNotEmpty() },
            clearKey = clearKey && keyInput.isEmpty(),
        ),
    )
}

@Composable
private fun ChannelEditScreen(
    title: String,
    initialChannel: ModelChannel?,
    savedKeyPresent: Boolean,
    existingChannels: List<ModelChannel>,
    initialModelCount: Int = 0,
    onCancel: () -> Unit,
    onModelsFetched: (List<ChannelModel>) -> Unit = {},
    onSave: (
        name: String,
        protocol: ChannelProtocol,
        baseUrl: String,
        newKeyOrNull: String?,
        clearKey: Boolean,
        headers: Map<String, String>,
    ) -> Boolean,
) {
    val palette = LocalMuseAppearance.current.palette
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptic = rememberMuseHaptics()
    val scope = rememberCoroutineScope()

    var nameDraft by remember(initialChannel?.id) { mutableStateOf(initialChannel?.name.orEmpty()) }
    var protocolDraft by remember(initialChannel?.id) { mutableStateOf(initialChannel?.protocol ?: ChannelProtocol.OPENAI) }
    var baseUrlDraft by remember(initialChannel?.id) {
        mutableStateOf(initialChannel?.baseUrl ?: "https://")
    }
    // 只保存本次输入的新 key，绝不从存储回填明文到输入框。
    var keyInput by remember(initialChannel?.id) { mutableStateOf("") }
    var keyVisible by remember(initialChannel?.id) { mutableStateOf(false) }
    var clearKeyPending by remember(initialChannel?.id) { mutableStateOf(false) }

    var headersExpanded by remember(initialChannel?.id) { mutableStateOf(false) }
    var headersText by remember(initialChannel?.id) {
        mutableStateOf(formatExtraHeadersText(initialChannel?.extraHeaders.orEmpty()))
    }

    var error by remember(initialChannel?.id) { mutableStateOf<String?>(null) }
    var fetching by remember(initialChannel?.id) { mutableStateOf(false) }
    var fetchMessage by remember(initialChannel?.id) { mutableStateOf<String?>(null) }
    var fetchedCount by remember(initialChannel?.id) { mutableStateOf<Int?>(null) }

    val effectiveSavedKeyPresent = savedKeyPresent && !clearKeyPending
    val displayedModelCount = fetchedCount ?: initialModelCount

    PageHeader(title = title, subtitle = "配置兼容协议、连接参数与自定义请求头", onBack = onCancel)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle("基本信息")
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MuseInput(
                    value = nameDraft,
                    onValueChange = { nameDraft = it; error = null },
                    label = "名称（自填，例如 WorkBuddy）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("channel:edit-name"),
                )
                Text("兼容协议", fontSize = 14.sp, color = palette.text)
                MuseSegmentedToggle(
                    options = ChannelProtocol.entries.map { it.label },
                    selectedIndex = ChannelProtocol.entries.indexOf(protocolDraft),
                    onSelect = { idx ->
                        protocolDraft = ChannelProtocol.entries[idx]
                        fetchMessage = null
                        fetchedCount = null
                    },
                    modifier = Modifier.fillMaxWidth().testTag("channel:edit-protocol"),
                )
                Text(
                    text = when (protocolDraft) {
                        ChannelProtocol.OPENAI -> "OpenAI：{Base}/models · Authorization: Bearer"
                        ChannelProtocol.ANTHROPIC -> "Anthropic：{Base}/v1/models · x-api-key + anthropic-version"
                        ChannelProtocol.RESPONSES -> "Responses：OpenAI Responses 兼容；若端点不提供 /models 会明确报错"
                    },
                    fontSize = 11.sp,
                    color = palette.subText,
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelGroupTitle("连接")
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MuseInput(
                    value = baseUrlDraft,
                    onValueChange = { baseUrlDraft = it; error = null },
                    label = "Base URL",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("channel:edit-baseurl"),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("API Key", fontSize = 14.sp, color = palette.text)
                            Text(
                                text = if (effectiveSavedKeyPresent) "已保存（留空则不修改，不回显明文）" else "未保存（粘贴或输入新 Key）",
                                fontSize = 12.sp,
                                color = palette.subText,
                            )
                        }
                        if (effectiveSavedKeyPresent) {
                            MuseButton(
                                onClick = { clearKeyPending = true; keyInput = "" },
                                style = MuseButtonStyle.Danger,
                                modifier = Modifier.testTag("channel:edit-clear-key"),
                            ) { Text("清除") }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.weight(1f)) {
                            MuseInput(
                                value = keyInput,
                                onValueChange = {
                                    keyInput = it
                                    clearKeyPending = false
                                    error = null
                                },
                                label = if (effectiveSavedKeyPresent) "留空则不修改 API Key" else "API Key",
                                singleLine = true,
                                visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("channel:edit-key-input"),
                            )
                        }
                        MuseButton(
                            onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty()
                                if (pasted.isNotBlank()) keyInput = pasted.trim()
                            },
                            style = MuseButtonStyle.Outline,
                            modifier = Modifier.testTag("channel:edit-key-paste"),
                        ) { Text("粘贴") }
                        MuseButton(
                            onClick = { keyVisible = !keyVisible },
                            style = MuseButtonStyle.Outline,
                            modifier = Modifier.testTag("channel:edit-key-eye"),
                        ) { Text(if (keyVisible) "隐藏" else "眼睛") }
                    }
                    if (keyInput.isNotEmpty() || keyVisible) {
                        Text(
                            text = "眼睛与粘贴仅作用于本次输入的文本，不会读取已保存的 Key。",
                            fontSize = 11.sp,
                            color = palette.subText,
                        )
                    }
                }

                HorizontalDivider(color = palette.subText.copy(alpha = 0.14f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { headersExpanded = !headersExpanded }
                        .testTag("channel:edit-headers-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("请求头（可选）", fontSize = 14.sp, color = palette.text)
                        Text(
                            text = if (parseExtraHeadersText(headersText).isEmpty()) "未配置自定义请求头" else "已配置 ${parseExtraHeadersText(headersText).size} 项 · 保留头不会被覆盖",
                            fontSize = 12.sp,
                            color = palette.subText,
                        )
                    }
                    Text(if (headersExpanded) "收起 ∧" else "展开 ›", fontSize = 13.sp, color = palette.accent)
                }
                if (headersExpanded) {
                    MuseInput(
                        value = headersText,
                        onValueChange = { headersText = it; error = null },
                        label = "每行一条：Header-Name: value（不支持 Authorization / x-api-key 等保留头）",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth().testTag("channel:edit-headers"),
                    )
                    if (rawHasProtectedHeaders(headersText)) {
                        Text(
                            text = "提示：Authorization、x-api-key、anthropic-version 等保留头将被忽略，不会覆盖鉴权配置。",
                            fontSize = 11.sp,
                            color = palette.danger,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("模型数：$displayedModelCount", fontSize = 13.sp, color = palette.subText, modifier = Modifier.weight(1f))
                    MuseButton(
                        onClick = {
                            if (fetching) return@MuseButton
                            val validation = validateChannelForm(
                                rawName = nameDraft.ifBlank { "临时测试" },
                                rawBaseUrl = baseUrlDraft,
                                protocol = protocolDraft,
                                rawHeadersText = headersText,
                                newKeyInput = keyInput,
                                clearKey = clearKeyPending,
                                existingChannelsExcludingSelf = if (initialChannel != null) existingChannels else emptyList(),
                            )
                            val form = validation.getOrElse {
                                error = it.message ?: "请先检查名称与 Base URL"
                                return@MuseButton
                            }
                            error = null
                            fetching = true
                            scope.launch {
                                try {
                                    val key = form.effectiveKeyToSave ?: if (initialChannel != null && !form.clearKey) {
                                        withContext(Dispatchers.IO) { ChannelKeyStore.loadKey(context, initialChannel.id) }
                                    } else null
                                    val result = withContext(Dispatchers.IO) {
                                        testChannelConnection(form.baseUrl, key, form.protocol, form.extraHeaders)
                                    }
                                    if (result.ok) {
                                        fetchedCount = result.models.size
                                        fetchMessage = "连接正常 · 列出 ${result.models.size} 个模型"
                                        onModelsFetched(result.models)
                                        if (initialChannel != null) {
                                            saveCachedModels(context, initialChannel.id, result.models)
                                        }
                                    } else {
                                        fetchMessage = result.errorText ?: "获取模型失败"
                                    }
                                } finally {
                                    fetching = false
                                }
                            }
                        },
                        enabled = !fetching,
                        style = MuseButtonStyle.Tonal,
                        modifier = Modifier.testTag("channel:edit-fetch-models"),
                    ) { Text(if (fetching) "获取中…" else "获取模型") }
                }
                fetchMessage?.let {
                    val isSuccess = it.startsWith("连接正常")
                    Text(text = it, fontSize = 13.sp, color = if (isSuccess) palette.ok else palette.danger, modifier = Modifier.testTag("channel:edit-fetch-result"))
                }

                error?.let {
                    Text(text = it, fontSize = 13.sp, color = palette.danger, modifier = Modifier.testTag("channel:edit-error"))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MuseButton(
                        onClick = { haptic(); onCancel() },
                        style = MuseButtonStyle.Outline,
                        modifier = Modifier.weight(1f).testTag("channel:edit-cancel"),
                    ) { Text("取消") }
                    MuseButton(
                        onClick = {
                            haptic()
                            val validation = validateChannelForm(
                                rawName = nameDraft,
                                rawBaseUrl = baseUrlDraft,
                                protocol = protocolDraft,
                                rawHeadersText = headersText,
                                newKeyInput = keyInput,
                                clearKey = clearKeyPending,
                                existingChannelsExcludingSelf = existingChannels,
                            )
                            val form = validation.getOrElse {
                                error = it.message ?: "校验失败，请检查输入"
                                return@MuseButton
                            }
                            val ok = onSave(
                                form.name,
                                form.protocol,
                                form.baseUrl,
                                form.effectiveKeyToSave,
                                form.clearKey,
                                form.extraHeaders,
                            )
                            if (!ok) error = "保存失败，请稍后重试" else error = null
                        },
                        style = MuseButtonStyle.Filled,
                        modifier = Modifier.weight(1f).testTag("channel:edit-save"),
                    ) { Text("保存") }
                }
            }
        }
    }
}

private fun rawHasProtectedHeaders(raw: String): Boolean {
    if (raw.isBlank()) return false
    return raw.lineSequence().any { line ->
        val idx = line.indexOf(':')
        idx > 0 && isProtectedHeaderName(line.substring(0, idx))
    }
}

