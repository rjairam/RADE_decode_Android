// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.RigController.RigState
import java.io.IOException
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class FlexStreams(val rxId: Int, val txId: Int?, val clientHandle: Int, val sliceIndex: Int)

/**
 * One SmartSDR v3+ session. A standalone client owns its GUI resources. An
 * attachment only follows an explicitly selected numeric slice, binding to
 * that station's client ID. It never moves another station's DAX or TX flag.
 * https://github.com/flexradio/smartsdr-api-docs/wiki
 */
internal class FlexControl(
    socket: Socket,
    private val radeV2: Boolean = false,
    private val onLost: (String) -> Unit = {}
) {
    private val current = MutableStateFlow(RigState(host = socket.inetAddress.hostAddress.orEmpty(), port = socket.port))
    val state = current.asStateFlow()
    private val wire = FlexWire(socket, ::onStatus, ::fail)
    private val observed = MutableStateFlow(FlexStatus())
    private val operation = Mutex()
    private val pttEpoch = AtomicLong()
    private val stopping = AtomicBoolean(false)
    private val stopped = CompletableDeferred<Unit>()
    private val socketScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var handle = 0
    @Volatile private var station = 0
    @Volatile private var slice = -1
    @Volatile private var channel = 0
    @Volatile private var created = false
    @Volatile private var rxStream: Int? = null
    @Volatile private var txStream: Int? = null
    @Volatile private var restoreMic = false
    @Volatile private var legacyTx = false
    @Volatile private var keyed = false
    @Volatile private var confirmed = false
    @Volatile private var pendingPower: Int? = null
    @Volatile private var powerError = ""
    @Volatile private var powerUnconfirmed = false

    suspend fun start(
        udpPort: Int,
        daxChannel: Int = 1,
        sliceIndex: Int? = null,
        wanHandle: String? = null,
        initialHz: Long = 14_236_000L,
        enableTx: Boolean = false,
        onWanHandle: (Int) -> Unit = {}
    ): FlexStreams = withContext(Dispatchers.IO) {
        require(daxChannel in 1..8 && udpPort in 1..65535)
        require(sliceIndex == null || sliceIndex in 0..7)
        require(initialHz > 0)
        check(handle == 0 && !stopping.get())
        try {
            channel = daxChannel
            handle = wire.open(wanHandle)
            if (wanHandle != null) onWanHandle(handle)
            if (sliceIndex == null) wire.command("client gui")
            optional("client program RADE")
            if (sliceIndex == null) optional("client station RADE")
            optional("client set enforce_network_mtu=1 network_mtu=1200")
            if (wanHandle == null) wire.command("client udpport $udpPort")
            optional("client set send_reduced_bw_dax=true")
            if (sliceIndex != null) wire.command("sub client all")
            wire.command("sub slice all")
            wire.command("sub radio all")
            if (sliceIndex == null) standalone(initialHz) else attach(sliceIndex)
            wire.command("sub tx all")
            optional("sub stream all")
            waitFor("Slice $slice must use DAX RX $channel") { it.matchesSlice() }
            rxStream = createStream("dax_rx", " dax_channel=$channel")
            optional("audio stream " + rxStream!!.flexHex() + " slice $slice gain 50")
            if (enableTx) configureTx()
            check(!stopping.get() && observed.value.matchesSlice()) { "FlexRadio slice changed during setup" }
            current.update { it.copy(connected = true) }
            publish(observed.value)
            FlexStreams(rxStream!!, txStream, handle, slice)
        } catch (e: Exception) {
            shutdown()
            throw e
        }
    }

    private suspend fun optional(text: String) {
        try { wire.command(text) } catch (_: RadioRefusal) {
            // Older firmware does not understand every preference/subscription.
        }
    }

    /** Optional telemetry. An unsupported meter must not tear down DAX or PTT. */
    suspend fun subscribeTxMeters(meters: FlexTxMeters) {
        if (txStream == null || stopping.get()) return
        val list = try {
            wire.command("meter list")
        } catch (_: IOException) {
            return
        }
        for (id in meters.configure(list)) {
            try {
                wire.command("sub meter $id", allowed = { !stopping.get() })
            } catch (_: IOException) {
                // The other meter may still work.
            }
        }
    }

    private suspend fun waitFor(error: String, duration: Long = 2500, test: (FlexStatus) -> Boolean): FlexStatus {
        return withTimeoutOrNull(duration) { observed.first { stopping.get() || test(it) } }
            ?.takeUnless { stopping.get() } ?: throw IOException(error)
    }

    private fun mhz(hz: Long) = String.format(Locale.US, "%.6f", hz / 1e6)

    private suspend fun standalone(hz: Long) {
        station = handle
        // Use the subscription snapshot, including any slices the radio has
        // restored to this session. Do not adopt another GUI's active slice.
        val occupied = wire.command("slice list").split(' ').mapNotNull { it.toIntOrNull() }
        val existing = waitFor("Missing FlexRadio slice inventory") { status ->
            occupied.all { status.slices[it]?.owner != null }
        }.slices.filterValues { it.owner == handle }
        val restored = existing.entries.firstOrNull { it.value.active } ?: existing.entries.firstOrNull()
        if (restored == null) {
            slice = wire.command("slice create freq=" + mhz(hz) + " mode=" + DigitalMode.automatic(hz, radeV2).name)
                .toIntOrNull() ?: throw IOException("Invalid new slice index")
            created = true
        } else slice = restored.key
        val own = waitFor("No status for own FlexRadio slice") {
            it.slices[slice]?.let { s -> s.owner == handle && s.hz > 0 } == true
        }.slices.getValue(slice)
        check(observed.value.slices.none { (id, s) -> id != slice && s.dax == channel }) {
            "DAX RX $channel is already in use. Choose another channel."
        }
        // SmartSDR restores the band's previous frequency even after a successful
        // slice create. Apply the requested dial only to this GUI's own slice.
        if (own.hz != hz) {
            try {
                tuneFrequency(hz)
            } catch (e: RadioRefusal) {
                current.update { it.copy(frequencyError = describeTuneFailure(e)) }
            }
        }
        val actual = observed.value.slices[slice] ?: throw IOException("FlexRadio slice disappeared")
        val initialMode = DigitalMode.automatic(actual.hz, radeV2)
        if (actual.mode != initialMode.name)
            wire.command("slice set $slice mode=$initialMode", allowed = ::mayChangeSlice)
        if (observed.value.slices[slice]?.dax != channel)
            wire.command("slice set $slice dax=$channel", allowed = ::mayChangeSlice)
        wire.command("sub slice all")
        waitFor("Radio did not confirm $initialMode on slice $slice") {
            it.slices[slice]?.let { s -> s.owner == station && s.mode == initialMode.name } == true
        }
    }

    private fun mayChangeSlice(): Boolean = !stopping.get() &&
        observed.value.slices[slice]?.owner == station &&
        observed.value.interlock !in setOf("TRANSMITTING", "PTT_REQUESTED", "UNKEY_REQUESTED")

    private fun describeTuneFailure(error: IOException) = when ((error as? RadioRefusal)?.code) {
        0x50000068u -> "Slice $slice is locked. Unlock it in SmartSDR before tuning."
        0x5000000cu -> "The requested frequency is outside the radio’s range."
        0x5000001du -> "The radio has insufficient resources for this frequency."
        else -> error.message.orEmpty()
    }

    private suspend fun tuneFrequency(hz: Long) {
        wire.command("slice tune $slice " + mhz(hz) + " autopan=1", allowed = ::mayChangeSlice)
        // The originator can get only R|0. Request a fresh snapshot before
        // choosing a sideband or displaying a successful frequency change.
        wire.command("sub slice all")
        waitFor("Radio did not confirm the requested frequency") {
            it.slices[slice]?.let { s -> s.owner == station && s.hz == hz } == true
        }
    }

    private suspend fun attach(index: Int) {
        slice = index
        val snapshot = waitFor("No SmartSDR station on radio slice $index") {
            it.slices[index]?.owner in it.clients.keys
        }
        station = checkNotNull(snapshot.slices[index]?.owner)
        val clientId = snapshot.clients.getValue(station)
        val bound = wire.command("client bind client_id=$clientId")
        check(bound.isEmpty() || bound.flexId() == station) { "SmartSDR station changed while binding" }
    }

    /** Some firmware supplies only a status, others reply directly with the hex ID. */
    private suspend fun createStream(type: String, options: String = ""): Int {
        val cmd = "stream create type=$type$options"
        val result = try {
            wire.command(cmd)
        } catch (e: RadioRefusal) {
            if (e.code != 0x50000064u) throw e
            delay(250) // the first WAN UDP registration may still be in flight
            wire.command(cmd)
        }
        val id = result.flexId()?.takeUnless { it == 0 }
        if (id != null) return id
        fun FlexStatus.match() = streams.entries.singleOrNull { (_, stream) ->
            stream.owner == handle && stream.type == type && (type != "dax_rx" || stream.channel == channel)
        }?.key
        return checkNotNull(waitFor("Missing $type stream ID") { it.match() != null }.match())
    }

    private suspend fun configureTx() {
        val before = waitFor("Missing FlexRadio TX source status") { it.daxSource != null }
        check(before.interlock !in setOf("TRANSMITTING", "PTT_REQUESTED", "UNKEY_REQUESTED")) {
            "FlexRadio transmitter is busy"
        }
        if (station == handle) {
            if (before.slices[slice]?.tx != true) wire.command("slice set $slice tx=1")
            if (before.daxSource == false) {
                restoreMic = true
                wire.command("transmit set dax=1")
            }
        }
        waitFor("Select slice $slice for TX and enable DAX TX on SmartSDR") {
            it.matchesSlice() && it.slices[slice]?.tx == true && it.daxSource == true
        }
        val id = createStream("dax_tx")
        txStream = id
        // A successful stream create is not a guarantee the radio selected its
        // audio. Modern firmware reports tx=0 when another stream is selected.
        // Request this stream explicitly. Only older radios need channel syntax.
        fun safe() = observed.value.run {
            matchesSlice() && slices[slice]?.tx == true && daxSource == true &&
                interlock !in setOf("TRANSMITTING", "PTT_REQUESTED", "UNKEY_REQUESTED") &&
                streams[id]?.owner?.let { it == handle } != false
        }
        try {
            wire.command("stream set " + id.flexHex() + " tx=1", allowed = ::safe)
        } catch (rejected: RadioRefusal) {
            if (rejected.code !in setOf(0x50000016u, 0x5000002cu, 0x5000002du) &&
                observed.value.streams[id]?.tx != true) throw rejected
            if (observed.value.streams[id]?.tx != true) {
                wire.command("dax audio set $channel slice=$slice tx=1", allowed = ::safe)
                legacyTx = true
            }
        }
        waitFor("FlexRadio did not grant DAX TX on this station") { it.hasTxStream() }
    }

    private fun FlexStatus.matchesSlice() = slices[slice]?.let {
        it.owner == station && it.hz > 0 && it.dax == channel
    } == true

    private fun FlexStatus.hasTxStream(): Boolean {
        val id = txStream ?: return false
        val stream = streams[id] ?: return legacyTx
        return stream.owner == handle && stream.type == "dax_tx" &&
            (stream.tx == true || (legacyTx && stream.tx == null))
    }

    private fun FlexStatus.txPathValid(): Boolean {
        val target = slices[slice] ?: return false
        return hasTxStream() && matchesSlice() && target.tx && !target.xit &&
            target.mode in setOf("DIGU", "DIGL", "USB", "LSB") && daxSource == true &&
            slices.none { (id, s) -> id != slice && s.owner == station && s.tx }
    }

    private fun FlexStatus.ownTx() =
        interlock == "TRANSMITTING" && (txOwner == station || txOwner == handle)

    private fun FlexStatus.canKey() =
        interlock == "READY" && txAllowed != false && txPathValid()

    val txReady: Boolean get() =
        !stopping.get() && state.value.connected && state.value.frequencyError.isEmpty() &&
            state.value.modeError.isEmpty() && pendingPower == null && !powerUnconfirmed &&
            !keyed && observed.value.canKey()

    private fun FlexStatus.canAdjustPower(): Boolean =
        !stopping.get() && powerAllowed && !tune && rfPower != null && (powerLimit ?: 0) > 0 &&
            txPathValid() && (if (keyed) confirmed && ownTx() else interlock == "READY")

    private fun publish(status: FlexStatus) {
        val target = status.slices[slice] ?: return
        val power = FlexPower(status.rfPower, status.powerLimit, status.canAdjustPower(), pendingPower, powerError)
        current.update { it.copy(freqHz = target.hz, mode = target.mode, ptt = keyed && status.ownTx(), flexPower = power) }
    }

    /**
     * Only an explicit operator action writes RF drive. Never hold the PTT mutex
     * waiting for a power reply: key-up must go through even on a slow link.
     * https://github.com/flexradio/smartsdr-api-docs/wiki/TCPIP-transmit
     */
    suspend fun setPower(level: Int): Boolean = withContext(Dispatchers.IO) {
        val ticket = pttEpoch.get()
        val before = operation.withLock {
            val status = observed.value
            if (!state.value.connected || !status.canAdjustPower() || pendingPower != null ||
                level !in 0..(status.powerLimit ?: -1)) return@withContext false
            if (status.rfPower == level && !powerUnconfirmed) return@withContext true
            pendingPower = level
            powerError = ""
            publish(status)
            status
        }
        var sentAtRevision: Long? = null
        var accepted = false
        try {
            wire.command("transmit set rfpower=$level") {
                val live = observed.value
                val safe = ticket == pttEpoch.get() && live.canAdjustPower() &&
                    live.slices[slice]?.hz == before.slices[slice]?.hz &&
                    live.rfPower == before.rfPower && level <= (live.powerLimit ?: -1)
                if (safe) sentAtRevision = live.powerRevision
                safe
            }
            accepted = true
            // Some radios acknowledge with R|0 only. Require fresh global status,
            // including an unchanged reported level when the radio clamps a request.
            val revision = checkNotNull(sentAtRevision)
            if (observed.value.powerRevision == revision) wire.command("sub tx all")
            val actual = waitFor("Missing RF power readback") {
                it.powerRevision > revision && it.rfPower != null
            }.rfPower
            powerUnconfirmed = false
            if (actual != level) powerError = "Radio reported $actual% instead of $level%."
            actual == level
        } catch (e: IOException) {
            val rejected = !accepted && e is RadioRefusal
            if (sentAtRevision != null && !rejected) powerUnconfirmed = true
            powerError = when {
                powerUnconfirmed -> "RF power unconfirmed. Set power again or reconnect before TX."
                rejected -> "Radio rejected the RF power change. Check the radio limits."
                else -> "Radio status changed. Check the settings and try again."
            }
            false
        } catch (e: CancellationException) {
            if (sentAtRevision != null) powerUnconfirmed = true
            throw e
        } finally {
            pendingPower = null
            publish(observed.value)
        }
    }

    private fun onStatus(message: String) {
        if (stopping.get()) return
        val old = observed.value
        val status = old.update(message)
        observed.value = status
        if (!state.value.connected || status == old) return
        val lostStream = listOfNotNull(rxStream, txStream).any { it in old.streams && it !in status.streams }
        when {
            !status.matchesSlice() -> fail("FlexRadio slice or DAX assignment changed")
            lostStream -> fail("FlexRadio removed the DAX stream")
            station != handle && station !in status.clients -> fail("SmartSDR station disconnected")
            keyed && !status.txPathValid() -> fail("FlexRadio TX routing changed")
            confirmed && !status.ownTx() -> fail("FlexRadio stopped transmitting")
            else -> publish(status)
        }
    }

    /** The radio can acknowledge a mode change without sending a status echo. */
    private suspend fun applyMode(mode: DigitalMode, expectedHz: Long? = null) {
        if (observed.value.slices[slice]?.mode != mode.name) {
            wire.command("slice set $slice mode=$mode") { mayChangeSlice() && observed.value.matchesSlice() }
            wire.command("sub slice all")
        }
        waitFor("Radio did not confirm $mode on slice $slice") { status ->
            status.matchesSlice() && status.slices[slice]?.let {
                it.mode == mode.name && (expectedHz == null || it.hz == expectedHz)
            } == true
        }
    }

    /** Manual sideband changes must never retune the dial or change DAX routing. */
    suspend fun setMode(mode: DigitalMode): Boolean = withContext(Dispatchers.IO) {
        operation.withLock {
            if (!state.value.connected || keyed || stopping.get() || pendingPower != null) return@withLock false
            try {
                if (!mayChangeSlice()) throw IOException("Radio is busy. Try switching mode again in receive.")
                applyMode(mode)
                // A mode-only acknowledgement does not resolve a failed frequency request.
                current.update { it.copy(modeError = "") }
                true
            } catch (e: IOException) {
                current.update { it.copy(modeError = describeTuneFailure(e)) }
                false
            }
        }
    }

    suspend fun tune(
        hz: Long, mode: DigitalMode = DigitalMode.automatic(hz, radeV2)
    ): Boolean = withContext(Dispatchers.IO) {
        operation.withLock {
            if (hz <= 0 || !state.value.connected || keyed || stopping.get() || pendingPower != null) return@withLock false
            try {
                tuneFrequency(hz)
                applyMode(mode, expectedHz = hz)
                // The active band's saved drive can change independently of tuning.
                if (txStream != null) optional("sub tx all")
                current.update { it.copy(frequencyError = "", modeError = "") }
                true
            } catch (e: IOException) {
                current.update { it.copy(frequencyError = describeTuneFailure(e)) }
                false
            }
        }
    }

    suspend fun setPtt(on: Boolean): Boolean {
        val ticket = pttEpoch.incrementAndGet()
        if (!on) return withContext(Dispatchers.IO + NonCancellable) { operation.withLock { release() } }
        try {
            return withContext(Dispatchers.IO) {
                operation.withLock {
                    if (!txReady || pttEpoch.get() != ticket) return@withLock false
                    try {
                        keyed = true
                        wire.command("xmit 1", 1800) {
                            !stopping.get() && pttEpoch.get() == ticket && observed.value.canKey()
                        }
                        waitFor("No matching FlexRadio TX confirmation", 1500) { it.ownTx() && it.txPathValid() }
                        confirmed = !stopping.get() && pttEpoch.get() == ticket && observed.value.ownTx()
                        publish(observed.value)
                        confirmed
                    } catch (_: IOException) {
                        false
                    } finally {
                        if (!confirmed) withContext(NonCancellable) { release() }
                    }
                }
            }
        } catch (e: CancellationException) {
            // withContext can discard a successful key-on while dispatching the
            // result to a cancelled caller. That caller will never pump audio.
            withContext(Dispatchers.IO + NonCancellable) {
                operation.withLock {
                    if (pttEpoch.get() == ticket) release()
                }
            }
            throw e
        }
    }

    private suspend fun release(): Boolean {
        if (!keyed) return true
        confirmed = false
        if (stopping.get()) return false
        return try {
            wire.command("xmit 0", 1800)
            waitFor("No FlexRadio PTT release", 1500) {
                it.interlock in setOf("READY", "RECEIVE", "NOT_READY", "TIMEOUT", "TX_FAULT")
            }
            keyed = false
            publish(observed.value)
            true
        } catch (_: IOException) {
            fail("Check the radio immediately. PTT release was not confirmed.")
            false
        }
    }

    private fun fail(reason: String) {
        if (beginClose()) onLost(reason)
    }

    private fun beginClose(): Boolean {
        if (!stopping.compareAndSet(false, true)) return false
        pttEpoch.incrementAndGet()
        current.update { it.copy(connected = false, ptt = false) }
        socketScope.launch {
            try {
                val snapshot = observed.value
                val commands = buildList {
                    if (keyed) add("xmit 0")
                    if (snapshot.hasTxStream()) {
                        if (!legacyTx) add("stream set " + txStream!!.flexHex() + " tx=0")
                        else if (snapshot.matchesSlice()) add("dax audio set $channel slice=$slice tx=0")
                    }
                    if (restoreMic && snapshot.daxSource == true) add("transmit set dax=0")
                    txStream?.let { add("stream remove " + it.flexHex()) }
                    rxStream?.let { add("stream remove " + it.flexHex()) }
                    if (created && snapshot.slices[slice]?.owner == handle) add("slice remove $slice")
                }
                wire.close(commands)
            } finally {
                stopped.complete(Unit)
                socketScope.cancel()
            }
        }
        return true
    }

    fun close() { beginClose() }

    suspend fun shutdown() {
        close()
        withContext(NonCancellable) { stopped.await() }
    }
}
