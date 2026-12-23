// Modified 2026-12-22 to test RADE V2 sideband selection.
package yakumo2683.RADEdecode.network

import org.junit.Assert.assertEquals
import org.junit.Test

class RigTuningModeTest {
    @Test fun v2UsesUpperSidebandEvenBelow10MHz() {
        assertEquals("PKTUSB", rigModeAfterTuning(7_177_000, "Icom", radeV2 = true))
        assertEquals("USB", rigModeAfterTuning(3_625_000, "QRP Labs", radeV2 = true))
        assertEquals(DigitalMode.DIGU, DigitalMode.automatic(7_177_000, radeV2 = true))
        assertEquals(DigitalMode.DIGL, DigitalMode.automatic(7_177_000, radeV2 = false))
    }

    @Test fun dataModeFollowsTheBand() {
        assertEquals("PKTLSB", rigModeAfterTuning(7_177_000, "Icom"))
        assertEquals("PKTLSB", rigModeAfterTuning(9_999_999, "Yaesu"))
        assertEquals("PKTUSB", rigModeAfterTuning(10_000_000, "Yaesu"))
        assertEquals("PKTUSB", rigModeAfterTuning(14_236_000, "Kenwood"))
    }

    @Test fun rigsWithoutADataModeGetThePlainSideband() {
        assertEquals("LSB", rigModeAfterTuning(7_177_000, "Xiegu"))
        assertEquals("USB", rigModeAfterTuning(14_236_000, "Xiegu"))
        assertEquals("USB", rigModeAfterTuning(14_236_000, "Alinco"))
    }

    /** Hamlib's packet modes are the QMX's Digi (FSK) mode: see
     *  HamlibKenwoodPttTest.sidebandModesSelectSsbAndPacketModesTheDigiMode. */
    @Test fun qrpLabsRigsGetThePlainSideband() {
        assertEquals("LSB", rigModeAfterTuning(3_625_000, "QRP Labs"))
        assertEquals("USB", rigModeAfterTuning(14_236_000, "QRP Labs"))
    }
}
