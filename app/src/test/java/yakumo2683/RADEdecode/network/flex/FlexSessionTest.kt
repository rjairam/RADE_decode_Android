// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Real TCP commands and UDP audio on loopback, with no Android or radio hardware. */
class FlexSessionTest {
    private val host = InetAddress.getByName("127.0.0.1")

    @Test fun restoredFrequencyAndMissingDaxDoNotPreventTuning() = runBlocking {
        FakeFlexRadio(restoreRadio = true).use { radio ->
            val session = FlexSession(FlexSettings("127.0.0.1", radio.port, initialHz = 14_236_000))
            val updates = kotlinx.coroutines.flow.MutableStateFlow(0L)
            val job = launch { session.run { updates.value = it.freqHz } }
            try {
                withTimeout(6000) { while (updates.value != 14_236_000L) delay(10) }
                assertTrue("slice tune 2 14.236000 autopan=1" in radio.commands)
                // Outlast the old 12 s audio watchdog. TCP and tuning must stay live.
                delay(13_000)
                assertTrue(session.isConnected)
                assertFalse(session.audioLinkUp)
                assertFalse(session.setPtt(true))
                assertTrue(session.tune(7_177_000))
                withTimeout(2000) { while (updates.value != 7_177_000L) delay(10) }
                assertTrue("slice set 2 mode=DIGL" in radio.commands)
            } finally {
                job.cancelAndJoin()
            }
            assertTrue(radio.commands.none { it.startsWith("xmit") || it.startsWith("slice remove") })
        }
    }

    private fun exercise(
        enableTx: Boolean,
        connected: suspend (FlexSession, FakeFlexRadio, DatagramSocket) -> Unit
    ) = runBlocking {
        withTimeout(12_000) {
            FakeFlexRadio().use { radio ->
                DatagramSocket(0, host).use { udp ->
                    val settings = FlexSettings("127.0.0.1", radio.port, enableTx = enableTx)
                    val session = FlexSession(settings, lanUdpPort = udp.localPort)
                    val opened = CompletableDeferred<Unit>()
                    val job = launch {
                        session.run { if (it.connected) opened.complete(Unit) }
                    }
                    try {
                        opened.await()
                        assertEquals(2, session.sliceIndex)
                        assertTrue(session.isConnected)
                        assertFalse(session.audioLinkUp)
                        assertFalse(session.setPtt(true)) // no UDP path yet
                        assertFalse("xmit 1" in radio.commands)

                        val incoming = CompletableDeferred<ShortArray>()
                        session.onAudioPcm = { incoming.complete(it) }
                        val voice = ShortArray(128) { (it - 64).toShort() }
                        val bytes = DaxVita.encode(0x84000012.toInt(), 3, voice, 0)
                        udp.send(DatagramPacket(bytes, bytes.size, host, radio.udpPort))
                        assertArrayEquals(voice, incoming.await())
                        assertTrue(session.audioLinkUp)
                        assertEquals(enableTx, session.txReady)
                        connected(session, radio, udp)
                    } finally {
                        job.cancelAndJoin()
                    }
                    assertFalse(session.isConnected)
                    assertFalse(session.audioLinkUp)
                    assertFalse(session.txReady)
                    assertNull(session.onAudioPcm)
                    assertFalse(session.setPtt(true))
                    // The mock receives final commands asynchronously after cancellation.
                    val expected = if (enableTx) "xmit 0" else "stream remove 0x84000012"
                    withTimeout(2_000) { while (expected !in radio.commands) delay(10) }
                    assertEquals("xmit 0".takeIf { enableTx }, radio.commands.lastOrNull { it.startsWith("xmit ") })
                }
            }
        }
    }

    private fun expectSilence(udp: DatagramSocket) {
        udp.soTimeout = 100
        assertThrows(SocketTimeoutException::class.java) {
            udp.receive(DatagramPacket(ByteArray(512), 512))
        }
    }

    @Test fun receiveOnlyNeverRequestsOrUsesTransmitter() = exercise(false) { session, radio, udp ->
        assertFalse(session.setPtt(true))
        session.sendAudioFrame(ShortArray(session.txFrameSamples))
        expectSilence(udp)
        assertTrue(radio.commands.none { it.contains("dax_tx") || it.startsWith("transmit set") })
        assertTrue(radio.commands.none { it.contains("meter") })
    }

    @Test fun metersShareAudioSocketOnlyForTheCurrentTransmission() = exercise(true) { session, radio, udp ->
        withTimeout(2000) { while ("sub meter 14" !in radio.commands) delay(10) }
        assertEquals(listOf("sub meter 12", "sub meter 14"), radio.commands.filter { it.startsWith("sub meter") })
        val bytes = meterPacket(12 to 6400, 14 to 192)
        val packet = DatagramPacket(bytes, bytes.size, host, radio.udpPort)
        val unexpectedPcm = CompletableDeferred<Unit>()
        session.onAudioPcm = { unexpectedPcm.complete(Unit) }
        udp.send(packet)
        delay(60)
        assertEquals(TxMeters(), session.txMeters())
        assertTrue(session.setPtt(true))
        assertEquals(TxMeters(), session.txMeters())
        udp.send(packet)
        withTimeout(1000) { while (session.txMeters().swr == null) delay(10) }
        assertEquals(TxMeters(100f, 1.5f), session.txMeters())
        assertFalse(unexpectedPcm.isCompleted)
        assertTrue(session.setPtt(false))
        assertEquals(TxMeters(), session.txMeters())
    }

    @Test fun transmitterOnlySendsWhileKeyedAndCancellationReleasesIt() = exercise(true) { session, radio, udp ->
        val audio = ShortArray(session.txFrameSamples) { (it * 7).toShort() }
        session.sendAudioFrame(audio)
        expectSilence(udp)
        assertTrue(session.setPtt(true))
        assertFalse(session.txReady)
        assertFalse(session.tune(7_177_000))
        session.sendAudioFrame(audio)
        udp.soTimeout = 2_000
        repeat(3) { seq ->
            val packet = DatagramPacket(ByteArray(512), 512)
            udp.receive(packet)
            assertEquals(radio.udpPort, packet.port)
            val decoded = DaxVita.decode(packet.data, packet.length, 0x84000013.toInt())!!
            assertEquals(seq, decoded.sequence)
            assertArrayEquals(audio.copyOfRange(128 * seq, 128 * (seq + 1)), decoded.samples)
        }
        // Leave the session keyed so cancellation, rather than the test, releases PTT.
    }

    @Test fun normalReleaseStopsSendingBeforeSessionEnds() = exercise(true) { session, radio, udp ->
        assertTrue(session.setPtt(true))
        assertTrue(session.setPtt(false))
        session.sendAudioFrame(ShortArray(session.txFrameSamples))
        expectSilence(udp)
        assertEquals(listOf("xmit 1", "xmit 0"), radio.commands.filter { it.startsWith("xmit ") })
    }
}
