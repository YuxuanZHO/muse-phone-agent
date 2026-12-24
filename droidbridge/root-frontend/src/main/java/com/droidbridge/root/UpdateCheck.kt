package com.droidbridge.root

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * v7.1.6 第 6 项：GitHub Releases 更新检查（可选、绝不强制）。
 *
 * 硬规矩（全部在纯逻辑里钉死，[V716UpdateCheckTest] 单测覆盖）：
 * · 更新检查默认开启但可随时关闭；关闭后启动不再自动查，手动检查仍可用；
 * · 任何版本都不会停用旧版功能；不静默安装、不静默刷机、不静默重启；
 * · 可跳过此版本（记录 versionName/versionCode，之后自动+手动都不再提示该版本）；
 * · 可稍后提醒（24h 内自动不再提示，到点恢复）；同一版本自动不重复弹窗；
 * · 自动检查 24h 节流，失败/404（仓库尚未公开）一律静默，不崩不打扰；
 * · 有新版展示版本号+版本说明；单包优先（模块 zip 内置 frontend.apk+manifest.json，只下单包 zip），
 *   旧成对包（独立 APK + 模块 zip）走兼容路径并明确标注；显示进度、失败可重试；
 * · 附件不齐/歧义/缺校验值明确提示不完整，拒绝下载、不强行刷；
 * · SHA256 校验优先 checksums asset 与 asset digest（两者并存必须一致）；校验失败不写 meta、不进刷入；
 * · 成对兼容路径保留同签名校验（APK 归档签名证书 SHA256 == 当前 App 签名证书 SHA256）；
 * · 成对兼容路径 APK 只走系统安装确认（ACTION_VIEW + FileProvider，用户自己点安装）；
 * · 模块 zip 只校验+给路径+引导到 Root 管理器手动刷入；重启需用户二次确认；
 * · 旧版本包保留在 filesDir/updates/<version>/ 供回滚，绝不删除旧包。
 *
 * 唯一对外连接：api.github.com / github.com / *.githubusercontent.com（HTTPS，免 token，
 * 不带任何凭据、不上报任何设备/用户标识）。本文件不碰任何锁定文件。
 */

// ---------------------------------------------------------------------------
// 常量 / 版本比较
// ---------------------------------------------------------------------------

const val UPDATE_GITHUB_OWNER = "YuxuanZHO"
const val UPDATE_GITHUB_REPO = "muse-phone-agent"
const val UPDATE_AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
const val UPDATE_REMIND_LATER_MS = 24L * 60 * 60 * 1000
const val UPDATE_MAX_METADATA_BYTES = 1024L * 1024
const val UPDATE_MAX_ARTIFACT_BYTES = 512L * 1024 * 1024
const val UPDATE_USER_AGENT = "MusePhoneAgent-UpdateCheck"
private const val UPDATE_PREFS = "update_check"
private const val UPDATE_META_FILE = "meta.json"
private const val UPDATE_PENDING_KEY = "pending_release_json"

private val UPDATE_VERSION_REGEX = Regex("""(?:^|[^0-9])(\d+)\.(\d+)\.(\d+)(?:[^0-9]|$)""")
private val UPDATE_HEX64 = Regex("""[0-9a-fA-F]{64}""")

data class UpdateVersion(val major: Int, val minor: Int, val patch: Int, val normalized: String) {
    val code: Long get() = major * 1_000_000L + minor * 100_000L + patch * 1_000L
}

/** 从 tag/name 中提取语义化版本；支持 `v7.1.6`、`MusePhoneAgent-v7.1.6` 等前缀。 */
fun parseUpdateVersion(raw: String?): UpdateVersion? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val match = UPDATE_VERSION_REGEX.find(text) ?: return null
    val major = match.groupValues[1].toIntOrNull() ?: return null
    val minor = match.groupValues[2].toIntOrNull() ?: return null
    val patch = match.groupValues[3].toIntOrNull() ?: return null
    return UpdateVersion(major, minor, patch, "$major.$minor.$patch")
}

/** 产品版本号公式（与 build.gradle.kts / rust daemon 一致）：major*1e6+minor*1e5+patch*1e3。 */
fun updateVersionCodeForName(name: String?): Long? = parseUpdateVersion(name)?.code

enum class UpdateComparison { NEWER, UP_TO_DATE, OLDER, INVALID }

/**
 * 与当前 versionName/versionCode 比较。
 * 双方都有有效 versionCode 时以 code 为准（不同即定论）；相等或缺失时退回版本名比较。
 */
fun compareUpdateVersions(
    currentName: String?,
    currentCode: Long?,
    remoteName: String?,
    remoteCode: Long?,
): UpdateComparison {
    val curV = parseUpdateVersion(currentName)
    val remV = parseUpdateVersion(remoteName)
    val curCode = currentCode?.takeIf { it > 0L } ?: curV?.code
    val remCode = remoteCode?.takeIf { it > 0L } ?: remV?.code
    if (curV == null && curCode == null) return UpdateComparison.INVALID
    if (remV == null && remCode == null) return UpdateComparison.INVALID
    if (curCode != null && remCode != null) {
        if (remCode > curCode) return UpdateComparison.NEWER
        if (remCode < curCode) return UpdateComparison.OLDER
    }
    if (curV != null && remV != null) {
        val cmp = compareValuesBy(remV, curV, { it.major }, { it.minor }, { it.patch })
        return when {
            cmp > 0 -> UpdateComparison.NEWER
            cmp < 0 -> UpdateComparison.OLDER
            else -> UpdateComparison.UP_TO_DATE
        }
    }
    return if (remCode != null && curCode == null) UpdateComparison.NEWER else UpdateComparison.UP_TO_DATE
}

/** 版本名归一化：去空白、去前导 v/V。 */
fun normalizeUpdateVersionName(raw: String?): String =
    raw?.trim().orEmpty().removePrefix("v").removePrefix("V")

// ---------------------------------------------------------------------------
// Release 模型 / JSON 解析
// ---------------------------------------------------------------------------

data class ReleaseAsset(
    val name: String,
    val size: Long,
    val downloadUrl: String,
    val digest: String?,
)

data class ReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val publishedAt: String,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
)

/**
 * 单包（模块 zip 内置 frontend.apk + manifest.json）或旧成对包（独立 APK + 模块 zip）。
 * · [apk] == null → 单包：只需一个模块 zip 附件即判完整；
 * · [apk] != null → 旧成对包：走兼容路径，界面明确标注。
 */
data class AssetPair(
    val moduleZip: ReleaseAsset,
    val apk: ReleaseAsset? = null,
) {
    val legacyPair: Boolean get() = apk != null
}

data class ChecksumAsset(val name: String, val size: Long, val downloadUrl: String)

fun updateLatestReleaseUrl(
    owner: String = UPDATE_GITHUB_OWNER,
    repo: String = UPDATE_GITHUB_REPO,
): String = "https://api.github.com/repos/$owner/$repo/releases/latest"

/** 解析 GitHub `releases/latest` JSON；404/未公开/缺字段都返回 failure，不抛异常给调用方。 */
fun parseLatestReleaseJson(json: String): Result<ReleaseInfo> = runCatching {
    val root = JSONObject(json)
    if (!root.has("tag_name") && root.has("message")) {
        throw IllegalArgumentException("github message: ${root.optString("message")}")
    }
    val tagName = root.optString("tag_name").trim()
    if (tagName.isEmpty()) throw IllegalArgumentException("missing tag_name")
    val assetsJson = root.optJSONArray("assets") ?: JSONArray()
    val assets = mutableListOf<ReleaseAsset>()
    for (i in 0 until assetsJson.length()) {
        val o = assetsJson.optJSONObject(i) ?: continue
        val name = o.optString("name").trim()
        val url = o.optString("browser_download_url").trim()
        if (name.isEmpty() || url.isEmpty()) continue
        assets += ReleaseAsset(
            name = name,
            size = o.optLong("size"),
            downloadUrl = url,
            digest = o.optString("digest").takeIf { it.isNotBlank() && !o.isNull("digest") },
        )
    }
    val name = root.optString("name").ifBlank { tagName }
    ReleaseInfo(
        tagName = tagName,
        name = name,
        body = root.optString("body").orEmpty(),
        htmlUrl = root.optString("html_url").orEmpty(),
        publishedAt = root.optString("published_at").orEmpty(),
        prerelease = root.optBoolean("prerelease", false),
        assets = assets,
    )
}

