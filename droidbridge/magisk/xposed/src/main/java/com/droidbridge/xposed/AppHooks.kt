package com.droidbridge.xposed

import android.util.Log
import io.github.libxposed.api.XposedInterface

/**
 * Named-app hooks — one ultra-light trigger per allow-listed app, default OFF.
 *
 * Current hook point (exactly one):
 * - `android.app.Activity.onResume` (after): the agent learns "this app came
 *   to foreground on screen X" without polling. Event detail is ONLY the
 *   Activity class simple name (e.g. "SplashActivity"). No Intent extras, no
 *   view tree, no message content, no screenshots are read here.
 *
 * Throttle: at most one event per 2 seconds per process — rapid activity
 * switches collapse into a single trigger; the agent re-reads state via
 * VirtualDisplay if it needs detail.
 *
 * Default OFF for every named app (flag file, see BridgeGate.kt): QQ/WeChat
 * automation already carries 封控 (account enforcement) risk from the
 * control-tree path, and a hook in those processes is a NEW detection surface.
 * The coordinator enables one target at a time (flag file line, no rebuild)
 * only after weighing that risk on the real device. DeskClock is off because
 * alarm events already come from system_server; its trigger is reserved.
 *
 * Every callback body is try/catch(Throwable)-wrapped and runs the original
 * method FIRST via chain.proceed().
 */
object AppHooks {

    private const val THROTTLE_MS = 2_000L

    @Volatile
    private var lastSentMs: Long = 0L

    /**
     * Installs the foreground trigger for one allow-listed package.
     * Returns 1 when installed, 0 when the hook point is absent (not an
     * error — the app keeps working via VirtualDisplay). Never throws.
     */
    fun install(iface: XposedInterface, classLoader: ClassLoader, packageName: String): Int {
        try {
            val activityClass = Class.forName("android.app.Activity", false, classLoader)
            val onResume = activityClass.getDeclaredMethod("onResume")
            iface.hook(onResume)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    // Original logic ALWAYS runs first; we only observe afterwards.
                    val result = chain.proceed()
                    try {
                        if (!BridgeGate.isTargetEnabled(packageName)) return@intercept result
                        val now = System.currentTimeMillis()
                        if (now - lastSentMs < THROTTLE_MS) return@intercept result
                        lastSentMs = now
                        val simpleName = try {
                            chain.thisObject?.javaClass?.simpleName ?: "?"
                        } catch (t: Throwable) {
                            "?"
                        }
                        BridgeChannel.post("fg", packageName, simpleName)
                    } catch (t: Throwable) {
                        // E05: swallow — never break the host app.
                    }
                    result
                }
            BridgeChannel.postHello(1, packageName)
            return 1
        } catch (t: Throwable) {
            try {
                iface.log(Log.ERROR, BridgeGate.TAG, "${BridgeGate.E_REFLECT} Activity.onResume pkg=$packageName")
            } catch (ignored: Throwable) {
            }
            BridgeChannel.postError(BridgeGate.E_REFLECT, packageName)
            return 0
        }
    }
}
