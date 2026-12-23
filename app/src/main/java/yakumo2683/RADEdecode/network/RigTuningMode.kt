// Modified 2026-12-22 for RADE V2 and selectable digital sidebands.
package yakumo2683.RADEdecode.network

internal enum class DigitalMode {
    DIGL, DIGU;

    companion object {
        fun automatic(hz: Long, radeV2: Boolean): DigitalMode =
            if (radeV2 || hz >= 10_000_000L) DIGU else DIGL
    }
}

/**
 * Manufacturers whose rigs are given plain LSB/USB instead of PKTLSB/PKTUSB.
 *
 * Xiegu, Alinco, Drake, AOR, JRC: taken to have no PKTLSB/PKTUSB, as before.
 *
 * QRP Labs: Hamlib 4.7 treats these rigs as a TS-480 emulation and sends
 * PKTLSB/PKTUSB as "MD6;"/"MD9;". On a QMX that is FSK, its single-tone Digi
 * mode, which cannot transmit a RADE signal; LSB and USB select SSB.
 */
private val SIDEBAND_ONLY_MANUFACTURERS = setOf("Xiegu", "Alinco", "Drake", "AOR", "JRC", "QRP Labs")

/**
 * RADE V2 defaults to upper sideband on every band. V1 uses lower sideband
 * below 10 MHz. Use a data mode where the rig has one.
 *
 * @param manufacturer the manufacturer the selected rig model is listed under
 */
internal fun rigModeAfterTuning(hz: Long, manufacturer: String, radeV2: Boolean = false): String {
    val sideband = if (DigitalMode.automatic(hz, radeV2) == DigitalMode.DIGL) "LSB" else "USB"
    return if (manufacturer in SIDEBAND_ONLY_MANUFACTURERS) sideband else "PKT$sideband"
}