/** 存 pending release 用（仅本地 prefs，不上传）。 */
fun releaseToJsonString(release: ReleaseInfo): String = JSONObject()
    .put("tag_name", release.tagName)
    .put("name", release.name)
    .put("body", release.body)
    .put("html_url", release.htmlUrl)
    .put("published_at", release.publishedAt)
    .put("prerelease", release.prerelease)
    .put("assets", JSONArray().apply {
        release.assets.forEach { a ->
            put(JSONObject()
                .put("name", a.name)
                .put("size", a.size)
                .put("browser_download_url", a.downloadUrl)
                .put("digest", a.digest ?: JSONObject.NULL))
        }
    })
    .toString()

fun releaseVersionName(release: ReleaseInfo): String? =
    parseUpdateVersion(release.tagName)?.normalized
        ?: parseUpdateVersion(release.name)?.normalized

fun releaseVersionCode(release: ReleaseInfo): Long? =
    releaseVersionName(release)?.let(::updateVersionCodeForName)

/** 模块 zip 资产判定：以 .zip 结尾且名字含 module/magisk。 */
private fun isModuleZipAsset(asset: ReleaseAsset): Boolean {
    val n = asset.name.lowercase()
    return n.endsWith(".zip") && (n.contains("module") || n.contains("magisk"))
}

/**
 * 单包优先 + 成对兼容：
 * · 恰好一个模块 zip → 单包（内置 frontend.apk + manifest.json），不再要求独立 APK；
 * · 多个模块 zip 无法消歧 → 无（宁可拒绝也不猜）；
 * · 模块 zip + 恰好一个 APK → 旧成对包兼容路径；
 * · 只有 APK 没有模块 zip → 无（附件不齐，提示不完整不强行刷）。
 */
fun selectPairAssets(assets: List<ReleaseAsset>): AssetPair? =
    (selectUpdateAssets(assets) as? UpdateAssetSelection.Complete)?.pair

/**
 * 附件选择结果（带明确原因，供界面提示「附件不齐，不强行刷」）。
 * 单包（moduleZip + apk == null）即完整；成对包（apk != null）为旧版兼容。
 */
sealed class UpdateAssetSelection {
    abstract val missingReason: String?

    data class Complete(val pair: AssetPair) : UpdateAssetSelection() {
        override val missingReason: String? get() = null
    }

    data class Incomplete(val reason: String, override val missingReason: String = reason) : UpdateAssetSelection()

    data object Ambiguous : UpdateAssetSelection() {
        override val missingReason: String = "release 里有多个同名候选附件，无法确定要下载哪一个"
    }

    companion object {
        fun of(assets: List<ReleaseAsset>): UpdateAssetSelection {
            val zips = assets.filter(::isModuleZipAsset)
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
            if (zips.isEmpty()) {
                return Incomplete(
                    if (apks.isEmpty()) "release 没有模块 zip 附件（单包需要模块 zip 内置 frontend.apk + manifest.json）"
                    else "release 只有独立 APK，没有模块 zip 附件",
                )
            }
            if (zips.size > 1 && pickSingle(zips) == null) return Ambiguous
            val zip = pickSingle(zips) ?: return Ambiguous
            if (apks.isNotEmpty() && pickSingle(apks) == null) return Ambiguous
            val apk = pickSingle(apks)
            return Complete(AssetPair(moduleZip = zip, apk = apk))
        }
    }
}

/** 便捷入口：选择附件并带原因。 */
fun selectUpdateAssets(assets: List<ReleaseAsset>): UpdateAssetSelection = UpdateAssetSelection.of(assets)

private fun pickSingle(candidates: List<ReleaseAsset>): ReleaseAsset? {
    if (candidates.isEmpty()) return null
    if (candidates.size == 1) return candidates.first()
    val preferred = candidates.filter {
        val n = it.name.lowercase()
        n.contains("muse") || n.contains("muse-phone-agent") || n.contains("muse_phone_agent")
    }
    if (preferred.size == 1) return preferred.first()
    // 同版本号命名（如 MusePhoneAgent-v7.1.6.apk / MusePhoneAgent-v7.1.6-module.zip）优先
    val versioned = candidates.filter { parseUpdateVersion(it.name) != null }
    return if (versioned.size == 1) versioned.first() else null
}

/** 找 checksums/sha256sums 文本资产（可无，asset digest 也可单独工作）。 */
fun findChecksumAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
    val candidates = assets.filter { a ->
        val n = a.name.lowercase()
        n.endsWith(".txt") || n.endsWith(".sha256") || n.endsWith(".sha256sum") ||
            n.contains("checksum") || n.contains("sha256sum")
    }
    return candidates.firstOrNull { a ->
        val n = a.name.lowercase()
        n.contains("checksum") || n.contains("sha256sum") || n == "sha256.txt"
    } ?: candidates.firstOrNull()
}

// ---------------------------------------------------------------------------
// SHA256 / checksum 解析
// ---------------------------------------------------------------------------

fun updateSha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * 解析 checksums 文本。支持：
 * · `<64hex>  filename` / `<64hex> *filename`（sha256sum 格式）
 * · `SHA256 (filename) = <64hex>`（openssl/BSD 风格）
 * · `{"filename":"<64hex>"}`（JSON 映射）
 * 忽略空行/注释/非法行；文件名取 basename 精确匹配（同时保留原名键）。
 */
fun parseChecksums(text: String?): Map<String, String> {
    if (text.isNullOrBlank()) return emptyMap()
    val result = linkedMapOf<String, String>()
    val trimmed = text.trim()
    if (trimmed.startsWith("{")) {
        runCatching {
            val o = JSONObject(trimmed)
            o.keys().forEach { key ->
                val value = o.optString(key).trim()
                if (UPDATE_HEX64.matches(value)) result[key] = value.lowercase()
            }
        }
        if (result.isNotEmpty()) return result
    }
    val bsd = Regex("""^SHA256\s*\((.+)\)\s*=\s*([0-9a-fA-F]{64})$""")
    val sum = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")
    text.lines().forEach { raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return@forEach
        bsd.matchEntire(line)?.let { m ->
            result[m.groupValues[1].trim()] = m.groupValues[2].lowercase()
            return@forEach
        }
        sum.matchEntire(line)?.let { m ->
            val name = m.groupValues[2].trim().removePrefix("./")
            if (name.isNotEmpty()) result[name] = m.groupValues[1].lowercase()
        }
    }
    return result
}

private fun digestSha256(digest: String?): String? {
    val d = digest?.trim().orEmpty()
    if (d.isEmpty()) return null
    val value = when {
        d.startsWith("sha256:", ignoreCase = true) -> d.substringAfter(':')
        d.startsWith("SHA256:", ignoreCase = true) -> d.substringAfter(':')
        else -> d
    }.trim()
    return value.lowercase().takeIf { UPDATE_HEX64.matches(it) }
}

/**
 * 取某资产的可信 SHA256：
 * · asset digest 与 checksums 文本同时存在时必须一致，不一致返回 null（拒绝）；
 * · 只有其一时用其一；都没有返回 null（缺校验值同样拒绝下载）。
 */
