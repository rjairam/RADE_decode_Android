// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import yakumo2683.RADEdecode.network.DigitalMode
import java.nio.ByteBuffer

class FlexControlTest {
    @Test fun validDiscoveryRequiresFlexClassAndMatchingHost() {
        val payload = "model=FLEX-6600 serial=1111-2222 nickname=Main_Radio ip=192.168.1.3 port=4992"
        val size = (28 + payload.length + 4) and -4
        val data = ByteBuffer.allocate(size).apply {
            putInt(0x38d00000 or (size / 4))
            putInt(0x800)
            putInt(0x001c2d)
            putInt(0x534cffff)
            position(28)
            put(payload.toByteArray())
        }.array()
        val address = "192.168.1.3"
        assertEquals(FlexRadio(address, 4992, "FLEX-6600", "1111-2222", "Main Radio"),
            FlexDiscovery.parse(data, size, address))
        assertNull(FlexDiscovery.parse(data, size, "10.0.0.2"))
        assertNull(FlexDiscovery.parse(data, size - 4, address))
        data[15] = 0
        assertNull(FlexDiscovery.parse(data, size, address))
    }

    @Test fun radioUpdatesCanBePartial() {
        val before = FlexStatus().update("slice 3 mode=DIGU RF_frequency=14.236001 client_handle=0xABCDEF12")
        val after = before.update("slice 3 tx=1 dax=3")
        assertEquals(FlexSlice(0xABCDEF12.toInt(), 14_236_001, "DIGU", 3, tx = true), after.slices[3])
        assertTrue(after.update("slice 3 in_use=0").slices.isEmpty())
        assertTrue(after.update("client 0xABCDEF12 connected client_id=arbitrary|command").clients.isEmpty())
    }

    @Test fun onlyGlobalRfPowerAdvancesReadbackAcrossPartialUpdates() {
        val power = FlexStatus().update("transmit rfpower=35 tunepower=10")
            .update("transmit max_power_level=75 tx_rf_power_changes_allowed=1")
            .update("transmit dax=1 tune=0")
        assertEquals(35, power.rfPower)
        assertEquals(75, power.powerLimit)
        assertTrue(power.powerAllowed)
        assertFalse(power.tune)
        assertEquals(1L, power.powerRevision)
        assertEquals(power, power.update("transmit band 2 band_name=80 rfpower=90 tunepower=15"))
        assertEquals(power, power.update("transmit tunepower=42"))
        assertEquals(2L, power.update("transmit rfpower=35").powerRevision)
        assertNull(power.update("transmit rfpower=-1").rfPower)
        assertNull(power.update("transmit max_power_level=101").powerLimit)
    }

