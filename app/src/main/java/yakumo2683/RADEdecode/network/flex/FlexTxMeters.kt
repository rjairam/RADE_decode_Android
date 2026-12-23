// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import java.nio.ByteBuffer
import kotlin.math.pow

/** A missing or expired measurement is different from a measured zero. */
data class TxMeters(val forwardWatts: Float? = null, val swr: Float? = null)

/**
 * Meter IDs are assigned by the radio. Use the transmitter, never a slice,
 * external amplifier, or RF drive setting. A meter can be missing independently.
 * https://github.com/flexradio/smartsdr-api-docs/wiki/Metering-Protocol
 * https://community.flexradio.com/discussion/6655792/metering-class-packet/p2
 */
internal class FlexTxMeters {
    private var powerId: Int? = null
    private var swrId: Int? = null
    private var watts: Float? = null
    private var ratio: Float? = null
    private var powerAt = 0L
    private var swrAt = 0L

    @Synchronized
    fun configure(reply: String): List<Int> {
        val fields = mutableMapOf<Int, MutableMap<String, String>>()
        for (item in reply.trim().removePrefix("meter ").split('#')) {
            val key = item.trim().substringBefore('=')
            if ('.' !in key || '=' !in item) continue
            val id = key.substringBefore('.').toIntOrNull()?.takeIf { it in 0..65535 } ?: continue
            val name = key.substringAfter('.').lowercase()
            if (name == "src" || name == "nam" || name == "unit") {
                fields.getOrPut(id) { mutableMapOf() }[name] = item.substringAfter('=').trim().uppercase()
            }
        }
        fun find(name: String, unit: String) = fields.entries.firstOrNull { (_, f) ->
            f["src"]?.trimEnd('-') == "TX" && f["nam"] == name && f["unit"] == unit
        }?.key
        powerId = find("FWDPWR", "DBM")
        swrId = find("SWR", "SWR")
        watts = null
        ratio = null
        return listOfNotNull(powerId, swrId)
    }

    /** The caller has already validated the UDP peer. Meter packets never feed DAX. */
    @Synchronized
    fun receive(data: ByteArray, length: Int, now: Long) {
        if (length !in 20..data.size || (powerId == null && swrId == null)) return
        val packet = ByteBuffer.wrap(data, 0, length)
        val flags = packet.short.toInt()
        if (flags and 0xf800 != 0x3800 || (packet.short.toInt() and 0xffff) * 4 != length) return
        if (packet.int != 0x700 || packet.int != 0x001c2d || packet.int != 0x534c8002) return
        var offset = 16
        if (flags and 0xc0 != 0) offset += 4
        if (flags and 0x30 != 0) offset += 8
        val end = if (flags and 0x0400 != 0) length - 4 else length
        while (offset + 4 <= end) {
            val id = packet.getShort(offset).toInt() and 0xffff
            val value = packet.getShort(offset + 2).toInt() / 128f
            when (id) {
                powerId -> {
                    // FWDPWR is a signed dBm reading with seven fractional bits.
                    watts = if (value in -100f..63f) 10.0.pow((value - 30.0) / 10.0).toFloat() else null
                    powerAt = now
                }
                swrId -> {
                    ratio = value.takeIf { it >= 1f }
                    swrAt = now
                }
            }
            offset += 4
        }
    }

    /** Exclude samples from RX, a previous over, or a stalled UDP stream. */
    @Synchronized
    fun snapshot(keyedAt: Long, now: Long): TxMeters {
        fun fresh(time: Long) = time >= keyedAt && now - time in 0L..1_000_000_000L
        val forward = watts?.takeIf { fresh(powerAt) }
        val swr = ratio?.takeIf { fresh(swrAt) && (powerId == null || (forward ?: 0f) >= 0.05f) }
        return TxMeters(forward, swr)
    }
}
