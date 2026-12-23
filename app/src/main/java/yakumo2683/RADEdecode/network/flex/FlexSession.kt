// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.*
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.NetworkAudioRig
import yakumo2683.RADEdecode.network.RigController.RigState
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket

/** One connection attempt, never reused across a disconnect or change of radio. */
internal data class FlexSettings(
    val host: String,
    val port: Int = 4992,
    val daxChannel: Int = 1,
    val sliceIndex: Int? = null,
    val enableTx: Boolean = false,
    val smartLinkSerial: String? = null,
    val certificateSha256: String = "",
    val initialHz: Long = 14_236_000L,
    val radeV2: Boolean = false
) {
    init {
        require(port in 1..65535 && daxChannel in 1..8)
        require(sliceIndex == null || sliceIndex in 0..7)
        if (smartLinkSerial == null) require(host.isNotBlank())
        else require(smartLinkSerial.isNotBlank() && certificateSha256.matches(Regex("[0-9a-fA-F]{64}")))
    }
}

internal class FlexSession(
    private val config: FlexSettings,
    private val lanUdpPort: Int = 4991
) : NetworkAudioRig {
    private val failure = CompletableDeferred<String>()
    private val meters = if (config.enableTx) FlexTxMeters() else null
    @Volatile private var control: FlexControl? = null
    @Volatile private var audio: FlexDax? = null
    @Volatile private var keyedAt: Long? = null
    @Volatile private var canTransmit = false
    @Volatile var sliceIndex: Int? = null
        private set
    override val audioRate = FlexDax.AUDIO_RATE
    override val txFrameSamples = FlexDax.TX_FRAME_SAMPLES
    override val isConnected get() = control != null && !failure.isCompleted
    override val audioLinkUp get() = audio?.audioLinkUp == true
    val standalone get() = config.sliceIndex == null
    fun txMeters(): TxMeters {
        val start = keyedAt
        if (start == null || !isConnected || control?.state?.value?.ptt != true) return TxMeters()
        return meters?.snapshot(start, System.nanoTime()) ?: TxMeters()
    }
    val txReady get() = isConnected && audioLinkUp && canTransmit && keyedAt == null && control?.txReady == true
    override var onAudioPcm: ((ShortArray) -> Unit)?
        get() = audio?.onAudioPcm
        set(value) { audio?.onAudioPcm = value }

    /** The caller owns this job. Cancellation always unwinds both transports. */
    suspend fun run(onState: suspend (RigState) -> Unit): Nothing = withContext(Dispatchers.IO) {
        val remote = config.smartLinkSerial?.let { SmartLink.connect(it, config.certificateSha256) }
        (remote?.socket ?: Socket()).use { socket ->
            ensureActive()
            if (remote == null) socket.connect(InetSocketAddress(config.host, config.port), 5000)
            val udpPeer = InetSocketAddress(socket.inetAddress, remote?.udpPort ?: lanUdpPort)
            DatagramSocket().use { udp ->
                val client = FlexControl(socket, config.radeV2) { failure.complete(it) }
                val dax = FlexDax(udp, udpPeer, remote != null) { failure.complete(it) }
                try {
                    val streams = client.start(
                        udpPort = udp.localPort, daxChannel = config.daxChannel,
                        sliceIndex = config.sliceIndex, wanHandle = remote?.wanHandle,
                        initialHz = config.initialHz, enableTx = config.enableTx, onWanHandle = dax::registerWan
                    )
                    ensureActive()
                    sliceIndex = streams.sliceIndex
                    dax.start(streams.rxId, streams.txId, streams.clientHandle, meters)
                    audio = dax
                    canTransmit = config.enableTx && streams.txId != null
                    control = client
                    coroutineScope {
                        if (meters != null) launch { client.subscribeTxMeters(meters) }
                        launch { client.state.collect { if (it.connected) onState(it) } }
                        launch {
                            // DAX RX and radio control are independent. A silent receiver
                            // leaves tuning available but cannot pass the txReady gate.
                            while (isActive) {
                                delay(500)
                                val now = System.nanoTime()
                                val since = keyedAt
                                if (since != null && now - since > 180_000_000_000L)
                                    failure.complete("Three-minute transmit limit reached. Check the radio before reconnecting.")
                            }
                        }
                        throw IOException(failure.await())
                    }
                } finally {
                    canTransmit = false
                    control = null
                    dax.onAudioPcm = null
                    audio = null
                    withContext(NonCancellable) {
                        // Also releases MOX if the key acknowledgement was in flight.
                        try { client.shutdown() } finally { dax.close() }
                    }
                }
            }
        }
    }

    suspend fun tune(hz: Long, mode: DigitalMode = DigitalMode.automatic(hz, config.radeV2)): Boolean =
        keyedAt == null && control?.tune(hz, mode) == true

    suspend fun setMode(mode: DigitalMode): Boolean =
        keyedAt == null && control?.setMode(mode) == true

    suspend fun setPower(level: Int): Boolean =
        canTransmit && isConnected && control?.setPower(level) == true

    suspend fun setPtt(on: Boolean): Boolean {
        val client = control ?: return false
        if (on && !txReady) return false
        if (!on) keyedAt = null
        val ok = try {
            client.setPtt(on)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (on && ok && control === client && isConnected) {
            keyedAt = System.nanoTime()
            return true
        }
        if (!on && !ok) failure.complete("PTT release was not confirmed. Check the radio immediately.")
        return !on && ok
    }

    override fun sendAudioFrame(pcm: ShortArray) {
        if (keyedAt == null || !isConnected) return
        try {
            audio?.sendAudioFrame(pcm)
        } catch (_: Exception) {
            failure.complete("DAX transmit audio failed. Check the radio before reconnecting.")
        }
    }
}
