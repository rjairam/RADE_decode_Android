// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

data class FlexRadio(
    val host: String,
    val port: Int,
    val model: String,
    val serial: String,
    val nickname: String
)

/** Passively listen for SmartSDR VITA-49 advertisements on the local LAN.
 * https://github.com/flexradio/smartsdr-api-docs/wiki/Discovery-protocol */
object FlexDiscovery {
    suspend fun discover(timeoutMs: Int = 3500): List<FlexRadio> = withContext(Dispatchers.IO) {
        val radios = linkedMapOf<String, FlexRadio>()
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(4992))
            val buffer = ByteArray(4096)
            val packet = DatagramPacket(buffer, buffer.size)
            val end = System.nanoTime() + timeoutMs * 1_000_000L
            while (true) {
                ensureActive()
                val remainingMs = (end - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0L) break
                socket.soTimeout = minOf(remainingMs, 250L).toInt()
                packet.length = buffer.size
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val source = packet.address.hostAddress ?: continue
                parse(buffer, packet.length, source)?.let { radios[it.serial] = it }
            }
        }
        radios.values.toList()
    }

    internal fun parse(data: ByteArray, size: Int, source: String): FlexRadio? {
        if (size !in 29..data.size) return null
        val buf = ByteBuffer.wrap(data, 0, size)
        val header = buf.int
        val bytes = (header and 0xffff) * 4
        if (header ushr 27 != 7 || bytes !in 29..size) return null
        if (buf.int != 0x800 || buf.int and 0xffffff != 0x001c2d || buf.int != 0x534cffff) return null
        val fields = String(data, 28, bytes - 28, Charsets.UTF_8).substringBefore('\u0000').flexFields()
        val model = fields["model"]?.takeIf { it.isNotBlank() } ?: return null
        val serial = fields["serial"]?.takeIf { it.isNotBlank() } ?: return null
        val port = (fields["port"] ?: "4992").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        // Never follow an address embedded by an unrelated advertisement.
        if (fields["ip"]?.let { it != source } == true) return null
        val name = fields["nickname"] ?: fields["name"] ?: ""
        return FlexRadio(source, port, model, serial, name.replace('_', ' ').replace('\u007f', ' '))
    }
}
