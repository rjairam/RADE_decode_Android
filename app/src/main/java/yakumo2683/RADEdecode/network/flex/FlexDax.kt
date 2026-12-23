// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.locks.LockSupport

/**
 * One UDP socket for SmartSDR DAX. Its bound port is advertised on the LAN
 * control channel, or registered directly with the remote radio for SmartLink.
 * Keep it bound through both RX and TX so the NAT mapping survives key-up.
 *
 * Wire references:
 * https://github.com/flexradio/smartsdr-api-docs/wiki/TCPIP-stream
 * https://www.dxlabsuite.com/commander/SmartLink%20API%20Guide.pdf (part 2)
 * https://github.com/aethersdr/AetherSDR/pull/6491 (SmartSDR 4.x keepalive)
 * https://github.com/kc2g-flex-tools/nDAX (DAX IF class and packet sizes)
 */
internal class FlexDax(
    private val socket: DatagramSocket,
    private val peer: InetSocketAddress,
    private val wan: Boolean = false,
    private val onFailure: (String) -> Unit = {}
) : Closeable {
    companion object {
        const val AUDIO_RATE = 24_000
        // The native interpolator consumes whole 8 kHz samples. A 16 ms
        // pump tick produces exactly three DAX packets with no partial tail.
        const val TX_FRAME_SAMPLES = 3 * DaxVita.SAMPLES
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var registered = false
    private var started = false
    private var txSequence = 0
    @Volatile private var txStream: Int? = null
    @Volatile private var lastRxNs = 0L
    val audioLinkUp: Boolean
        get() = scope.isActive && lastRxNs != 0L && System.nanoTime() - lastRxNs < 2_000_000_000L

    // Detaching the callback waits for the final feed into the native engine.
    @get:Synchronized @set:Synchronized
    var onAudioPcm: ((ShortArray) -> Unit)? = null

    /** Called on IO after WAN validation, before asking for the DAX streams. */
    fun registerWan(clientHandle: Int) {
        if (!wan || registered) return
        val handle = "0x" + clientHandle.toUInt().toString(16).uppercase().padStart(8, '0')
        val register = "client udp_register handle=$handle".toByteArray(Charsets.US_ASCII)
        send(register)
        registered = true
        scope.launch {
            try {
                while (isActive) {
                    // SmartSDR 4.x renews the mapping with the registration
                    // itself. Once confirmed, maintain it even while keyed.
                    delay(if (lastRxNs == 0L) 50L else 5_000L)
                    if (isActive) send(register)
                }
            } catch (_: IOException) {
                if (isActive) onFailure("SmartLink UDP registration failed.")
            }
        }
    }

    fun start(rxId: Int, txId: Int?, clientHandle: Int, meters: FlexTxMeters? = null) {
        check(!started && scope.isActive)
        registerWan(clientHandle)
        started = true
        txStream = txId
        scope.launch {
            val buffer = ByteArray(8192)
            val packet = DatagramPacket(buffer, buffer.size)
            val receiver = DaxReceiver { pcm ->
                lastRxNs = System.nanoTime()
                synchronized(this@FlexDax) { onAudioPcm?.invoke(pcm) }
            }
            try {
                while (isActive) {
                    packet.length = buffer.size
                    socket.receive(packet)
                    if (packet.address != peer.address) continue
                    // Some 8000 radios send VITA from 4993 while accepting
                    // client data on 4991. A WAN NAT may also remap the port.
                    if (!wan && packet.port != peer.port && packet.port != 4993) continue
                    val frame = DaxVita.decode(buffer, packet.length, rxId)
                    if (frame != null) receiver.receive(frame, System.nanoTime())
                    else meters?.receive(buffer, packet.length, System.nanoTime())
                }
            } catch (_: Exception) {
                if (isActive) onFailure("DAX receive stream failed.")
            }
        }
    }

    /** AudioService clocks whole frames. Space the datagrams within that
     *  frame to avoid sending a burst into the radio's playout buffer. */
    fun sendAudioFrame(pcm: ShortArray) {
        val id = txStream ?: return
        require(pcm.size == TX_FRAME_SAMPLES)
        val start = System.nanoTime()
        for (offset in pcm.indices step DaxVita.SAMPLES) {
            val target = start + offset * 1_000_000_000L / AUDIO_RATE
            val wait = target - System.nanoTime()
            if (wait > 0) LockSupport.parkNanos(wait)
            if (!scope.isActive) return
            send(DaxVita.encode(id, txSequence++, pcm, offset))
        }
    }

    private fun send(bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size, peer))
    }

    override fun close() {
        txStream = null
        scope.cancel()
        socket.close()
        onAudioPcm = null
    }
}
