package com.droidbridge.root

import android.content.Context
import java.io.File

// 
// * v7.0 小任务9：主题包 JSON 读写 + 本地预设商店。
// *
// * 协议：[MuseThemePackage]（字段见 ThemeEngine.kt，version=1）。
// * · JSON 编解码全部纯 Kotlin（复用 [McpJson] 的字符串转义，不依赖 org.json，
// *   JVM 单测可跑）。
// * · 本地预设商店 = App 私有目录 `files/theme_packages/*.json`（无对外连接、
// *   无遥测、不上传）；内置预设是本地常量，不联网拉取。
// * · 导入/导出走系统文件选择器（CreateDocument / GetContent），bytes 只在本机
// *   读写。文件名合法性 [isSafeThemePackageName] 防路径越界（单测钉住）。
// 


// 主题包预设文件扩展名。

const val THEME_PACKAGE_FILE_EXT = ".json"

// 主题包名长度上限（文件名与 UI 显示都受此约束）。

const val THEME_PACKAGE_NAME_MAX = 40

// 主题包文件名合法性（纯函数，可单测）：安全文件名，防路径越界。

fun isSafeThemePackageName(name: String): Boolean =
    name.isNotBlank() && name.length <= THEME_PACKAGE_NAME_MAX &&
        name.matches(Regex("[A-Za-z0-9\\u4e00-\\u9fff·_. -]+")) &&
        !name.contains("..")

/** 主题包名归一化（纯函数，可单测）：trim → 去路径分隔符 → 截断 → 空回退。 */
fun normalizeThemePackageName(name: String, fallback: String = "我的主题"): String {
    val cleaned = name.trim()
        .replace('/', ' ').replace('\\', ' ')
        .take(THEME_PACKAGE_NAME_MAX)
    return cleaned.ifBlank { fallback }
}

// ── JSON 编码 ─────────────────────────────────────────────────────

private fun jStr(v: String): String = "\"${McpJson.escape(v)}\""

/** 编码主题包为 JSON（纯函数，可单测；字段序固定，导出文件稳定可 diff）。 */
fun encodeThemePackage(pkg: MuseThemePackage): String = buildString {
    append("{")
    var first = true
    fun field(name: String, json: String) {
        if (!first) append(",")
        first = false
        append(jStr(name)).append(":").append(json)
    }
    fun optStr(name: String, v: String?) { if (v != null) field(name, jStr(v)) }
    fun optBool(name: String, v: Boolean?) { if (v != null) field(name, v.toString()) }
    fun optFloat(name: String, v: Float?) { if (v != null) field(name, fmtFloat(v)) }
    fun optInt(name: String, v: Int?) { if (v != null) field(name, v.toString()) }
    field("version", pkg.version.toString())
    field("name", jStr(pkg.name))
    optStr("theme", pkg.theme)
    optStr("themeMode", pkg.themeMode)
    optStr("uiStyle", pkg.uiStyle)
    optStr("monetMode", pkg.monetMode)
    optBool("navBarHover", pkg.navBarHover)
    optBool("hazeBars", pkg.hazeBars)
    optBool("floatBottomBar", pkg.floatBottomBar)
    optBool("liquidGlass", pkg.liquidGlass)
    optBool("predictiveBack", pkg.predictiveBack)
    optBool("horizontalBack", pkg.horizontalBack)
    optBool("pageSwipe", pkg.pageSwipe)
    optBool("navBarBlur", pkg.navBarBlur)
    optBool("wallpaperBars", pkg.wallpaperBars)
    optBool("wallpaperColors", pkg.wallpaperColors)
    optFloat("cardOpacity", pkg.cardOpacity)
    optFloat("bgBlur", pkg.bgBlur)
    optFloat("bgScrim", pkg.bgScrim)
    optFloat("uiScale", pkg.uiScale)
    optFloat("cornerRadius", pkg.cornerRadius)
    optFloat("blur", pkg.blur)
    // accentArgb=0 是合法值（「跟随主题默认」），不等于未设置——必须跳过，
    // 否则导出包永远带 accentArgb:0，快照/导出口径与测试钉住的契约不符（v7.0 小任务11 修复）。
    if (pkg.accentArgb != null && pkg.accentArgb != 0) field("accentArgb", pkg.accentArgb.toString())
    optInt("moduleDescLines", pkg.moduleDescLines)
    optStr("homeStatusCardImage", pkg.homeStatusCardImage)
    pkg.homeStatusStickers?.let {
        field("homeStatusStickers", it.joinToString(",", "[", "]") { s -> jStr(s) })
    }
    pkg.homeTextOverrides?.let { map ->
        field(
            "homeTextOverrides",
            map.entries.joinToString(",", "{", "}") { (k, v) -> "${jStr(k)}:${jStr(v)}" },
        )
    }
    append("}")
}

