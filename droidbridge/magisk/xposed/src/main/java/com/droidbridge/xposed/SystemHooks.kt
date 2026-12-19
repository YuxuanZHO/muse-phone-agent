package com.droidbridge.xposed

import android.util.Log
import io.github.libxposed.api.XposedInterface

/**
 * system_server hooks — thin triggers only, observe-only, after the original runs.
 *
 * Current hook point (exactly one family):
 * - `com.android.server.AlarmManagerService.setImpl(...)` (all overloads):
 *   fires after an alarm is set/changed. Event detail is ONLY the trigger
 *   timestamp (args[1] when it is a Long, else -1). No PendingIntent, no owner
 *   package, no alarm content is read or sent.
 *
 * What this is for: the agent learns "an alarm changed" without polling, then
 * reads whatever it needs through the existing VirtualDisplay channel.
 * What it is NOT: it does not read, change, or cancel any alarm.
 *
 * Install is best-effort per method: a missing class/method on this ROM
 * (e.g. OEM moved AlarmManagerService) logs one light E04 and the bridge
 * continues with zero hooks — VirtualDisplay fallback, no crash.
 * Every callback body is try/catch(Throwable)-wrapped and runs the original
 * method FIRST via chain.proceed(); the event is posted only afterwards.
 */
object SystemHooks {

    /** Candidate class names, in order (AOSP first, older/alternate layout second). */
    private val ALARM_SERVICE_CLASSES = listOf(
        "com.android.server.AlarmManagerService",
        "com.android.server.alarm.AlarmManagerService",
    )

    /**
     * Installs the system_server hooks. Returns the number of hooks installed
     * (0 when the class/method is absent on this ROM — not an error, just
     * "nothing to observe here"). Never throws.
     */
    fun install(iface: XposedInterface, classLoader: ClassLoader): Int {
        var installed = 0
        for (className in ALARM_SERVICE_CLASSES) {
            try {
                val cls = Class.forName(className, false, classLoader)
                for (method in cls.declaredMethods) {
                    if (method.name != "setImpl") continue
                    try {
                        iface.hook(method)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept { chain ->
                                // Original logic ALWAYS runs first; we only observe afterwards.
                                val result = chain.proceed()
                                try {
                                    if (!BridgeGate.isSystemServerEnabled()) return@intercept result
                                    val trigger = try {
                                        chain.getArg(1) as? Long ?: -1L
                                    } catch (t: Throwable) {
                                        -1L
                                    }
                                    BridgeChannel.post("alarm_set", "system_server", trigger.toString())
                                } catch (t: Throwable) {
                                    // E05: swallow — never break AlarmManagerService.
                                }
                                result
                            }
                        installed++
                    } catch (t: Throwable) {
                        try {
                            iface.log(Log.ERROR, BridgeGate.TAG, "${BridgeGate.E_INSTALL} setImpl")
                        } catch (ignored: Throwable) {
                        }
                    }
                }
                if (installed > 0) break // found the live class; do not try alternates
            } catch (t: Throwable) {
                // Class absent on this ROM — try the next candidate name.
                continue
            }
        }
        if (installed == 0) {
            try {
                iface.log(Log.ERROR, BridgeGate.TAG, "${BridgeGate.E_REFLECT} AlarmManagerService.setImpl")
            } catch (ignored: Throwable) {
            }
            BridgeChannel.postError(BridgeGate.E_REFLECT, "system_server")
        } else {
            BridgeChannel.postHello(installed, "system_server")
        }
        return installed
    }
}