fun resolveAssetSha256(asset: ReleaseAsset, checksumsText: String?): String? {
    val fromDigest = digestSha256(asset.digest)
    if (asset.digest?.isNotBlank() == true && fromDigest == null) return null // digest 字段存在但格式非法
    val map = parseChecksums(checksumsText)
    val fromChecksums = map[asset.name]?.lowercase() ?: map[File(asset.name).name]?.lowercase()
    return when {
        fromDigest != null && fromChecksums != null ->
            if (fromDigest == fromChecksums) fromDigest else null
        fromDigest != null -> fromDigest
        fromChecksums != null -> fromChecksums
        else -> null
    }
}

data class PreparedReleasePair(
    val pair: AssetPair,
    val apkSha256: String?,
    val moduleSha256: String,
)

/**
 * 准备下载：单包优先 + 成对兼容。
 * · 单包：只需一个模块 zip 且 SHA256 可解析（digest 或 checksums）即完整；
 * · 旧成对包：模块 zip + 独立 APK 都需有 SHA256，走兼容路径；
 * · 附件不齐/歧义/缺校验值 → failure（界面明确提示，不强行刷）。
 */
fun prepareReleasePair(release: ReleaseInfo, checksumsText: String?): Result<PreparedReleasePair> = runCatching {
    val selection = UpdateAssetSelection.of(release.assets)
    if (selection is UpdateAssetSelection.Incomplete) throw IllegalStateException(selection.reason)
    if (selection is UpdateAssetSelection.Ambiguous) throw IllegalStateException(selection.missingReason)
    val pair = (selection as UpdateAssetSelection.Complete).pair
    val moduleSha = resolveAssetSha256(pair.moduleZip, checksumsText)
        ?: throw IllegalStateException("missing or conflicting SHA256 for module zip")
    val apk = pair.apk
    val apkSha = if (apk != null) {
        resolveAssetSha256(apk, checksumsText)
            ?: throw IllegalStateException("missing or conflicting SHA256 for APK")
    } else null
    PreparedReleasePair(pair, apkSha, moduleSha)
}

// ---------------------------------------------------------------------------
// 偏好：自动检查开关 / 节流 / 跳过 / 稍后提醒 / 已提示
// ---------------------------------------------------------------------------

data class UpdatePrefsState(
    val autoCheckEnabled: Boolean = true,
    val lastAutoCheckMs: Long = 0L,
    val skippedVersion: String? = null,
    val skippedVersionCode: Long = 0L,
    val remindAfterMs: Long = 0L,
    val lastPromptedVersion: String? = null,
    val lastPromptedVersionCode: Long = 0L,
)

fun loadUpdatePrefs(context: Context): UpdatePrefsState {
    val p = context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
    return UpdatePrefsState(
        autoCheckEnabled = p.getBoolean("auto_check_enabled", true),
        lastAutoCheckMs = p.getLong("last_auto_check_ms", 0L),
        skippedVersion = p.getString("skipped_version", null),
        skippedVersionCode = p.getLong("skipped_version_code", 0L),
        remindAfterMs = p.getLong("remind_after_ms", 0L),
        lastPromptedVersion = p.getString("last_prompted_version", null),
        lastPromptedVersionCode = p.getLong("last_prompted_version_code", 0L),
    )
}

fun updatePrefsFile(context: Context): File = File(context.filesDir, "update-prefs-snapshot.json")

fun setUpdateAutoCheckEnabled(context: Context, enabled: Boolean) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("auto_check_enabled", enabled).apply()
}

fun markAutoCheckAttempt(context: Context, nowMs: Long) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putLong("last_auto_check_ms", nowMs).apply()
}

fun markUpdateSkipped(context: Context, version: String, versionCode: Long) {
    val normalized = normalizeUpdateVersionName(version)
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putString("skipped_version", normalized)
        .putLong("skipped_version_code", versionCode)
        .apply()
    // 跳过当前版本后清掉残留的 pending 提示（该版本不再提示）。
    val pending = pendingRelease(context)
    if (pending != null && versionMatches(normalized, versionCode, pending)) {
        clearPendingRelease(context)
    }
}

fun markUpdateRemindLater(context: Context, nowMs: Long, delayMs: Long = UPDATE_REMIND_LATER_MS) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putLong("remind_after_ms", nowMs + delayMs).apply()
}

fun markUpdatePrompted(context: Context, version: String, versionCode: Long) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putString("last_prompted_version", normalizeUpdateVersionName(version))
        .putLong("last_prompted_version_code", versionCode)
        .apply()
}

fun clearPendingRelease(context: Context) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .remove(UPDATE_PENDING_KEY).apply()
}

fun storePendingRelease(context: Context, release: ReleaseInfo) {
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit()
        .putString(UPDATE_PENDING_KEY, releaseToJsonString(release)).apply()
}

fun pendingRelease(context: Context): ReleaseInfo? {
    val raw = context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
        .getString(UPDATE_PENDING_KEY, null) ?: return null
    return parseLatestReleaseJson(raw).getOrNull()
}

/** 当前版本是否被用户标记为「跳过此版本」（按归一化版本名或 versionCode 匹配）。 */
fun versionMatches(skippedVersion: String?, skippedCode: Long, release: ReleaseInfo): Boolean {
    val remoteName = releaseVersionName(release)
    val remoteCode = releaseVersionCode(release)
    if (!skippedVersion.isNullOrBlank() && remoteName != null &&
        normalizeUpdateVersionName(skippedVersion) == normalizeUpdateVersionName(remoteName)
    ) return true
    return skippedCode > 0L && remoteCode != null && skippedCode == remoteCode
}

fun isUpdateVersionSkipped(state: UpdatePrefsState, remoteVersion: String?, remoteCode: Long?): Boolean {
    val skippedName = state.skippedVersion
    if (!skippedName.isNullOrBlank() && remoteVersion != null &&
        normalizeUpdateVersionName(skippedName) == normalizeUpdateVersionName(remoteVersion)
    ) return true
    return state.skippedVersionCode > 0L && remoteCode != null && state.skippedVersionCode == remoteCode
}

/** 24h 节流：默认开、从未查过/距上次 >=24h（或系统时钟回拨）才自动查。 */
fun shouldAutoCheckUpdate(
    state: UpdatePrefsState,
    nowMs: Long,
    intervalMs: Long = UPDATE_AUTO_CHECK_INTERVAL_MS,
): Boolean {
    if (!state.autoCheckEnabled) return false
    if (state.lastAutoCheckMs <= 0L) return true
    if (nowMs < state.lastAutoCheckMs) return true // 时钟回拨：允许一次重新对齐
    return nowMs - state.lastAutoCheckMs >= intervalMs
}

fun shouldAutoCheckUpdate(context: Context, nowMs: Long, intervalMs: Long = UPDATE_AUTO_CHECK_INTERVAL_MS): Boolean =
    shouldAutoCheckUpdate(loadUpdatePrefs(context), nowMs, intervalMs)

enum class UpdatePrompt {
    SHOW,
    UP_TO_DATE,
    OLDER,
    INVALID,
    SKIPPED,
    SNOOZED,
    AUTO_DISABLED,
    ALREADY_PROMPTED,
}

/**
 * 提示决策：
 * · 先比较版本；非 NEWER 一律不提示；
 * · 跳过的版本（自动/手动）永不提示；
 * · 手动检查：只要版本更新且未跳过就展示（用户主动询问）；
 * · 自动检查：自动开关关/稍后提醒未到期/该版本已提示过 → 不提示；否则 SHOW（仅首次）。
 */