// Float → 稳定 JSON 数字（去掉多余的 .0；纯函数，可单测）。

internal fun fmtFloat(v: Float): String {
    if (v.isNaN() || v.isInfinite()) throw IllegalArgumentException("non-finite float")
    val asInt = v.toInt()
    return if (asInt.toFloat() == v) asInt.toString() else v.toString()
}

// ── JSON 解析 ─────────────────────────────────────────────────────

private fun jsonSkipWs(s: String, i: Int): Int {
    var j = i
    while (j < s.length && s[j].isWhitespace()) j += 1
    return j
}

// 
// * 极简 JSON 对象解析（纯函数，可单测）：顶层必须是 object，值为
// * string / number / boolean / null（不支持嵌套 object/array，主题包协议
// * 也不需要；homeTextOverrides 的 map 在解码层扁平处理）。解析失败抛
// * IllegalArgumentException（导入端 runCatching 转失败提示，不冒充成功）。
// 

internal fun parseFlatJsonObject(json: String): Map<String, Any?> {
    var i = jsonSkipWs(json, 0)
    if (i >= json.length || json[i] != '{') throw IllegalArgumentException("not a JSON object")
    i = jsonSkipWs(json, i + 1)
    val out = linkedMapOf<String, Any?>()
    if (i < json.length && json[i] == '}') return out
    while (true) {
        i = jsonSkipWs(json, i)
        if (i >= json.length || json[i] != '"') throw IllegalArgumentException("expected key")
        val key = parseJsonString(json, i) ?: throw IllegalArgumentException("bad key")
        i = jsonSkipWs(json, key.second)
        if (i >= json.length || json[i] != ':') throw IllegalArgumentException("expected :")
        i = jsonSkipWs(json, i + 1)
        if (i >= json.length) throw IllegalArgumentException("unexpected end")
        val ch = json[i]
        when {
            ch == '[' -> {
            // 嵌套数组（homeStatusStickers）：跳过整个值，占位丢进结果；
            // 真实内容由 decodeThemePackage 从原文提取（避免扁平解析器复制逻辑）。
            val v = parseStringArrayAt(json, i)
            out[key.first] = v.first; i = v.second
        }
        ch == '{' -> {
            // 嵌套对象（homeTextOverrides）：同上，跳过整个值占位。
            val v = parseStringMapAt(json, i)
            out[key.first] = v.first; i = v.second
        }
        ch == '"' -> {
                val v = parseJsonString(json, i) ?: throw IllegalArgumentException("bad string")
                // v 是 (内容, 结束后 index) 的 Pair：只存内容（此前整存 Pair，
                // as? String 全 null → decode 报 missing name——v7.0 小任务11 修复）。
                out[key.first] = v.first; i = v.second
            }
            ch == 't' -> {
                require(json.regionMatches(i, "true", 0, 4)) { "bad literal" }
                out[key.first] = true; i += 4
            }
            ch == 'f' -> {
                require(json.regionMatches(i, "false", 0, 5)) { "bad literal" }
                out[key.first] = false; i += 5
            }
            ch == 'n' -> {
                require(json.regionMatches(i, "null", 0, 4)) { "bad literal" }
                out[key.first] = null; i += 4
            }
            ch == '-' || ch.isDigit() -> {
                val start = i
                if (ch == '-') i += 1
                if (i >= json.length || !json[i].isDigit()) throw IllegalArgumentException("bad number")
                while (i < json.length && (json[i].isDigit() || json[i] in ".eE+-")) i += 1
                out[key.first] = json.substring(start, i).toDoubleOrNull()
                    ?: throw IllegalArgumentException("bad number")
            }
            else -> throw IllegalArgumentException("unexpected char")
        }
        i = jsonSkipWs(json, i)
        if (i < json.length && json[i] == ',') { i += 1; continue }
        if (i < json.length && json[i] == '}') return out
        throw IllegalArgumentException("expected , or }")
    }
}

// 解析字符串数组元素（homeStatusStickers 用；纯内部）。

