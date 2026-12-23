// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

internal fun String.flexFields(): Map<String, String> = split(' ').mapNotNull {
    val delimiter = it.indexOf('=')
    if (delimiter < 1) null else it.substring(0, delimiter).lowercase() to it.substring(delimiter + 1)
}.toMap()

/** SmartSDR handles and stream IDs are hex, with or without the 0x prefix. */
internal fun String.flexId(): Int? =
    removePrefix("0x").removePrefix("0X").toUIntOrNull(16)?.toInt()

internal fun Int.flexHex(): String = "0x" + toUInt().toString(16).padStart(8, '0')

internal class RadioRefusal(val code: UInt, action: String) :
    IOException("FlexRadio rejected $action (0x" + code.toString(16) + ")")

/**
 * A single SmartSDR control connection. Only the reader consumes the socket, so
 * status changes, command replies and heartbeats can arrive in any order.
 * Never include command arguments in errors (the WAN handle is a credential).
 */
internal class FlexWire(
    private val socket: Socket,
    private val status: (String) -> Unit,
    private val failed: (String) -> Unit
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val hello = CompletableDeferred<Int>()
    private var sequence = 0
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val output = Any()
    @Volatile private var closed = false

    suspend fun open(wanHandle: String?): Int {
        socket.tcpNoDelay = true
        socket.soTimeout = 12_000
        scope.launch {
            try {
                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val line = StringBuilder()
                while (isActive) {
                    when (val ch = reader.read()) {
                        -1 -> throw IOException("FlexRadio closed the control connection")
                        13 -> Unit
                        10 -> {
                            process(line.toString())
                            line.setLength(0)
                        }
                        else -> {
                            if (line.length >= 65536) throw IOException("Oversized FlexRadio reply")
                            line.append(ch.toChar())
                        }
                    }
                }
            } catch (e: Exception) {
                if (!closed) failed(e.message ?: "FlexRadio read failed")
            }
        }
        if (wanHandle != null) {
            require(wanHandle.matches(Regex("[A-Za-z0-9_.+/=-]{1,512}"))) { "Invalid SmartLink handle" }
            command("wan validate handle=$wanHandle")
        }
        val handle = withTimeoutOrNull(5_000) { hello.await() }
            ?: throw IOException("No FlexRadio client handle")
        command("keepalive enable")
        scope.launch {
            try {
                while (isActive) {
                    delay(1_000)
                    command("ping")
                }
            } catch (e: Exception) {
                if (!closed) failed(e.message ?: "FlexRadio heartbeat failed")
            }
        }
        return handle
    }

    private fun process(line: String) {
        when (line.firstOrNull()) {
            'H' -> line.drop(1).flexId()?.takeIf { it != 0 }?.let { hello.complete(it) }
            'S' -> status(line.substringAfter('|', ""))
            'R' -> {
                val seq = line.substringBefore('|').drop(1).toIntOrNull() ?: return
                pending.remove(seq)?.complete(line.substringAfter('|'))
            }
        }
    }

    private fun send(seq: Int, text: String) {
        socket.getOutputStream().write("C$seq|$text\n".toByteArray(Charsets.UTF_8))
    }

    suspend fun command(text: String, timeoutMs: Long = 4000, allowed: () -> Boolean = { true }): String {
        val action = text.substringBefore(' ')
        val response = CompletableDeferred<String>()
        val id = synchronized(output) {
            if (closed || !allowed()) throw IOException("FlexRadio command cancelled")
            val seq = ++sequence
            pending[seq] = response
            try {
                send(seq, text)
            } catch (e: IOException) {
                pending.remove(seq)
                throw e
            }
            seq
        }
        val line = try {
            withTimeoutOrNull(timeoutMs) { response.await() }
                ?: throw IOException("FlexRadio $action timed out")
        } finally {
            pending.remove(id)
        }
        val code = line.substringBefore('|').toUIntOrNull(16)
            ?: throw IOException("Invalid FlexRadio $action reply")
        if (code != 0u) throw RadioRefusal(code, action)
        return line.substringAfter('|', "").substringBefore('|').trim()
    }

    /** Close serializes with sends. No delayed key-on can follow our final key-off. */
    suspend fun close(cleanup: List<String>) {
        if (closed) return
        // Bound a blocked socket write even if the peer stopped reading.
        scope.launch { delay(1500); runCatching { socket.close() } }
        val receipt = CompletableDeferred<String>()
        synchronized(output) {
            if (closed) return
            closed = true
            if (cleanup.isNotEmpty()) runCatching {
                val final = cleanup.joinToString("") { "C${++sequence}|$it\n" }
                pending[sequence] = receipt
                socket.getOutputStream().write(final.toByteArray(Charsets.UTF_8))
            }
        }
        // Closing with unread replies can reset the connection before the
        // radio sees the last cleanup commands. Drain through the last reply.
        if (cleanup.isNotEmpty()) withTimeoutOrNull(750) { receipt.await() }
        runCatching { socket.close() }
        val error = IOException("FlexRadio disconnected")
        hello.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        scope.cancel()
    }
}