fun updatePromptDecision(
    state: UpdatePrefsState,
    currentName: String?,
    currentCode: Long?,
    remoteName: String?,
    remoteCode: Long?,
    nowMs: Long,
    automatic: Boolean,
): UpdatePrompt {
    val cmp = compareUpdateVersions(currentName, currentCode, remoteName, remoteCode)
    if (cmp == UpdateComparison.INVALID) return UpdatePrompt.INVALID
    if (cmp == UpdateComparison.UP_TO_DATE) return UpdatePrompt.UP_TO_DATE
    if (cmp == UpdateComparison.OLDER) return UpdatePrompt.OLDER
    if (isUpdateVersionSkipped(state, remoteName, remoteCode)) return UpdatePrompt.SKIPPED
    if (!automatic) return UpdatePrompt.SHOW
    if (!state.autoCheckEnabled) return UpdatePrompt.AUTO_DISABLED
    if (state.remindAfterMs > nowMs) return UpdatePrompt.SNOOZED
    val already = (state.lastPromptedVersionCode > 0L && remoteCode != null &&
        state.lastPromptedVersionCode == remoteCode) ||
        (!state.lastPromptedVersion.isNullOrBlank() && remoteName != null &&
            normalizeUpdateVersionName(state.lastPromptedVersion) == normalizeUpdateVersionName(remoteName))
    if (already) return UpdatePrompt.ALREADY_PROMPTED
    return UpdatePrompt.SHOW
}

/** 设置页/设置行是否应展示该更新（跳过/自动关闭/稍后提醒未到期时不提示；手动检查的展示由调用方决定）。 */
fun shouldShowUpdateNotice(
    state: UpdatePrefsState,
    release: ReleaseInfo,
    currentName: String?,
    currentCode: Long?,
    nowMs: Long,
    manual: Boolean,
): Boolean {
    val decision = updatePromptDecision(
        state, currentName, currentCode,
        releaseVersionName(release), releaseVersionCode(release),
        nowMs, automatic = !manual,
    )
    return decision == UpdatePrompt.SHOW
}

/** 自动发现新版本时是否该弹一次（调用方必须随后 markUpdatePrompted，确保同一版本不反复弹窗）。 */
fun shouldAutoPopupUpdate(
    state: UpdatePrefsState,
    release: ReleaseInfo,
    currentName: String?,
    currentCode: Long?,
    nowMs: Long,
): Boolean = updatePromptDecision(
    state, currentName, currentCode,
    releaseVersionName(release), releaseVersionCode(release),
    nowMs, automatic = true,
) == UpdatePrompt.SHOW

// ---------------------------------------------------------------------------
// HTTPS 传输（免 token、白名单主机、手动跟随重定向、大小上限）
// ---------------------------------------------------------------------------

interface UpdateTransport {
    fun getText(url: String, maxBytes: Long): String
    fun download(url: String, target: File, maxBytes: Long, onProgress: (done: Long, total: Long) -> Unit)
}

class UpdateHttpException(val status: Int, message: String = "HTTP $status") : IOException(message)

object HttpsUpdateTransport : UpdateTransport {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    fun allowedUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.host in ALLOWED_HOSTS &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    }.getOrDefault(false)

    private fun open(url: String, acceptGithubJson: Boolean): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            if (!allowedUrl(current)) throw IOException("update host is not allowed")
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", UPDATE_USER_AGENT)
                if (acceptGithubJson) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
            }
            when (val code = conn.responseCode) {
                HttpURLConnection.HTTP_OK -> return conn
                in 301..308 -> {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) throw IOException("redirect without Location")
                    current = URI(current).resolve(location).toString()
                }
                else -> {
                    conn.disconnect()
                    throw UpdateHttpException(code)
                }
            }
        }
        throw IOException("too many update redirects")
    }

    override fun getText(url: String, maxBytes: Long): String {
        val conn = open(url, acceptGithubJson = url.contains("api.github.com"))
        try {
            val declared = conn.contentLengthLong
            if (declared > maxBytes) throw IOException("update metadata exceeds bound")
            val out = ByteArrayOutputStream()
            var total = 0L
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("update metadata exceeds bound")
                    out.write(buf, 0, n)
                }
            }
            return out.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }

    override fun download(url: String, target: File, maxBytes: Long, onProgress: (Long, Long) -> Unit) {
        val conn = open(url, acceptGithubJson = false)
        try {
            val declared = conn.contentLengthLong
            if (declared > maxBytes) throw IOException("update artifact exceeds bound")
            var total = 0L
            target.parentFile?.mkdirs()
            target.outputStream().use { output ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw IOException("update artifact exceeds bound")
                        output.write(buf, 0, n)
                        onProgress(total, if (declared > 0) declared else 0L)
                    }
                    output.flush()
                }
                runCatching { output.fd.sync() }
            }
            onProgress(total, total)
        } finally {
            conn.disconnect()
        }
    }
}

// ---------------------------------------------------------------------------
// 检查更新（手动 / 启动节流自动）
// ---------------------------------------------------------------------------

fun fetchLatestRelease(
    transport: UpdateTransport = HttpsUpdateTransport,
    owner: String = UPDATE_GITHUB_OWNER,
    repo: String = UPDATE_GITHUB_REPO,
): Result<ReleaseInfo> = runCatching {
    val text = transport.getText(updateLatestReleaseUrl(owner, repo), UPDATE_MAX_METADATA_BYTES)
    parseLatestReleaseJson(text).getOrThrow()
}

/**
 * 手动检查：网络/404/解析失败都通过 Result.failure 交回 UI 给温和提示，不崩。
 * 成功后缓存 pending（供设置页/设置行静默展示）；是否提示由 UI 再走 updatePromptDecision(manual=true)。
 */
fun checkForUpdateNow(
    context: Context,
    transport: UpdateTransport = HttpsUpdateTransport,
    nowMs: Long = System.currentTimeMillis(),
    owner: String = UPDATE_GITHUB_OWNER,
    repo: String = UPDATE_GITHUB_REPO,
): Result<ReleaseInfo> {
    val result = fetchLatestRelease(transport, owner, repo)
    result.onSuccess { release -> storePendingRelease(context, release) }
    return result
}

data class UpdateAutoCheckResult(
    val ran: Boolean,
    val release: ReleaseInfo? = null,
    val prompt: UpdatePrompt? = null,
)

/**
 * 启动节流自动检查：24h 一次；关闭自动检查/未到时间/失败（含 404 未公开）全部静默。
 * 记录尝试时间后再发请求——失败不会在每次启动反复重试。
 */
fun maybeAutoCheckUpdate(
    context: Context,
    transport: UpdateTransport = HttpsUpdateTransport,
    nowMs: Long = System.currentTimeMillis(),
    currentName: String = BuildConfig.VERSION_NAME,
    currentCode: Long = BuildConfig.VERSION_CODE.toLong(),
    owner: String = UPDATE_GITHUB_OWNER,
    repo: String = UPDATE_GITHUB_REPO,
): UpdateAutoCheckResult {
    val state = loadUpdatePrefs(context)
    if (!shouldAutoCheckUpdate(state, nowMs)) return UpdateAutoCheckResult(ran = false)
    markAutoCheckAttempt(context, nowMs)
    val release = runCatching { fetchLatestRelease(transport, owner, repo).getOrThrow() }.getOrNull()
        ?: return UpdateAutoCheckResult(ran = true)
    val prompt = updatePromptDecision(
        loadUpdatePrefs(context), currentName, currentCode,
        releaseVersionName(release), releaseVersionCode(release), nowMs, automatic = true,
    )
    if (prompt == UpdatePrompt.SHOW) {
        storePendingRelease(context, release)
        // 不弹系统/应用弹窗；仅让设置页静默展示。这里不 markUpdatePrompted（无弹窗）。
        return UpdateAutoCheckResult(ran = true, release = release, prompt = prompt)
    }
    if (prompt == UpdatePrompt.UP_TO_DATE) clearPendingRelease(context)
    return UpdateAutoCheckResult(ran = true, release = release, prompt = prompt)
}

/** 拉取 checksums 文本（若 release 带该资产）；失败返回 null，由 asset digest 兜底。 */
fun fetchChecksumsIfAny(transport: UpdateTransport, release: ReleaseInfo): String? {
    val asset = findChecksumAsset(release.assets) ?: return null
    return runCatching { transport.getText(asset.downloadUrl, UPDATE_MAX_METADATA_BYTES) }.getOrNull()
}