private fun parseStringArrayAt(s: String, start: Int): Pair<List<String>, Int> {
    // 复用 ThemeEngine 的 decodeStringList 语义：先把数组截出来再走同一实现。
    var depth = 0
    var i = start
    while (i < s.length) {
        when (s[i]) {
            '"' -> {
                val p = parseJsonString(s, i) ?: throw IllegalArgumentException("bad string")
                i = p.second; continue
            }
            '[' -> depth += 1
            ']' -> { depth -= 1; if (depth == 0) return decodeStringList(s.substring(start, i + 1)) to (i + 1) }
        }
        i += 1
    }
    throw IllegalArgumentException("unterminated array")
}

// 解析扁平字符串 map 元素（homeTextOverrides 用；纯内部）。

private fun parseStringMapAt(s: String, start: Int): Pair<Map<String, String>, Int> {
    var depth = 0
    var i = start
    while (i < s.length) {
        when (s[i]) {
            '"' -> {
                val p = parseJsonString(s, i) ?: throw IllegalArgumentException("bad string")
                i = p.second; continue
            }
            '{' -> depth += 1
            '}' -> { depth -= 1; if (depth == 0) return decodeStringMap(s.substring(start, i + 1)) to (i + 1) }
        }
        i += 1
    }
    throw IllegalArgumentException("unterminated object")
}

// 
// * 解码 JSON 为主题包（纯函数，可单测）。未知字段忽略（向前兼容）；
// * 非法值（枚举名/数字类型错）在此层不抛——只做类型搬运，合法性由
// * [validateThemePackage] 在应用前统一判定。
// 

fun decodeThemePackage(json: String): MuseThemePackage {
    val o = parseFlatJsonObject(json)
    fun str(k: String): String? = o[k] as? String
    fun bool(k: String): Boolean? = o[k] as? Boolean
    fun float(k: String): Float? = (o[k] as? Double)?.toFloat()
    fun int(k: String): Int? = (o[k] as? Double)?.toInt()
    // 嵌套 array/map 字段不在扁平解析结果里，单独从原文提取（无则跳过）。
    var stickers: List<String>? = null
    var overrides: Map<String, String>? = null
    val si = json.indexOf("\"homeStatusStickers\"")
    if (si >= 0) {
        val arrStart = json.indexOf('[', si)
        if (arrStart >= 0) stickers = parseStringArrayAt(json, arrStart).first
    }
    val oi = json.indexOf("\"homeTextOverrides\"")
    if (oi >= 0) {
        val objStart = json.indexOf('{', oi)
        if (objStart >= 0) overrides = parseStringMapAt(json, objStart).first
    }
    return MuseThemePackage(
        version = int("version") ?: throw IllegalArgumentException("missing version"),
        name = str("name") ?: throw IllegalArgumentException("missing name"),
        theme = str("theme"),
        themeMode = str("themeMode"),
        uiStyle = str("uiStyle"),
        monetMode = str("monetMode"),
        navBarHover = bool("navBarHover"),
        hazeBars = bool("hazeBars"),
        floatBottomBar = bool("floatBottomBar"),
        liquidGlass = bool("liquidGlass"),
        predictiveBack = bool("predictiveBack"),
        horizontalBack = bool("horizontalBack"),
        pageSwipe = bool("pageSwipe"),
        navBarBlur = bool("navBarBlur"),
        wallpaperBars = bool("wallpaperBars"),
        wallpaperColors = bool("wallpaperColors"),
        cardOpacity = float("cardOpacity"),
        bgBlur = float("bgBlur"),
        bgScrim = float("bgScrim"),
        uiScale = float("uiScale"),
        cornerRadius = float("cornerRadius"),
        blur = float("blur"),
        accentArgb = int("accentArgb"),
        moduleDescLines = int("moduleDescLines"),
        homeStatusCardImage = str("homeStatusCardImage"),
        homeStatusStickers = stickers,
        homeTextOverrides = overrides,
    )
}

// 导入前完整校验（纯函数，可单测）：解码 + validate 都过才算可导入。

fun canImportThemePackage(json: String): Boolean =
    runCatching { validateThemePackage(decodeThemePackage(json)) }.getOrDefault(false)

// ── 内置本地预设（本地常量，无对外连接）────────────────────────────

// 内置本地预设（商店列表第一组；不联网、纯数据）。

