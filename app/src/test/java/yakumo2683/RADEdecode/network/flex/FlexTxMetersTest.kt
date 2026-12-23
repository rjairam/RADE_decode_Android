// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

/** Synthetic VITA Extended Data with both timestamps and optional extra words. */
internal fun meterPacket(vararg entries: Pair<Int, Int>): ByteArray {
    val words = 7 + entries.size
    val packet = ByteBuffer.allocate(words * 4)
        .putInt(0x38520000 or words).putInt(0x700).putInt(0x1c2d).putInt(0x534c8002)
        .putInt(0).putLong(0)
    for ((id, raw) in entries) packet.putShort(id.toShort()).putShort(raw.toShort())
    return packet.array()
}

class FlexTxMetersTest {
    private val meters = FlexTxMeters()
    private val list = "meter 9.src=AMP#9.nam=FWDPWR#9.unit=dBm#12.src=TX-#12.num=1#12.nam=FWDPWR#" +
        "12.desc=RF Power Forward#12.unit=dBm#12.hi=57.8#14.src=TX-#14.nam=SWR#14.unit=SWR#"

    @Test fun discoverySelectsRadioAndConvertsIndependentlyTimedReports() {
        assertEquals(listOf(12, 14), meters.configure(list))
        val both = meterPacket(12 to 6400, 14 to 192)
        meters.receive(both, both.size, 100)
        assertEquals(TxMeters(100f, 1.5f), meters.snapshot(99, 101))
        assertEquals(TxMeters(), meters.snapshot(101, 110))
        val power = meterPacket(12 to 5120, 9 to 7680)
        meters.receive(power, power.size, 900_000_000L)
        assertEquals(TxMeters(10f, null), meters.snapshot(99, 1_100_000_000L))
        assertEquals(TxMeters(), meters.snapshot(99, 2_000_000_000L))
    }

    @Test fun malformedPacketsWrongClassesAndTrailersNeverSupplyReadings() {
        meters.configure(list)
        val both = meterPacket(12 to 6400, 14 to 192)
        for (length in -1 until both.size) meters.receive(both, length, 100)
        for (index in listOf(0, 3, 6, 11, 15)) {
            meters.receive(both.clone().apply { this[index] = 0 }, both.size, 100)
        }
        assertEquals(TxMeters(), meters.snapshot(99, 101))
        val noTime = ByteBuffer.allocate(24).putInt(0x3c000006).putInt(0x700)
            .putInt(0x1c2d).putInt(0x534c8002).putInt(0x000c1900).putInt(0x000e00c0).array()
        meters.receive(noTime, noTime.size, 100)
        assertEquals(TxMeters(100f, null), meters.snapshot(99, 101))
    }

    @Test fun invalidUnitsMissingReadingsAndNoForwardPowerDoNotInventAnSwr() {
        assertTrue(meters.configure("12.src=TX-#12.nam=FWDPWR#12.unit=volts#").isEmpty())
        assertEquals(listOf(40961), meters.configure("40961.nam=swr#40961.src=tx-#40961.unit=swr"))
        val lone = meterPacket(40961 to 384)
        meters.receive(lone, lone.size, 100)
        assertEquals(TxMeters(null, 3f), meters.snapshot(100, 100))
        meters.configure(list)
        for ((raw, ratio) in listOf(0 to 192, 6400 to 0, -128 to 384, 32767 to 512)) {
            val frame = meterPacket(12 to raw, 14 to ratio)
            meters.receive(frame, frame.size, 110)
            assertNull(meters.snapshot(99, 111).swr)
        }
    }
}