    @Test fun receiveOnlyNeverSelectsTransmitter() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            val streams = ctl.start(51234)
            assertEquals(0x84000012.toInt(), streams.rxId)
            assertNull(streams.txId)
            assertFalse(ctl.txReady)
            assertEquals(FlexPower(35, 75, false), ctl.state.value.flexPower)
            assertFalse(ctl.setPower(20))
            assertEquals(51234, radio.udpPort)
            assertFalse(ctl.setPtt(true))
            assertTrue(ctl.tune(7_177_000))
            assertEquals("DIGL", ctl.state.value.mode)
            assertEquals(7_177_000L, ctl.state.value.freqHz)
            ctl.shutdown()
            radio.expect("slice remove 2")
            assertTrue(radio.commands.none { it.startsWith("transmit") || it.startsWith("xmit") ||
                it.contains("dax_tx") || it.contains("tx=") })
        }
    }

    @Test fun rfPowerUsesReadbackAndRefreshesAfterBandChangeWithoutWritingSavedLevels() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertEquals(FlexPower(35, 75, true), ctl.state.value.flexPower)
            assertTrue(ctl.setPower(35))
            assertTrue(radio.commands.none { it.startsWith("transmit set rfpower=") })
            assertTrue(ctl.setPower(0))
            assertEquals(FlexPower(0, 75, true), ctl.state.value.flexPower)
            assertTrue(ctl.setPower(75))
            assertEquals(FlexPower(75, 75, true), ctl.state.value.flexPower)
            assertTrue(ctl.txReady)
            radio.rfPower = 42
            assertTrue(ctl.tune(7_177_000))
            assertEquals(FlexPower(42, 75, true), ctl.state.value.flexPower)
            ctl.shutdown()
            radio.expect("slice remove 2")
            assertEquals(listOf("transmit set rfpower=0", "transmit set rfpower=75"),
                radio.commands.filter { it.startsWith("transmit set rfpower=") })
            assertTrue(radio.commands.none { it.contains("tunepower") || it.startsWith("xmit") })
        }
    }

    @Test fun remotePowerLimitsPermissionsAndTuneAreEnforcedBeforeWriting() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            suspend fun update(fields: String, expected: FlexPower) {
                radio.send("S0|transmit $fields")
                withTimeout(1000) { ctl.state.first { it.flexPower == expected } }
            }
            update("rfpower=12 max_power_level=25", FlexPower(12, 25, true))
            assertFalse(ctl.setPower(-1))
            assertFalse(ctl.setPower(26))
            update("tx_rf_power_changes_allowed=0", FlexPower(12, 25, false))
            assertFalse(ctl.setPower(20))
            update("tx_rf_power_changes_allowed=1 tune=1 rfpower=13", FlexPower(13, 25, false))
            assertFalse(ctl.setPower(20))
            update("tune=0 max_power_level=0", FlexPower(13, 0, false))
            assertFalse(ctl.setPower(0))
            update("max_power_level=25", FlexPower(13, 25, true))
            assertTrue(radio.commands.none { it.startsWith("transmit set rfpower=") })
            ctl.shutdown()
        }
    }

    @Test fun unkeyBypassesPendingPowerAndMissingReadbackBlocksRekeyUntilConfirmed() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertTrue(ctl.setPtt(true))
            radio.holdPowerReadback = true
            val change = async { ctl.setPower(20) }
            radio.expect("transmit set rfpower=20")
            radio.expect("sub tx all", count = 2)
            assertEquals(20, ctl.state.value.flexPower?.pending)
            withTimeout(1000) { assertTrue(ctl.setPtt(false)) }
            assertFalse(change.isCompleted)
            assertFalse(ctl.txReady)
            assertFalse(ctl.setPtt(true))
            assertFalse(ctl.setPower(30))
            assertFalse(ctl.tune(7_177_000))
            assertFalse(ctl.setMode(DigitalMode.DIGL))
            assertFalse(change.await())
            val uncertain = requireNotNull(ctl.state.value.flexPower)
            assertEquals(35, uncertain.level)
            assertNull(uncertain.pending)
            assertTrue(uncertain.error.isNotBlank())
            assertFalse(ctl.txReady)
            assertFalse(ctl.setPtt(true))
            assertEquals(listOf("xmit 1", "xmit 0"), radio.commands.filter { it.startsWith("xmit") })
            // The last confirmed value must still cause a write after a lost readback.
            radio.holdPowerReadback = false
            assertTrue(ctl.setPower(35))
            assertEquals(35, radio.rfPower)
            assertEquals(FlexPower(35, 75, true), ctl.state.value.flexPower)
            assertTrue(ctl.txReady)
            ctl.shutdown()
        }
    }

    @Test fun confirmedTransmitAllowsPowerChangesButRefusedReadbackBlocksNextPtt() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertTrue(ctl.setPtt(true))
            assertTrue(ctl.setPower(18))
            assertTrue(ctl.state.value.ptt)
            assertEquals(18, ctl.state.value.flexPower?.level)
            radio.rejectPowerReadback = true
            assertFalse(ctl.setPower(17))
            assertEquals(17, radio.rfPower)
            assertTrue(ctl.setPtt(false))
            assertFalse(ctl.txReady)
            assertFalse(ctl.setPtt(true))
            ctl.shutdown()
        }
    }

    @Test fun rejectedPowerWriteKeepsConfirmedLevelAndClearsPending() = runBlocking<Unit> {
        FakeFlexRadio(rejectPower = true).use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertFalse(ctl.setPower(20))
            radio.expect("transmit set rfpower=20")
            val power = requireNotNull(ctl.state.value.flexPower)
            assertTrue(power.error.isNotBlank())
            assertNull(power.pending)
            assertEquals(35, power.level)
            assertTrue(ctl.txReady)
            ctl.shutdown()
        }
    }

    @Test fun v2RestoresLowBandInDiguAndAllowsManualChangesWithoutRetuning() = runBlocking<Unit> {
        FakeFlexRadio(restoreRadio = true).use { radio ->
            val ctl = FlexControl(radio.connect(), radeV2 = true)
            ctl.start(51234, initialHz = 7_177_125)
            assertEquals("DIGU", ctl.state.value.mode)
            val before = radio.commands.size
            for (mode in listOf(DigitalMode.DIGL, DigitalMode.DIGU)) {
                assertTrue(ctl.setMode(mode))
                withTimeout(1000) { ctl.state.first { it.mode == mode.name } }
                assertEquals(7_177_125L, ctl.state.value.freqHz)
            }
            assertEquals(listOf("slice set 2 mode=DIGL", "sub slice all", "slice set 2 mode=DIGU", "sub slice all"),
                radio.commands.drop(before).filterNot { it == "ping" })
            assertTrue(ctl.tune(7_180_000))
            assertEquals("DIGU", ctl.state.value.mode)
            assertTrue(ctl.tune(14_236_000, DigitalMode.DIGL))
            assertEquals("DIGL", ctl.state.value.mode)
            ctl.shutdown()
        }
    }

    @Test fun v2RequestsDiguWhenCreatingANewLowBandSlice() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect(), radeV2 = true)
            ctl.start(51234, initialHz = 3_625_000)
            assertTrue("slice create freq=3.625000 mode=DIGU" in radio.commands)
            assertEquals("DIGU", ctl.state.value.mode)
            ctl.shutdown()
        }
    }

    @Test fun attachmentOnlyChangesModeOnExplicitRequest() = runBlocking<Unit> {
        FakeFlexRadio(attach = true, restoreRadio = true).use { radio ->
            val ctl = FlexControl(radio.connect(), radeV2 = true)
            ctl.start(51234, sliceIndex = 2)
            assertEquals("USB", ctl.state.value.mode)
            assertTrue(radio.commands.none { it.startsWith("slice ") })
            assertTrue(ctl.setMode(DigitalMode.DIGU))
            assertEquals("DIGU", ctl.state.value.mode)
            assertEquals(listOf("slice set 2 mode=DIGU"), radio.commands.filter { it.startsWith("slice ") })
            ctl.shutdown()
        }
    }

    @Test fun wanValidatesFirstAndCanTakeStreamIdsFromStatus() = runBlocking<Unit> {
        FakeFlexRadio(wan = true, sendStreamIds = false).use { radio ->
            val ctl = FlexControl(radio.connect())
            var registered = 0
            val streams = ctl.start(51234, wanHandle = "realm|example-123", enableTx = true) { registered = it }
            assertEquals(0xAABBCCDD.toInt(), registered)
            assertEquals(registered, streams.clientHandle)
            assertEquals(0x84000013.toInt(), streams.txId)
            assertEquals("wan validate handle=realm|example-123", radio.commands.first())
            assertEquals(0, radio.udpPort)
            assertTrue("stream set 0x84000013 tx=1" in radio.commands)
            assertTrue(radio.commands.none { it.startsWith("dax audio set") })
            assertTrue(ctl.txReady)
            assertTrue(ctl.setPtt(true))
            assertTrue(ctl.state.value.ptt)
            assertFalse(ctl.txReady)
            assertFalse(ctl.tune(7_177_000))
            assertFalse(ctl.setMode(DigitalMode.DIGL))
            assertTrue(radio.commands.none { it == "slice set 2 mode=DIGL" })
            assertTrue(ctl.setPtt(false))
            assertFalse(ctl.state.value.ptt)
            assertTrue(ctl.txReady)
            ctl.shutdown()
            radio.expect("slice remove 2")
            assertTrue(radio.commands.indexOf("xmit 0") < radio.commands.indexOf("transmit set dax=0"))
            assertTrue("stream remove 0x84000013" in radio.commands)
            assertTrue("stream set 0x84000013 tx=0" in radio.commands)
        }
    }

    @Test fun olderFirmwareUsesChannelCommandWhenStreamSetIsUnsupported() = runBlocking<Unit> {
        FakeFlexRadio(legacyTx = true).use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertTrue("dax audio set 1 slice=2 tx=1" in radio.commands)
            assertTrue(ctl.setPtt(true))
            ctl.shutdown()
            radio.expect("dax audio set 1 slice=2 tx=0")
        }
    }

    @Test fun losingTheTxStreamDuringAnOverUnkeys() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertTrue(ctl.setPtt(true))
            radio.send("S0|stream 0x84000013 tx=0")
            radio.expect("xmit 0")
            ctl.shutdown()
            assertFalse(ctl.state.value.connected)
        }
    }

    @Test fun attachesToSpecificGuiWithoutReplacingItsAssignments() = runBlocking<Unit> {
        FakeFlexRadio(attach = true).use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, sliceIndex = 2, enableTx = true)
            assertTrue(radio.commands.any { it.startsWith("client bind client_id=") })
            assertTrue(ctl.setPtt(true))
            ctl.shutdown() // Intentionally close with PTT active.
            radio.expect("stream remove 0x84000012")
            assertTrue("xmit 0" in radio.commands)
            assertTrue(radio.commands.none { it == "client gui" || it.startsWith("slice ") ||
                it.startsWith("transmit set") })
        }
    }

    @Test fun changedSliceOwnerDisablesTuningAndPtt() = runBlocking<Unit> {
        FakeFlexRadio(attach = true).use { radio ->
            val lost = CompletableDeferred<String>()
            val ctl = FlexControl(radio.connect()) { lost.complete(it) }
            ctl.start(51234, sliceIndex = 2, enableTx = true)
            radio.send("S0|slice 2 client_handle=0xBCD01234")
            withTimeout(1000) { lost.await() }
            assertFalse(ctl.setPtt(true))
            assertFalse(ctl.setPower(20))
            assertFalse(ctl.tune(7_177_000))
            assertFalse(ctl.setMode(DigitalMode.DIGL))
            ctl.shutdown()
            assertTrue(radio.commands.none { it.startsWith("xmit") || it.startsWith("slice ") })
        }
    }

    @Test fun newTxSliceStopsTransmission() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val lost = CompletableDeferred<String>()
            val ctl = FlexControl(radio.connect()) { lost.complete(it) }
            ctl.start(51234, enableTx = true)
            assertTrue(ctl.setPtt(true))
            radio.send("S0|slice 2 tx=0")
            withTimeout(1000) { lost.await() }
            radio.expect("xmit 0")
            ctl.shutdown()
        }
    }

    @Test fun acceptedXmitWithoutInterlockConfirmationUnkeys() = runBlocking<Unit> {
        FakeFlexRadio(confirmTx = false).use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            assertFalse(ctl.setPtt(true))
            assertFalse(ctl.state.value.ptt)
            assertTrue("xmit 0" in radio.commands)
            ctl.shutdown()
        }
    }

    @Test fun cancellationWhileWaitingForInterlockUnkeys() = runBlocking<Unit> {
        FakeFlexRadio(confirmTx = false).use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            val key = launch { ctl.setPtt(true) }
            radio.expect("xmit 1")
            key.cancelAndJoin()
            radio.expect("xmit 0")
            ctl.shutdown()
        }
    }

    @Test fun lostInterlockDoesNotAllowPttOnOtherStation() = runBlocking<Unit> {
        FakeFlexRadio().use { radio ->
            val ctl = FlexControl(radio.connect())
            ctl.start(51234, enableTx = true)
            radio.send("S0|interlock state=TRANSMITTING tx_client_handle=0xABCD1234")
            radio.send("S0|slice 2 mode=USB")
            withTimeout(1000) { ctl.state.first { it.mode == "USB" } }
            assertFalse(ctl.setPtt(true))
            assertFalse(ctl.setPower(20))
            assertFalse(ctl.setMode(DigitalMode.DIGU))
            assertTrue(ctl.state.value.modeError.isNotBlank())
            assertTrue(radio.commands.none { it.startsWith("slice set 2 mode=") })
            ctl.shutdown()
            assertTrue(radio.commands.none { it.startsWith("xmit") })
        }
    }

    private suspend fun FakeFlexRadio.expect(cmd: String, count: Int = 1) {
        withTimeout(2000) { while (commands.count { it == cmd } < count) delay(5) }
    }
}
