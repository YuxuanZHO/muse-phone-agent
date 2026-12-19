package com.droidbridge.root

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Log

/**
 * App-side listener for the LSPosed bridge (Module 3).
 *
 * Listens on the abstract-namespace local socket "muse-xposed-bridge" — the
 * same pattern DaemonConnection.kt already uses (app listens, the other side
 * connects). Hooked processes (system_server, named apps) connect, send ONE
 * short line of JSON, and disconnect. No TCP/IP, no network.
 *
 * WIRING (packaging time, coordinator — RootApplication.kt is chmod-444 locked,
 * do NOT edit it in a side task): add ONE line in RootApplication.onCreate():
 *     XposedBridgeListener.start(this)
 * See BUILD-WIRING.md for the exact step. Until then this file is inert.
 *
 * Threading: one daemon accept thread; each connection is handled inline with
 * a 1 s read timeout (events are tiny and rare — no thread pool, no queue).
 * Bind failure (e.g. already started) is logged once and swallowed: the
 * listener must never crash the app.
 */
object XposedBridgeListener {

    private const val TAG = "MuseXposed"
    private const val SOCKET_NAME = "muse-xposed-bridge"
    private const val MAX_LINE_BYTES = 512

    @Volatile
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        val t = Thread({ acceptLoop(appContext) }, "muse-xposed-bridge")
        t.isDaemon = true
        t.start()
    }

    private fun acceptLoop(appContext: Context) {
        val server: LocalServerSocket = try {
            LocalServerSocket(SOCKET_NAME)
        } catch (t: Throwable) {
            try {
                Log.e(TAG, "bridge listener bind failed")
            } catch (ignored: Throwable) {
            }
            return
        }
        while (true) {
            val socket: LocalSocket = try {
                server.accept()
            } catch (t: Throwable) {
                continue
            }
            try {
                handle(socket, appContext)
            } catch (t: Throwable) {
                // One bad connection must not kill the accept loop.
            } finally {
                try {
                    socket.close()
                } catch (ignored: Throwable) {
                }
            }
        }
    }

    private fun handle(socket: LocalSocket, appContext: Context) {
        try {
            socket.soTimeout = 1_000
        } catch (ignored: Throwable) {
        }
        val buf = ByteArray(MAX_LINE_BYTES)
        val input = socket.inputStream
        var len = 0
        while (len < MAX_LINE_BYTES) {
            val b = try {
                input.read()
            } catch (t: Throwable) {
                break
            }
            if (b < 0 || b == '\n'.code) break
            buf[len++] = b.toByte()
        }
        if (len <= 0) return
        val line = String(buf, 0, len, Charsets.UTF_8)
        val type = field(line, "t")
        val process = field(line, "p").ifEmpty { "?" }
        when (type) {
            "hello" -> {
                val hooks = field(line, "d").substringAfter("hooks=", "").toIntOrNull() ?: 0
                XposedBridgeStatusStore.recordHello(appContext, hooks, process)
            }
            "error" -> XposedBridgeStatusStore.recordError(appContext, field(line, "d"), process)
            "alarm_set", "fg" -> XposedBridgeStatusStore.recordEvent(appContext, process)
            else -> {
                // Unknown event type: ignore. Never crash on module input.
            }
        }
    }

    /** Minimal hand parser for {"t":"...","p":"...","ts":...,"d":"..."} — no new dependency. */
    private fun field(line: String, key: String): String {
        val needle = "\"$key\":\""
        val start = line.indexOf(needle)
        if (start < 0) return ""
        val from = start + needle.length
        val end = line.indexOf('"', from)
        if (end < 0) return ""
        return line.substring(from, end)
    }
}
