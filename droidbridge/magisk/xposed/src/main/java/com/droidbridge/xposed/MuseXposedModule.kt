package com.droidbridge.xposed

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * LSPosed Modern API 102 entry point (declared in META-INF/xposed/java_init.list).
 *
 * Lifecycle (API 102):
 * - [onSystemServerStarting] is called in system_server INSTEAD OF the first
 *   phase of onPackageLoaded (per libxposed docs). The task brief calls this
 *   "onSystemServerLoaded"; in API 102 the real callback name is
 *   onSystemServerStarting — there is no onSystemServerLoaded in the 102
 *   interface. If the pinned 102.0.0 AAR still exposes onSystemServerLoaded,
 *   add that override too (see BUILD-WIRING.md, "API drift").
 * - [onPackageLoaded] is called for every in-scope app process.
 *
 * Constructor: API 102 modules are constructed no-arg and the framework
 * attaches the XposedInterface itself (attachFramework). A secondary
 * (XposedInterface, ModuleLoadedParam) constructor is kept so the class also
 * loads under the older 101-style construction; it only records the params
 * for diagnostics. If 102.0.0's XposedModule has no no-arg super constructor,
 * compilation will fail loudly here — the one-line fix is in BUILD-WIRING.md.
 *
 * Safety contract:
 * - If the LSPosed scope was not granted, this class is simply never loaded
 *   into that process — nothing to do, VirtualDisplay carries on.
 * - If the master flag is off, no hook is installed and no event is sent.
 * - Every callback body is wrapped in try/catch(Throwable): a failure logs one
 *   light error code (E01–E05) and the process continues untouched.
 * - No legacy API anywhere: no de.robv.*, no XposedBridge, no XC_MethodHook,
 *   no IXposedHookLoadPackage, no assets/xposed_init.
 */
class MuseXposedModule : XposedModule {

    constructor() : super()

    @Suppress("unused") // 101-style construction path; params kept for diagnostics only.
    constructor(
        base: XposedInterface,
        param: XposedModuleInterface.ModuleLoadedParam,
    ) : this() {
        storedBase = base
        storedProcess = try {
            param.processName
        } catch (t: Throwable) {
            null
        }
    }

    @Volatile
    private var storedBase: XposedInterface? = null

    @Volatile
    private var storedProcess: String? = null

    private fun logError(code: String, msg: String) {
        try {
            log(Log.ERROR, BridgeGate.TAG, "$code $msg")
        } catch (t: Throwable) {
            // Logging itself must never throw into the host process.
        }
    }

    // Called in system_server when it is ready to start critical services.
    // (API 102 name; see class doc for the onSystemServerLoaded mapping.)
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        try {
            if (!BridgeGate.isSystemServerEnabled()) return // fused off: install nothing
            val installed = SystemHooks.install(this, param.classLoader)
            if (installed > 0) {
                log(Log.INFO, BridgeGate.TAG, "system hooks installed=$installed")
            }
        } catch (t: Throwable) {
            logError(BridgeGate.E_CALLBACK, "system-server start failed")
        }
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        try {
            val pkg = try {
                param.packageName
            } catch (t: Throwable) {
                return
            }
            // Own app is never hooked by the modern API; system_server is
            // handled by onSystemServerStarting, not here.
            if (pkg == BridgeGate.PKG_SELF || pkg == "android") return
            if (!BridgeGate.isTargetEnabled(pkg)) return // not in allow-list or flag off
            val cl = try {
                param.defaultClassLoader
            } catch (t: Throwable) {
                return
            }
            val installed = AppHooks.install(this, cl, pkg)
            if (installed > 0) {
                log(Log.INFO, BridgeGate.TAG, "app hooks installed=$installed pkg=$pkg")
            }
        } catch (t: Throwable) {
            logError(BridgeGate.E_CALLBACK, "package load failed")
        }
    }
}