fun localThemePresets(): List<MuseThemePackage> = listOf(
    MuseThemePackage(
        version = THEME_PACKAGE_VERSION, name = "液态玻璃 · 深色",
        theme = MuseThemeId.LIQUID_GLASS.name, themeMode = ThemeMode.DARK.name,
        uiStyle = UiStyleMode.MIUIX.name, monetMode = MonetMode.FOLLOW.name,
        hazeBars = true, floatBottomBar = true, liquidGlass = true, navBarBlur = true,
        cardOpacity = 0.6f, bgBlur = 0.3f, bgScrim = -0.33f, uiScale = 1f,
        cornerRadius = -1f, blur = 0.6f, accentArgb = 0, moduleDescLines = 4,
    ),
    MuseThemePackage(
        version = THEME_PACKAGE_VERSION, name = "Miuix Monet · 浅色",
        theme = MuseThemeId.MIUIX_MONET.name, themeMode = ThemeMode.LIGHT.name,
        uiStyle = UiStyleMode.MIUIX.name, monetMode = MonetMode.ON.name,
        hazeBars = false, floatBottomBar = true, liquidGlass = false, navBarBlur = true,
        cardOpacity = 0.85f, bgBlur = 0.0f, bgScrim = 0.0f, uiScale = 1f,
        cornerRadius = 28f, blur = 0.4f, accentArgb = 0, moduleDescLines = 4,
    ),
    MuseThemePackage(
        version = THEME_PACKAGE_VERSION, name = "AMOLED · 纯黑省电",
        theme = MuseThemeId.AMOLED.name, themeMode = ThemeMode.DARK.name,
        uiStyle = UiStyleMode.MATERIAL.name, monetMode = MonetMode.OFF.name,
        hazeBars = false, floatBottomBar = false, liquidGlass = false, navBarBlur = false,
        cardOpacity = 1.0f, bgBlur = 0.0f, bgScrim = 0.0f, uiScale = 1f,
        cornerRadius = 16f, blur = 0.2f, accentArgb = 0, moduleDescLines = 3,
    ),
)

// ── 本地预设商店（App 私有目录，无对外连接）────────────────────────

// 
// * 本地预设商店：`files/theme_packages/<安全名>.json`。
// * · [save] 原子落盘（tmp 写完 rename）；同名覆盖。
// * · [list] 目录实读 + 逐个校验（损坏文件跳过不冒充）。
// * · [delete] 删文件；名字合法性 [isSafeThemePackageName] 钉住防越界。
// * 单测跑不了 Android Context，文件层逻辑由真机验收；纯逻辑（编解码/校验/
// * 归一化）由 V70ThemePackageTest 钉住。
// 

object ThemePackageStore {

    fun dir(context: Context): File =
        File(context.filesDir, "theme_packages").apply { mkdirs() }

    private fun fileFor(context: Context, name: String): File? {
        val safe = normalizeThemePackageName(name)
        if (!isSafeThemePackageName(safe)) return null
        return File(dir(context), "$safe$THEME_PACKAGE_FILE_EXT")
    }

    // 保存一份主题包为本地预设（成功返回归一化后的名字，失败返回 null）。

    fun save(context: Context, pkg: MuseThemePackage): String? {
        if (!validateThemePackage(pkg)) return null
        val file = fileFor(context, pkg.name) ?: return null
        return runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encodeThemePackage(pkg))
            if (!tmp.renameTo(file)) {
                file.writeText(encodeThemePackage(pkg))
                tmp.delete()
            }
            normalizeThemePackageName(pkg.name)
        }.getOrNull()
    }

    // 列出全部本地预设（损坏/非法文件跳过，不冒充可应用）。

    fun list(context: Context): List<MuseThemePackage> = runCatching {
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(THEME_PACKAGE_FILE_EXT) }
            ?.mapNotNull { f ->
                runCatching {
                    decodeThemePackage(f.readText()).takeIf { validateThemePackage(it) }
                }.getOrNull()
            }
            ?.sortedBy { it.name }
            .orEmpty()
    }.getOrDefault(emptyList())

    // 删除本地预设（名字非法直接返回 false，不拼路径）。

    fun delete(context: Context, name: String): Boolean {
        val file = fileFor(context, name) ?: return false
        return runCatching { file.delete() && !file.exists() }.getOrDefault(false)
    }

    // 名字是否已存在（商店重名提示用）。

    fun exists(context: Context, name: String): Boolean =
        fileFor(context, name)?.isFile ?: false
}