// ---------------------------------------------------------------------------
// 成对下载 / 校验 / 保留旧包
// ---------------------------------------------------------------------------

data class DownloadedPair(
    val version: String,
    val moduleZipFile: File,
    val moduleSha256: String,
    val apkFile: File? = null,
    val apkSha256: String? = null,
) {
    val legacyPair: Boolean get() = apkFile != null
}

fun updateCacheDir(context: Context): File = File(context.filesDir, "updates").apply { mkdirs() }

fun updateVersionDir(context: Context, version: String): File =
    File(updateCacheDir(context), normalizeUpdateVersionName(version)).apply { mkdirs() }

fun updatePartFile(target: File): File = File(target.parentFile, ".${target.name}.part")

private fun fileMatchesSha(file: File, expectedSha: String, expectedSize: Long = -1L): Boolean {
    if (!file.isFile) return false
    if (expectedSize > 0L && file.length() != expectedSize) return false
    return runCatching { sha256File(file) == expectedSha.lowercase() }.getOrDefault(false)
}

private fun writeMeta(
    context: Context,
    dir: File,
    release: ReleaseInfo,
    pair: AssetPair,
    apkSha: String?,
    moduleSha: String,
    nowMs: Long,
) {
    val meta = JSONObject()
        .put("schema_version", 1)
        .put("version", releaseVersionName(release) ?: release.tagName)
        .put("version_code", releaseVersionCode(release) ?: 0L)
        .put("tag_name", release.tagName)
        .put("package_mode", if (pair.legacyPair) "legacy_pair" else "single_module")
        .put("apk_name", pair.apk?.name ?: "")
        .put("apk_sha256", apkSha ?: "")
        .put("module_name", pair.moduleZip.name)
        .put("module_sha256", moduleSha)
        .put("notes", release.body)
        .put("published_at", release.publishedAt)
        .put("downloaded_at_ms", nowMs)
    val tmp = File(dir, ".$UPDATE_META_FILE.tmp")
    tmp.writeText(meta.toString())
    val target = File(dir, UPDATE_META_FILE)
    runCatching {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }.getOrElse {
        target.delete()
        tmp.renameTo(target)
    }
}

/**
 * 下载并校验（单包优先 + 成对兼容）：
 * · 单包：只下单包模块 zip（内置 frontend.apk + manifest.json），不下载独立 APK；
 * · 旧成对包：模块 zip + 独立 APK 都下载（兼容路径）；
 * · 每个文件先校验已存在文件（重试/重复点击复用已校验通过的包，不重复下载）；
 * · 下载到 `.part`，流式校验大小 + SHA256，通过后原子改名；失败清理 `.part`；
 * · SHA256 校验失败绝不写 meta、绝不进入刷入引导；
 * · 已有旧版本目录完全不动（回滚包保留）；只在当前版本目录写 meta.json；
 * · 进度回调 (done,total) 为下载包聚合字节。
 */
fun downloadReleasePair(
    context: Context,
    release: ReleaseInfo,
    prepared: PreparedReleasePair,
    transport: UpdateTransport = HttpsUpdateTransport,
    nowMs: Long = System.currentTimeMillis(),
    onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
): Result<DownloadedPair> = runCatching {
    val version = releaseVersionName(release)
        ?: throw IllegalStateException("release has no version name")
    val dir = updateVersionDir(context, version)
    val moduleTarget = File(dir, prepared.pair.moduleZip.name)
    val moduleExpectedSize = prepared.pair.moduleZip.size
    val apkAsset = prepared.pair.apk
    val apkTarget = apkAsset?.let { File(dir, it.name) }
    val apkExpectedSize = apkAsset?.size ?: 0L
    val totalBytes = listOf(apkExpectedSize, moduleExpectedSize).filter { it > 0L }.sum()
    var completedBytes = 0L

    fun emitProgress(done: Long) {
        val total = if (totalBytes > 0L) totalBytes else done
        onProgress(done, total)
    }

    fun ensureAsset(asset: ReleaseAsset, target: File, expectedSha: String, expectedSize: Long) {
        if (fileMatchesSha(target, expectedSha, expectedSize)) {
            if (expectedSize > 0L) completedBytes += expectedSize
            emitProgress(completedBytes)
            return
        }
        val part = updatePartFile(target)
        part.delete()
        val baseDone = completedBytes
        try {
            transport.download(asset.downloadUrl, part, UPDATE_MAX_ARTIFACT_BYTES) { done, _ ->
                emitProgress(baseDone + done)
            }
            if (expectedSize > 0L && part.length() != expectedSize) {
                throw IOException("downloaded ${asset.name} size mismatch")
            }
            if (!fileMatchesSha(part, expectedSha)) {
                throw IOException("downloaded ${asset.name} SHA256 mismatch")
            }
            runCatching {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }.getOrElse {
                target.delete()
                if (!part.renameTo(target)) throw IOException("cannot move ${asset.name} into cache")
            }
            if (expectedSize > 0L) completedBytes = baseDone + expectedSize else completedBytes = baseDone + target.length()
            emitProgress(completedBytes)
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    // 单包优先：只下载模块 zip（内置 frontend.apk + manifest.json）；
    // 旧成对包兼容：先模块 zip 后独立 APK（均有 SHA256）。
    ensureAsset(prepared.pair.moduleZip, moduleTarget, prepared.moduleSha256, moduleExpectedSize)
    if (apkAsset != null && apkTarget != null && prepared.apkSha256 != null) {
        ensureAsset(apkAsset, apkTarget, prepared.apkSha256, apkExpectedSize)
    }
    writeMeta(context, dir, release, prepared.pair, prepared.apkSha256, prepared.moduleSha256, nowMs)
    DownloadedPair(
        version = version,
        moduleZipFile = moduleTarget,
        moduleSha256 = prepared.moduleSha256,
        apkFile = apkTarget?.takeIf { it.isFile },
        apkSha256 = prepared.apkSha256,
    )
}

data class DownloadedVersion(
    val version: String,
    val versionCode: Long,
    val dir: File,
    val apkFile: File?,
    val apkSha256: String?,
    val moduleZipFile: File?,
    val moduleSha256: String?,
    val notes: String,
    val downloadedAtMs: Long,
    val singleModule: Boolean = apkFile == null,
)

/**
 * 列出本地已下载版本（含旧版本，供回滚）；旧包绝不自动删除。
 * 单包（只有模块 zip，内置 APK）与旧成对包（APK + 模块 zip）都列出。
 */
fun listDownloadedVersions(context: Context): List<DownloadedVersion> {
    val root = updateCacheDir(context)
    val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
    return dirs.mapNotNull { dir ->
        val metaFile = File(dir, UPDATE_META_FILE)
        if (!metaFile.isFile) return@mapNotNull null
        val meta = runCatching { JSONObject(metaFile.readText()) }.getOrNull() ?: return@mapNotNull null
        val version = meta.optString("version").ifBlank { dir.name }
        val apkName = meta.optString("apk_name")
        val moduleName = meta.optString("module_name")
        val apkFile = File(dir, apkName).takeIf { apkName.isNotBlank() && it.isFile }
        val moduleFile = File(dir, moduleName).takeIf { moduleName.isNotBlank() && it.isFile }
        if (moduleFile == null) return@mapNotNull null
        DownloadedVersion(
            version = version,
            versionCode = meta.optLong("version_code", updateVersionCodeForName(version) ?: 0L),
            dir = dir,
            apkFile = apkFile,
            apkSha256 = meta.optString("apk_sha256").takeIf { it.isNotBlank() },
            moduleZipFile = moduleFile,
            moduleSha256 = meta.optString("module_sha256").takeIf { it.isNotBlank() },
            notes = meta.optString("notes").orEmpty(),
            downloadedAtMs = meta.optLong("downloaded_at_ms"),
            singleModule = apkFile == null,
        )
    }.sortedWith(compareByDescending<DownloadedVersion> { it.versionCode }.thenByDescending { it.downloadedAtMs })
}

/** 校验已下载文件完整性（界面安装前/回滚前调用）。 */
fun verifyDownloadedSha(file: File?, expectedSha: String?): Boolean {
    if (file == null || expectedSha.isNullOrBlank()) return false
    return fileMatchesSha(file, expectedSha)
}

// ---------------------------------------------------------------------------
// 签名 / APK 身份 / 系统安装确认 / 模块引导 / 重启确认
// ---------------------------------------------------------------------------

data class ApkIdentityVerdict(val ok: Boolean, val reason: String)

/** 纯函数：下载的 APK 必须是同一 App 包名、目标 versionCode、与当前安装同签名证书。 */
fun apkIdentityVerdict(
    archivePackage: String?,
    archiveVersionCode: Long,
    archiveSignerSha256: String?,
    expectedPackage: String,
    expectedVersionCode: Long,
    expectedSignerSha256: String?,
): ApkIdentityVerdict = when {
    archivePackage.isNullOrBlank() || archivePackage != expectedPackage ->
        ApkIdentityVerdict(false, "package_mismatch")
    expectedVersionCode > 0L && archiveVersionCode != expectedVersionCode ->
        ApkIdentityVerdict(false, "version_mismatch")
    expectedSignerSha256.isNullOrBlank() || archiveSignerSha256.isNullOrBlank() ->
        ApkIdentityVerdict(false, "signer_unavailable")
    !archiveSignerSha256.equals(expectedSignerSha256, ignoreCase = true) ->
        ApkIdentityVerdict(false, "signer_mismatch")
    else -> ApkIdentityVerdict(true, "ok")
}

private fun signerSha256(signingInfo: android.content.pm.SigningInfo?): String? {
    if (signingInfo == null) return null
    val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        signingInfo.apkContentsSigners
    } else {
        @Suppress("DEPRECATION")
        signingInfo.signingCertificateHistory
    } ?: return null
    val first = signers.firstOrNull() ?: return null
    return updateSha256Hex(first.toByteArray())
}

/** 当前已安装 App 的签名证书 SHA256（用于同签名校验）。 */
fun currentAppSignerSha256(context: Context): String? = runCatching {
    val info = context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.GET_SIGNING_CERTIFICATES,
    )
    signerSha256(info.signingInfo)
}.getOrNull()

