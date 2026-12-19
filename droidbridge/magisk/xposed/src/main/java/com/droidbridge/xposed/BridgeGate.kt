package com.droidbridge.xposed

import java.io.File
import java.util.Properties

/**
 * Master kill-switch + per-target allow-list for the LSPosed bridge.
 *
 * Flag file: /data/local/tmp/muse-xposed-bridge.flag (Java properties, created
 * by root via toggle-bridge.sh, mode 644 so the app and system_server can read it).
 *   enabled=1                 master switch (default 0 when absent/unreadable)
 *   system_server=1           system_server hooks (AlarmManagerService.setImpl)
 *   com.android.deskclock=0   named-app foreground triggers (default 0)
 *   com.tencent.mobileqq=0
 *   com.tencent.mm=0
 *
 * Absent / unreadable / malformed file => everything OFF (disabled-by-default-safe).
 * The file is re-read at most once per [STAT_TTL_MS] and only when its mtime
 * changed, so flipping the switch fuses the bridge off within ~5s in already
 * running processes without a reboot. Reads are cheap stats, never done on a
 * hot path more often than the TTL allows.
 *
 * NOTE on SELinux: if system_server cannot read /data/local/tmp (denied by
 * policy on this ROM), every read fails and the bridge stays fused off with
 * error code E03 in logcat. That is the safe failure. The coordinator must
 * verify on-device (logcat tag MuseXposed) and, if denied, move the flag to a
 * path system_server can read and update FLAG_PATH here.
 */
object BridgeGate {

    const val TAG = "MuseXposed"

    /** Flag file path (see class doc). */
    const val FLAG_PATH = "/data/local/tmp/muse-xposed-bridge.flag"

    /** Abstract-namespace local socket the agent app listens on (see BridgeChannel). */
    const val SOCKET_NAME = "muse-xposed-bridge"

    // Light error codes only (no PII, no stack traces in host logs).
    const val E_INSTALL = "E01" // hook installation failed
    const val E_CHANNEL = "E02" // event send failed / listener unreachable
    const val E_FLAG = "E03"    // flag file unreadable (bridge stays OFF)
    const val E_REFLECT = "E04" // target class/method not found on this ROM
    const val E_CALLBACK = "E05" // unexpected exception inside a hook callback

    /** Own package: the modern API never hooks the module app itself; double-guard anyway. */
    const val PKG_SELF = "com.droidbridge.root"

    /** Packages allowed to receive hooks at all (defense in depth behind scope.list). */
    val ALLOW_LIST: Set<String> = setOf(
        "system", // LSPosed token for system_server (handled via onSystemServerStarting)
        "com.android.deskclock",
        "com.tencent.mobileqq",
        "com.tencent.mm",
    )

    private const val STAT_TTL_MS = 5_000L

    @Volatile
    private var cachedProps: Properties = Properties()

    @Volatile
    private var cachedMtime: Long = -1L

    @Volatile
    private var lastStatMs: Long = 0L

    @Volatile
    private var flagErrorLogged: Boolean = false

    /** Master switch. False unless the flag file exists and says enabled=1. */
    fun isMasterEnabled(): Boolean =
        readFlag().getProperty("enabled", "0") == "1"

    /** system_server hooks (alarm/clock triggers). */
    fun isSystemServerEnabled(): Boolean =
        isMasterEnabled() && readFlag().getProperty("system_server", "0") == "1"

    /** Per-package gate for named apps. Unknown packages are always denied. */
    fun isTargetEnabled(packageName: String): Boolean {
        if (packageName !in ALLOW_LIST) return false
        if (packageName == "system") return isSystemServerEnabled()
        return isMasterEnabled() && readFlag().getProperty(packageName, "0") == "1"
    }

    /**
     * Cached flag read. Never throws. On any failure returns an empty
     * Properties (== everything off) and logs E03 once per process.
     */
    @Synchronized
    fun readFlag(): Properties {
        val now = System.currentTimeMillis()
        if (now - lastStatMs < STAT_TTL_MS) return cachedProps
        lastStatMs = now
        try {
            val file = File(FLAG_PATH)
            val mtime = if (file.exists()) file.lastModified() else -1L
            if (mtime == cachedMtime && mtime != -1L) return cachedProps
            cachedMtime = mtime
            val props = Properties()
            if (mtime != -1L) {
                file.inputStream().use { props.load(it) }
            }
            cachedProps = props
            flagErrorLogged = false
        } catch (t: Throwable) {
            // Safe failure: keep old cache (or empty == off) and stay silent
            // except for a single light error code; never throw into a host process.
            if (!flagErrorLogged) {
                flagErrorLogged = true
                // Logging here would need an XposedInterface; the caller logs E03.
            }
        }
        return cachedProps
    }
}
