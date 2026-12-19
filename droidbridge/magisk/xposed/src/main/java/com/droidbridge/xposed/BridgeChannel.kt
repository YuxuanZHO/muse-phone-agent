package com.droidbridge.xposed

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue

/**
 * Cross-process channel: hooked host process -> agent app.
 *
 * Choice: AF_LOCAL abstract-namespace socket (NOT TCP/IP, NOT the network).
 * The agent app hosts `LocalServerSocket("muse-xposed-bridge")` via the new
 * app-side file XposedBridgeListener.kt — the same pattern the project already
 * uses in DaemonConnection.kt (app listens, the other side connects).
 *
 * Why not ContentProvider / Remote Preferences: a provider call from
 * system_server would wake/start the app process and needs export + permission
 * plumbing; Remote Preferences needs io.github.libxposed:service, which is
 * not in the offline Gradle cache either. A socket event is fire-and-forget
 * and loss is harmless: the VirtualDisplay channel remains the source of
 * truth; hook events are only an early "something happened" trigger.
 *
 * Cost control (red lines):
 * - Hook callbacks NEVER touch the socket: they only do a non-blocking
 *   [ArrayBlockingQueue.offer] (drops when full, no blocking, no allocation
 *   beyond one short String).
 * - Exactly ONE daemon sender thread per host process, started lazily on the
 *   first event and only while the master switch is on. No thread pools.
 * - One short connection per event, 200 ms connect timeout, no read, close
 *   immediately. Event lines are <= 200 chars, newline-terminated UTF-8 JSON
 *   with no content payloads (type + process + small detail only).
 * - Every failure is swallowed here and counted; the only log is a single
 *   light E02 code per process (logged by the caller), never a stack trace.
 */
object BridgeChannel {

    private const val MAX_QUEUE = 16
    private const val CONNECT_TIMEOUT_MS = 200
    private const val MAX_LINE_CHARS = 200

    private val queue = ArrayBlockingQueue<String>(MAX_QUEUE)

    @Volatile
    private var senderStarted = false

    @Volatile
    private var sendFailures: Long = 0L

    @Volatile
    private var dropped: Long = 0L

    /** Number of failed sends (for the hello payload / diagnostics only). */
    fun sendFailures(): Long = sendFailures

    /** Number of events dropped because the queue was full. */
    fun dropped(): Long = dropped

    /**
     * Fire-and-forget event. Returns false when the bridge is fused off or
     * the queue is full. Never blocks, never throws.
     * [detail] must already be sanitized (short, no PII) by the caller.
     */
    fun post(type: String, process: String, detail: String): Boolean {
        try {
            if (!BridgeGate.isMasterEnabled()) return false
            ensureSender()
            val line = buildLine(type, process, sanitize(detail))
            if (!queue.offer(line)) {
                dropped++
                return false
            }
            return true
        } catch (t: Throwable) {
            return false
        }
    }

    /** Sent once per process after hooks are installed (lets the agent show `active`). */
    fun postHello(hooksInstalled: Int, process: String): Boolean =
        post("hello", process, "hooks=$hooksInstalled")

    /** Sent when the module itself hits a light error (install/reflect), best-effort. */
    fun postError(code: String, process: String): Boolean =
        post("error", process, code)

    @Synchronized
    private fun ensureSender() {
        if (senderStarted) return
        senderStarted = true
        val t = Thread({ senderLoop() }, "muse-xposed-bridge")
        t.isDaemon = true
        t.start()
    }

    private fun senderLoop() {
        while (true) {
            val line: String = try {
                queue.take()
            } catch (t: Throwable) {
                return // interrupted: thread ends, bridge just stops sending
            }
            try {
                sendOnce(line)
            } catch (t: Throwable) {
                sendFailures++
                // Drop the event. Never retry, never log per-event (log spam in
                // system_server would be worse than a lost trigger).
            }
        }
    }

    @Throws(IOException::class)
    private fun sendOnce(line: String) {
        val socket = LocalSocket()
        try {
            socket.connect(
                LocalSocketAddress(BridgeGate.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT),
                CONNECT_TIMEOUT_MS,
            )
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            socket.outputStream.write(bytes)
            socket.outputStream.flush()
        } finally {
            try {
                socket.close()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun buildLine(type: String, process: String, detail: String): String {
        val line = """{"t":"$type","p":"${sanitize(process)}","ts":${System.currentTimeMillis()},"d":"$detail"}"""
        return if (line.length > MAX_LINE_CHARS) line.substring(0, MAX_LINE_CHARS) else line
    }

    /** Keep only safe chars; event details never carry content, names, or message text. */
    fun sanitize(raw: String): String {
        val sb = StringBuilder()
        for (c in raw.take(64)) {
            sb.append(if (c.isLetterOrDigit() || c == '.' || c == '_' || c == '-' || c == ':' || c == '=') c else '_')
        }
        return sb.toString()
    }
}