private fun archiveSignerSha256(packageManager: PackageManager, apkFile: File): String? = runCatching {
    val info = packageManager.getPackageArchiveInfo(
        apkFile.absolutePath,
        PackageManager.GET_SIGNING_CERTIFICATES,
    ) ?: return@runCatching null
    signerSha256(info.signingInfo)
}.getOrNull()

/** 校验 APK 归档（包名/versionCode/签名证书）与当前 App 一致。 */
fun verifyApkIdentity(
    context: Context,
    apkFile: File,
    expectedVersionCode: Long,
    expectedSignerSha256: String? = currentAppSignerSha256(context),
): ApkIdentityVerdict {
    if (!apkFile.isFile) return ApkIdentityVerdict(false, "file_missing")
    val pm = context.packageManager
    val info = runCatching {
        pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
    }.getOrNull() ?: return ApkIdentityVerdict(false, "archive_unreadable")
    return apkIdentityVerdict(
        archivePackage = info.packageName,
        archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        },
        archiveSignerSha256 = archiveSignerSha256(pm, apkFile),
        expectedPackage = context.packageName,
        expectedVersionCode = expectedVersionCode,
        expectedSignerSha256 = expectedSignerSha256,
    )
}

fun canRequestPackageInstalls(context: Context): Boolean = runCatching {
    context.packageManager.canRequestPackageInstalls()
}.getOrDefault(false)

fun openInstallPermissionSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * 只调系统安装确认（不静默安装）：用户在系统界面点「安装」才会真正装。
 * 使用 app 私有 filesDir 的 FileProvider 授权读 URI。
 */
fun installApkWithSystemConfirm(context: Context, apkFile: File): Result<Unit> = runCatching {
    require(apkFile.isFile) { "apk file missing" }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apkFile)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

/** 模块 zip 刷入引导（本 App 绝不自动刷写模块，绝不静默重启）。 */
fun moduleInstallGuide(zipPath: String): List<String> = listOf(
    "打开 SukiSU / Magisk / KernelSU / APatch 管理器",
    "进入「模块」→「从本地安装」",
    "选择模块包：$zipPath",
    "安装完成后按管理器提示确认，再手动重启设备",
    "本 App 不会自动刷入模块，也不会未经你确认重启",
)

