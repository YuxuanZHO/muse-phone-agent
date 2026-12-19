package com.droidbridge.root

import android.content.Context
import java.io.File

/**
 * App-side view of the LSPosed bridge (Module 3).
 *
 * Source of truth: SharedPreferences "muse_xposed_bridge", written ONLY by
 * XposedBridgeListener when it receives an event over the local socket from a
 * hooked process. The module itself never writes app files (it cannot — it
 * runs as system_server / another app's UID).
 *
 * State mapping (best-effort from the app side, see README.md):
 * - ACTIVE: a hello/event arrived within the last 15 minutes.
 * - FUSED_OFF: the flag file could be read directly and says enabled=0.
 *   (On most devices the app UID cannot read /data/local/tmp either, so this
 *   state is only shown when the read actually succeeds — otherwise the card
 *   says so in plain Chinese instead of guessing.)
 * - SCOPE_NOT_GRANTED: no heartbeat ever seen. This conflates three causes
 *   the app cannot tell apart — scope not granted in LSPosed Manager, module
 *   not loaded, or master switch off with an unreadable flag file. The card
 *   lists all three with the root self-check command; it never claims one.
 *
 * No new dependencies, no network, no root calls from this file.
 */
enum class XposedBridgeState {
    ACTIVE,
    SCOPE_NOT_GRANTED,
    FUSED_OFF,
}

data class XposedBridgeStatus(
    val state: XposedBridgeState,
    /** Last module hello (ms since epoch), 0 when never seen. */
    val lastHelloMs: Long,
    /** Last event of any kind (ms since epoch), 0 when never seen. */
    val lastEventMs: Long,
    /** Hooks the module reported installed at last hello. */
    val hooksInstalled: Int,
    /** Last light error code from the module (E01–E05), "" when none. */
    val lastErrorCode: String,
    /** Last process that talked to the listener (e.g. "system_server"). */
    val lastProcess: String,
    /** True when the flag file was readable by the app UID at read time. */
    val flagReadable: Boolean,
    /** Master-switch value from the flag file, null when unreadable. */
    val flagEnabled: Boolean?,
) {
    /** Human-readable age of the last heartbeat, for the diagnostics card. */
    fun lastHelloText(nowMs: Long = System.currentTimeMillis()): String {
        if (lastHelloMs <= 0L) return "从未收到"
        val minutes = (nowMs - lastHelloMs) / 60_000L
        if (minutes < 1L) return "刚刚"
        if (minutes < 60L) return "${minutes}分钟前"
        val hours = minutes / 60L
        if (hours < 24L) return "${hours}小时前"
        return "${hours / 24L}天前"
    }
}

object XposedBridgeStatusStore {

    const val PREFS_NAME = "muse_xposed_bridge"

    /** Keep in sync with BridgeGate.FLAG_PATH (module side). */
    const val FLAG_PATH = "/data/local/tmp/muse-xposed-bridge.flag"

    private const val ACTIVE_WINDOW_MS = 15 * 60_000L

    fun read(context: Context): XposedBridgeStatus {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastHello = prefs.getLong("last_hello_ms", 0L)
        val lastEvent = prefs.getLong("last_event_ms", 0L)
        val now = System.currentTimeMillis()
        val flagEnabled = readFlagEnabled()
        val state = when {
            lastHello > 0L && now - lastHello < ACTIVE_WINDOW_MS -> XposedBridgeState.ACTIVE
            flagEnabled == false -> XposedBridgeState.FUSED_OFF
            else -> XposedBridgeState.SCOPE_NOT_GRANTED
        }
        return XposedBridgeStatus(
            state = state,
            lastHelloMs = lastHello,
            lastEventMs = lastEvent,
            hooksInstalled = prefs.getInt("hooks_installed", 0),
            lastErrorCode = prefs.getString("last_error_code", "") ?: "",
            lastProcess = prefs.getString("last_process", "") ?: "",
            flagReadable = flagEnabled != null,
            flagEnabled = flagEnabled,
        )
    }

    /** Best-effort direct read of the flag file. Null when unreadable (normal for an app UID). */
    fun readFlagEnabled(): Boolean? {
        return try {
            val file = File(FLAG_PATH)
            if (!file.exists()) return null
            file.readLines().firstOrNull { it.trim().startsWith("enabled=") }
                ?.substringAfter("=")
                ?.trim() == "1"
        } catch (t: Throwable) {
            null
        }
    }

    internal fun recordHello(context: Context, hooksInstalled: Int, process: String) {
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong("last_hello_ms", now)
            .putLong("last_event_ms", now)
            .putInt("hooks_installed", hooksInstalled)
            .putString("last_process", process)
            .apply()
    }

    internal fun recordEvent(context: Context, process: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong("last_event_ms", System.currentTimeMillis())
            .putString("last_process", process)
            .apply()
    }

    internal fun recordError(context: Context, code: String, process: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong("last_event_ms", System.currentTimeMillis())
            .putString("last_error_code", code)
            .putString("last_process", process)
            .apply()
    }
}
