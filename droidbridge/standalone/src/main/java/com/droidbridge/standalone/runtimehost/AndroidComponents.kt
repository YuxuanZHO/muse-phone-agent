package com.droidbridge.standalone.runtimehost

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot, package-replacement, time and timezone broadcasts only reload the owner/store and
 * reconcile the APK-hosted alarm from canonical due truth (S-LIFE-004); no tool side effect runs.
 */
class RuntimeReconcileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        deliverAutomationWake(context, goAsync(), "automation_reconcile")
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}

/**
 * The Shizuku user service's keep-alive wake: it runs as shell, which may send this broadcast but
 * may not start the non-exported Runtime service itself. The App is on the device-idle allowlist
 * by then, which is what admits the foreground-service start from the background.
 */
class KeepAliveWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DroidBridgeService.ACTION_KEEPALIVE_WAKE) return
        val started = runCatching {
            context.startForegroundService(
                Intent(context, DroidBridgeService::class.java).setAction(DroidBridgeService.ACTION_KEEPALIVE_WAKE),
            )
        }
        if (started.isFailure) NativeRuntime.nativeRecordHostFault("FGS_START_REJECTED", "keepalive_wake")
    }
}

/** The admitted wake trigger of the single APK exact alarm (S-LIFE-003). */
class ExactAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        deliverAutomationWake(context, goAsync(), "automation_exact_alarm")
    }
}

/**
 * Holds the broadcast only through bounded admission and re-arm: the keeper service is started
 * so admitted work keeps its Runtime process, then the scheduler rescans. A failure is recorded
 * instead of being dropped with the broadcast.
 */
private fun deliverAutomationWake(
    context: Context,
    pending: BroadcastReceiver.PendingResult,
    phase: String,
) {
    try {
        val keeper = runCatching {
            context.startForegroundService(
                Intent(context, DroidBridgeService::class.java)
                    .setAction(DroidBridgeService.ACTION_AUTOMATION_WAKE)
                    .putExtra(DroidBridgeService.EXTRA_AUTOMATION_PHASE, phase),
            )
        }
        if (keeper.isFailure) {
            NativeRuntime.nativeRecordHostFault("FGS_START_REJECTED", phase)
        }
    } finally {
        pending.finish()
    }
}