fun openRootModuleManager(context: Context): Boolean {
    val candidates = listOf(
        "com.topjohnwu.magisk",
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "me.bmax.apatch",
        "com.dergoogler.mmrl",
    )
    for (pkg in candidates) {
        val intent = runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        if (intent != null) {
            return runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
    }
    return false
}

fun copyTextToClipboard(context: Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

/**
 * 仅在用户二次确认后调用：通过 root 执行 `reboot`。不静默、不在下载/安装后自动调用。
 * 无 root/失败返回 false，由界面提示用户手动重启。
 */
fun rebootDeviceWithRoot(): Boolean = runCatching {
    val process = ProcessBuilder("su", "-c", "reboot").redirectErrorStream(true).start()
    process.waitFor() == 0
}.getOrDefault(false)

// ---------------------------------------------------------------------------
// 设置页「检查更新」页面（Compose 接入，非锁定文件）
// ---------------------------------------------------------------------------

private data class UpdateScreenState(
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val message: String? = null,
    val release: ReleaseInfo? = null,
    val prepared: PreparedReleasePair? = null,
    val preparedError: String? = null,
    val downloaded: DownloadedPair? = null,
    val downloadError: String? = null,
    val progressDone: Long = 0L,
    val progressTotal: Long = 0L,
    val autoCheck: Boolean = true,
    val skipped: Boolean = false,
    val snoozedUntil: Long = 0L,
    val history: List<DownloadedVersion> = emptyList(),
    val installMessage: String? = null,
    val confirmReboot: Boolean = false,
)

@Composable
internal fun UpdateSettingsSection(
    versionName: String,
    versionCode: Long,
) {
    val context = LocalContext.current
    val palette = LocalMuseAppearance.current.palette
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var state by remember { mutableStateOf(UpdateScreenState()) }

    fun refreshHistory() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { listDownloadedVersions(context) }
            state = state.copy(history = list)
        }
    }

    fun loadPendingIntoState() {
        scope.launch {
            val prefs = withContext(Dispatchers.IO) { loadUpdatePrefs(context) }
            state = state.copy(
                autoCheck = prefs.autoCheckEnabled,
                snoozedUntil = prefs.remindAfterMs,
                skipped = isUpdateVersionSkipped(
                    prefs,
                    pendingRelease(context)?.let(::releaseVersionName),
                    pendingRelease(context)?.let(::releaseVersionCode),
                ),
            )
            val pending = withContext(Dispatchers.IO) { pendingRelease(context) }
            if (pending != null && shouldShowUpdateNotice(
                    prefs, pending, versionName, versionCode, System.currentTimeMillis(), manual = false,
                )
            ) {
                val checksums = withContext(Dispatchers.IO) { fetchChecksumsIfAny(HttpsUpdateTransport, pending) }
                val preparedResult = prepareReleasePair(pending, checksums)
                state = state.copy(
                    release = pending,
                    prepared = preparedResult.getOrNull(),
                    preparedError = preparedResult.exceptionOrNull()?.message,
                )
            }
        }
    }

    LaunchedEffect(versionName) {
        refreshHistory()
        loadPendingIntoState()
    }

    fun startDownload(release: ReleaseInfo, prepared: PreparedReleasePair) {
        if (state.downloading) return
        state = state.copy(downloading = true, downloadError = null, progressDone = 0L, progressTotal = 0L)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                downloadReleasePair(
                    context, release, prepared, HttpsUpdateTransport,
                    onProgress = { done, total ->
                        mainHandler.post {
                            state = state.copy(progressDone = done, progressTotal = total)
                        }
                    },
                )
            }
            result.onSuccess { downloaded ->
                val doneTotal = downloaded.moduleZipFile.length() + (downloaded.apkFile?.length() ?: 0L)
                state = state.copy(
                    downloading = false, downloaded = downloaded,
                    progressDone = doneTotal,
                    progressTotal = doneTotal,
                    downloadError = null,
                )
                refreshHistory()
            }.onFailure { error ->
                state = state.copy(
                    downloading = false,
                    downloadError = "下载或校验失败：${error.message ?: "请重试"}（已清理半成品，未进入刷入，可点「重试下载」）",
                )
            }
        }
    }

    fun showRelease(release: ReleaseInfo) {
        scope.launch {
            val checksums = withContext(Dispatchers.IO) { fetchChecksumsIfAny(HttpsUpdateTransport, release) }
            val preparedResult = prepareReleasePair(release, checksums)
            preparedResult.onSuccess { prepared ->
                state = state.copy(
                    release = release, prepared = prepared, preparedError = null, message = null,
                    downloadError = null, downloaded = null,
                )
            }.onFailure { error ->
                state = state.copy(
                    release = release, prepared = null, preparedError = error.message,
                    message = "该版本附件不完整或校验值缺失，已拒绝下载（不强行刷）：${error.message}",
                )
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().testTag("update:section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 当前版本 + 自动检查开关（可关闭，绝不强制）。
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "当前版本 v$versionName（$versionCode）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                )
                Row(
                    Modifier.fillMaxWidth().clickable {
                        val next = !state.autoCheck
                        state = state.copy(autoCheck = next)
                        setUpdateAutoCheckEnabled(context, next)
                    }.padding(vertical = 6.dp).testTag("update:auto-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("自动检查更新", color = palette.text, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "启动时节流 24 小时查一次；失败/仓库未公开时静默不打扰，可随时关闭",
                            color = palette.subText, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = state.autoCheck, onCheckedChange = { next ->
                        state = state.copy(autoCheck = next)
                        setUpdateAutoCheckEnabled(context, next)
                    })
                }
                Text(
                    "更新完全可选：绝不强制升级，旧版功能不会因版本旧而停用。",
                    color = palette.subText, style = MaterialTheme.typography.bodySmall,
                )
                MuseButton(
                    onClick = {
                        if (state.checking) return@MuseButton
                        state = state.copy(
                            checking = true, message = null, downloadError = null,
                            release = null, prepared = null, downloaded = null, installMessage = null,
                        )
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                checkForUpdateNow(context)
                            }
                            result.onSuccess { release ->
                                val prefs = loadUpdatePrefs(context)
                                val prompt = updatePromptDecision(
                                    prefs, versionName, versionCode,
                                    releaseVersionName(release), releaseVersionCode(release),
                                    System.currentTimeMillis(), automatic = false,
                                )
                                state = state.copy(checking = false)
                                when (prompt) {
                                    UpdatePrompt.UP_TO_DATE -> {
                                        clearPendingRelease(context)
                                        state = state.copy(
                                            release = null, prepared = null,
                                            message = "已是最新版本 v$versionName",
                                        )
                                    }
                                    UpdatePrompt.OLDER -> state = state.copy(
                                        release = null, prepared = null,
                                        message = "当前版本 v$versionName 比线上最新版更新（$versionName 为本机版本）",
                                    )
                                    UpdatePrompt.INVALID -> state = state.copy(
                                        release = null, prepared = null,
                                        message = "线上 release 版本号无法识别，已忽略（不影响使用）",
                                    )
                                    UpdatePrompt.SKIPPED -> state = state.copy(
                                        release = null, prepared = null,
                                        message = "你已跳过该版本，不再提示",
                                    )
                                    UpdatePrompt.SHOW -> {
                                        state = state.copy(
                                            release = release,
                                            message = "发现新版本 ${releaseVersionName(release) ?: release.tagName}",
                                        )
                                        showRelease(release)
                                    }
                                    else -> state = state.copy(checking = false)
                                }
                            }.onFailure {
                                state = state.copy(
                                    checking = false, release = null, prepared = null,
                                    message = "暂时无法检查更新（网络不可用或仓库尚未公开）；不影响使用，可稍后再试",
                                )
                            }
                        }
                    },
                    enabled = !state.checking && !state.downloading,
                    modifier = Modifier.testTag("update:check-now"),
                ) { Text(if (state.checking) "检查中…" else "检查更新") }
                state.message?.let { msg ->
                    Text(msg, color = palette.subText, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("update:message"))
                }
            }
        }

        // 新版本信息 + 版本说明 + 跳过/稍后提醒 + 成对下载。
        val release = state.release
        if (release != null) {
            val remoteName = releaseVersionName(release) ?: release.tagName
            val remoteCode = releaseVersionCode(release) ?: 0L
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "新版本 v$remoteName" + if (remoteCode > 0L) "（$remoteCode）" else "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text,
                        modifier = Modifier.testTag("update:new-version"),
                    )
                    if (release.body.isNotBlank()) {
                        Text("版本说明", color = palette.text, style = MaterialTheme.typography.titleSmall)
                        Text(
                            release.body.trim(),
                            color = palette.subText,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                            modifier = Modifier.testTag("update:release-notes"),
                        )
                    }
                    Text(
                        when {
                            state.prepared?.pair?.legacyPair == true ->
                                "下载内容：旧版成对包（独立 APK + 模块 zip，兼容路径；均校验 SHA256，APK 另校验同签名）"
                            state.prepared != null ->
                                "下载内容：单包模块 zip（内置 frontend.apk + manifest.json，只校验模块 zip 的 SHA256，刷入时校验 APK）"
                            else ->
                                "下载内容：单包模块 zip（内置 frontend.apk + manifest.json）"
                        },
                        color = palette.subText, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("update:package-mode"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MuseButton(
                            onClick = {
                                markUpdateSkipped(context, remoteName, remoteCode)
                                state = state.copy(
                                    release = null,
                                    prepared = null,
                                    skipped = true,
                                    message = "已跳过 v$remoteName，不再提示该版本",
                                )
                            },
                            enabled = !state.downloading,
                            modifier = Modifier.testTag("update:skip-version"),
                        ) { Text("跳过此版本") }
                        MuseButton(
                            onClick = {
                                val now = System.currentTimeMillis()
                                markUpdateRemindLater(context, now)
                                state = state.copy(
                                    release = null,
                                    prepared = null,
                                    snoozedUntil = now + UPDATE_REMIND_LATER_MS,
                                    message = "已稍后提醒：24 小时后才可能再次提示",
                                )
                            },
                            enabled = !state.downloading,
                            modifier = Modifier.testTag("update:remind-later"),
                        ) { Text("稍后提醒") }
                    }

                    val prepared = state.prepared
                    val downloaded = state.downloaded
                    if (prepared == null) {
                        Text(
                            "附件不完整，已拒绝下载、不强行刷：" +
                                (state.preparedError ?: "缺少模块 zip 或 SHA256 校验值"),
                            color = palette.danger, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("update:incomplete"),
                        )
                    } else if (downloaded == null) {
                        val total = state.progressTotal
                        val fraction = if (total > 0L) {
                            (state.progressDone.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        if (state.downloading) {
                            Box(
                                Modifier.fillMaxWidth().height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(palette.outline.copy(alpha = 0.25f))
                                    .testTag("update:progress"),
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(fraction).height(8.dp)
                                        .background(palette.accent),
                                )
                            }
                            Text(
                                "下载中… ${formatBytes(state.progressDone)}" +
                                    if (total > 0L) " / ${formatBytes(total)}" else "",
                                color = palette.subText, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        state.downloadError?.let { err ->
                            Text(
                                err,
                                color = palette.danger,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("update:download-error"),
                            )
                        }
                        MuseButton(
                            onClick = { startDownload(release, prepared) },
                            enabled = !state.downloading,
                            modifier = Modifier.testTag("update:download"),
                        ) {
                            Text(
                                when {
                                    state.downloading -> "下载中…"
                                    state.downloadError != null -> "重试下载"
                                    prepared.pair.legacyPair -> "下载 APK + 模块 zip（旧版成对包）"
                                    else -> "下载单包模块 zip"
                                },
                            )
                        }
                    } else {
                        val downloadedApk = downloaded.apkFile
                        if (downloadedApk == null) {
                            Text(
                                "下载完成并通过 SHA256 校验（单包）：\n模块：${downloaded.moduleZipFile.name}（内置 frontend.apk + manifest.json）",
                                color = palette.ok, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("update:downloaded"),
                            )
                            Text(
                                "刷入该模块 zip 时按 manifest.json 校验并安装内置 APK；本 App 不会自动刷写，请自行到 Root 管理器刷入并手动重启。",
                                color = palette.subText, style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            Text(
                                "下载完成并通过 SHA256 校验（旧版成对包）：\nAPK：${downloadedApk.name}\n模块：${downloaded.moduleZipFile.name}",
                                color = palette.ok, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("update:downloaded"),
                            )
                            Text(
                                "安装 APK 会弹出系统安装确认，需要你手动点「安装」；模块 zip 需你自行到 Root 管理器刷入并手动重启。",
                                color = palette.subText, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (downloadedApk != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MuseButton(
                                    onClick = {
                                        state = state.copy(installMessage = null)
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                val shaOk = verifyDownloadedSha(downloadedApk, downloaded.apkSha256)
                                                if (!shaOk) {
                                                    Result.failure<String>(IllegalStateException("APK 校验失败，请重新下载"))
                                                } else {
                                                    val verdict = verifyApkIdentity(context, downloadedApk, remoteCode)
                                                    if (!verdict.ok) {
                                                        Result.failure<String>(IllegalStateException("同签名/包名校验未通过：${verdict.reason}"))
                                                    } else if (!canRequestPackageInstalls(context)) {
                                                        openInstallPermissionSettings(context)
                                                        Result.failure<String>(IllegalStateException("请先允许「安装未知应用」，返回后再点安装"))
                                                    } else {
                                                        installApkWithSystemConfirm(context, downloadedApk).map { "已调起系统安装确认，请手动点「安装」" }
                                                    }
                                                }
                                            }
                                            state = state.copy(installMessage = result.getOrElse { it.message ?: "安装未发起" })
                                        }
                                    },
                                    enabled = !state.downloading,
                                    modifier = Modifier.testTag("update:install-apk"),
                                ) { Text("安装 APK（系统确认）") }
                            }
                        }
                        state.installMessage?.let { msg ->
                            Text(msg, color = palette.subText, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("update:install-message"))
                        }

                        Text("模块 zip 刷入引导（不自动刷写）", color = palette.text, style = MaterialTheme.typography.titleSmall)
                        moduleInstallGuide(downloaded.moduleZipFile.absolutePath).forEach { line ->
                            Text("· $line", color = palette.subText, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MuseButton(
                                onClick = {
                                    copyTextToClipboard(context, "模块路径", downloaded.moduleZipFile.absolutePath)
                                    state = state.copy(installMessage = "模块路径已复制")
                                },
                                modifier = Modifier.testTag("update:copy-module-path"),
                            ) { Text("复制模块路径") }
                            MuseButton(
                                onClick = {
                                    if (!openRootModuleManager(context)) {
                                        copyTextToClipboard(context, "模块路径", downloaded.moduleZipFile.absolutePath)
                                        state = state.copy(installMessage = "未找到 Root 管理器，模块路径已复制，请手动打开管理器刷入")
                                    }
                                },
                                modifier = Modifier.testTag("update:open-root-manager"),
                            ) { Text("打开 Root 管理器") }
                            MuseButton(
                                onClick = { state = state.copy(confirmReboot = true) },
                                modifier = Modifier.testTag("update:reboot"),
                            ) { Text("重启设备") }
                        }
                    }
                }
            }
        }

        // 保留旧包回滚：列出历史下载的版本，旧包不删。
        if (state.history.isNotEmpty()) {
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "已下载版本 / 回滚（保留旧包，不自动删除）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text,
                    )
                    state.history.forEach { item ->
                        Column(
                            Modifier.fillMaxWidth().testTag("update:history-${item.version}"),
                        ) {
                            Text(
                                "v${item.version}" + if (item.version == versionName) "（当前版本）" else "",
                                color = palette.text, style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                if (item.singleModule) {
                                    "单包：${item.moduleZipFile?.name ?: "-"}（内置 APK，无独立 APK）"
                                } else {
                                    "旧版成对包 · APK：${item.apkFile?.name ?: "-"} · 模块：${item.moduleZipFile?.name ?: "-"}"
                                },
                                color = palette.subText, style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!item.singleModule) MuseButton(
                                    onClick = {
                                        val apk = item.apkFile ?: return@MuseButton
                                        state = state.copy(installMessage = null)
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                if (!verifyDownloadedSha(apk, item.apkSha256)) {
                                                    Result.failure<String>(IllegalStateException("旧包 SHA256 校验失败，已保留文件但不发起安装"))
                                                } else {
                                                    val verdict = verifyApkIdentity(context, apk, item.versionCode)
                                                    if (!verdict.ok) {
                                                        Result.failure<String>(IllegalStateException("同签名/包名校验未通过：${verdict.reason}"))
                                                    } else if (!canRequestPackageInstalls(context)) {
                                                        openInstallPermissionSettings(context)
                                                        Result.failure<String>(IllegalStateException("请先允许「安装未知应用」"))
                                                    } else {
                                                        installApkWithSystemConfirm(context, apk).map { "已调起系统安装确认（回滚到 v${item.version}），请手动点「安装」" }
                                                    }
                                                }
                                            }
                                            state = state.copy(installMessage = result.getOrElse { it.message ?: "回滚安装未发起" })
                                        }
                                    },
                                    modifier = Modifier.testTag("update:rollback-apk-${item.version}"),
                                ) { Text("回滚安装 APK") }
                                MuseButton(
                                    onClick = {
                                        val zip = item.moduleZipFile ?: return@MuseButton
                                        copyTextToClipboard(context, "模块路径", zip.absolutePath)
                                        state = state.copy(installMessage = "旧版模块路径已复制：${zip.absolutePath}")
                                    },
                                    modifier = Modifier.testTag("update:rollback-module-${item.version}"),
                                ) { Text("复制旧版模块路径") }
                            }
                        }
                    }
                    state.installMessage?.let { msg ->
                        Text(msg, color = palette.subText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    // 重启必须用户二次确认；绝不在下载/安装后自动重启。
    if (state.confirmReboot) {
        LiquidGlassDialog(
            onDismissRequest = { state = state.copy(confirmReboot = false) },
            shape = RoundedCornerShape(LocalMuseAppearance.current.radiusDp.dp),
        ) {
            Text("确认重启设备？", style = MaterialTheme.typography.titleLarge, color = palette.text)
            Spacer(Modifier.height(12.dp))
            Text(
                "重启前请确认已保存工作，并在 Root 管理器中完成模块 zip 的刷入。重启需要 root 权限；若失败请手动重启。",
                style = MaterialTheme.typography.bodyMedium, color = palette.subText,
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { state = state.copy(confirmReboot = false) }) { Text("取消") }
                TextButton(onClick = {
                    state = state.copy(confirmReboot = false)
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { rebootDeviceWithRoot() }
                        if (!ok) state = state.copy(installMessage = "自动重启未成功，请手动重启设备")
                    }
                }) { Text("确认重启", color = palette.danger) }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
