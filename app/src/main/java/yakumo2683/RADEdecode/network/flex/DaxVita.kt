// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import java.nio.ByteBuffer

/** SmartSDR VITA-49 IF data, network byte order. A DAX stream ID is opaque,
 *  including its high bit. Never deliver remote speaker, IQ, or meter packets. */
internal object DaxVita {
    private const val OUI = 0x001c2d
    private const val MONO = 0x534c0123
    private const val STEREO = 0x534c03e3
    private const val HEADER_BYTES = 28
    const val SAMPLES = 128

    data class Frame(val sequence: Int, val samples: ShortArray, val stereo: Boolean)

    fun decode(data: ByteArray, length: Int, streamId: Int): Frame? {
        if (length !in 16..data.size) return null
        val packet = ByteBuffer.wrap(data, 0, length)
        val flags = packet.short.toInt()
        // FLEX radios use both IF Data (type 1) and Extended Data (type 3)
        // for DAX RX. Both must have a stream ID, class ID and exact word count.
        when (flags and 0xf800) {
            0x1800, 0x3800 -> Unit
            else -> return null
        }
        if ((packet.short.toInt() and 0xffff) * 4 != length) return null
        if (packet.int != streamId || packet.int != OUI) return null
        val stereo = when (packet.int) {
            MONO -> false
            STEREO -> true
            else -> return null
        }
        var start = 16
        if (flags and 0xc0 != 0) start += 4 // TSI
        if (flags and 0x30 != 0) start += 8 // TSF
        val end = if (flags and 0x0400 != 0) length - 4 else length
        val stride = if (stereo) 8 else 2
        if (end <= start || (end - start) % stride != 0) return null
        packet.position(start)
        val pcm = ShortArray((end - start) / stride) {
            if (!stereo) packet.short else {
                val sample = (packet.float + packet.float) * 0.5f
                if (!sample.isFinite()) 0 else
                    (sample * 32768f).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return Frame(flags and 15, pcm, stereo)
    }

    /** The client clock is asynchronous to the radio. SmartSDR's DAX TX
     *  format uses the 7-word IF header with zero-valued timestamps. */
    fun encode(streamId: Int, sequence: Int, pcm: ShortArray, offset: Int): ByteArray {
        val out = ByteBuffer.allocate(HEADER_BYTES + SAMPLES * 2)
        out.putShort((0x18d0 or (sequence and 15)).toShort())
        out.putShort((out.capacity() / 4).toShort())
        out.putInt(streamId).putInt(OUI).putInt(MONO)
        out.putInt(0).putLong(0L)
        out.asShortBuffer().put(pcm, offset, SAMPLES)
        return out.array()
    }
}

/** Hold a gap for three newer packets (~16 ms). Conceal isolated losses with
 *  silence to preserve the modem clock. A VITA sequence number wraps after just
 *  16 packets, so restart after a pause instead of replaying old audio. */
internal class DaxReceiver(private val deliver: (ShortArray) -> Unit) {
    private val queue = arrayOfNulls<DaxVita.Frame>(16)
    private var expected = -1
    private var lastNs = 0L
    private var blockSize = 0
    private var stereo = false
    private var rateStartNs = 0L
    private var sampleCount = 0
    private var halveRate = false

    fun receive(frame: DaxVita.Frame, nowNs: Long) {
        val seq = frame.sequence
        if (expected < 0 || nowNs - lastNs > 50_000_000L ||
            frame.stereo != stereo || frame.samples.size != blockSize
        ) {
            queue.fill(null)
            expected = seq
            blockSize = frame.samples.size
            stereo = frame.stereo
            halveRate = stereo && blockSize >= 256
            rateStartNs = nowNs
            sampleCount = 0
        }
        if ((seq - expected) and 15 >= 8 || queue[seq] != null) return // late or duplicate
        lastNs = nowNs
        queue[seq] = frame
        while (queue[expected] != null || (seq - expected) and 15 in 3..7) {
            val pcm = queue[expected]?.samples ?: ShortArray(blockSize)
            queue[expected] = null
            expected = (expected + 1) and 15

            // Narrow audio classes carry no rate field. Start with the standard
            // 24 kHz mono / 48 kHz full-band defaults and verify the cadence,
            // including radios that send 24 kHz float stereo.
            sampleCount += pcm.size
            val elapsed = nowNs - rateStartNs
            if (elapsed >= 1_000_000_000L) {
                val rate = sampleCount * 1_000_000_000L / elapsed
                if (rate in 40_000..56_000) halveRate = true
                if (rate in 20_000..28_000) halveRate = false
                rateStartNs = nowNs
                sampleCount = 0
            }
            // The slice already limits DAX audio to the sideband passband.
            // The native 24 -> 8 kHz filter handles the final modem cutoff.
            if (halveRate) {
                deliver(ShortArray(pcm.size / 2) { i ->
                    ((pcm[2 * i].toInt() + pcm[2 * i + 1]) / 2).toShort()
                })
            } else deliver(pcm)
        }
    }
}
