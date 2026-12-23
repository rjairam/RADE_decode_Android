// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class FlexDaxTest {
    private val rx = 0x84000012.toInt()
    private val tx = 0x84000013.toInt()

    @Test fun signedMonoPacketUsesWordCountClassAndModulo16Sequence() {
        val pcm = ShortArray(128) { (it * 512 - 32768).toShort() }
        val bytes = DaxVita.encode(tx, 31, pcm, 0)
        assertEquals(284, bytes.size)
        val header = ByteBuffer.wrap(bytes)
        assertEquals(0x18df0047, header.int)
        assertEquals(tx, header.int)
        assertEquals(0x00001c2d534c0123L, header.long)
        assertEquals(0, header.int)
        assertEquals(0L, header.long)
        assertEquals(0x80008200.toInt(), header.int)
        val decoded = DaxVita.decode(bytes, bytes.size, tx)!!
        assertEquals(15, decoded.sequence)
        assertArrayEquals(pcm, decoded.samples)
    }

    @Test fun stereoFloatWithTrailerAndNoTimestampIsSanitizedAndDownmixed() {
        val bytes = ByteBuffer.allocate(52)
            .putInt(0x1c04000d).putInt(rx).putLong(0x00001c2d534c03e3L)
            .putFloat(-0.5f).putFloat(0f)
            .putFloat(1f).putFloat(1f)
            .putFloat(-2f).putFloat(-2f)
            .putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY)
            .putInt(123).array()
        val decoded = DaxVita.decode(bytes, bytes.size, rx)!!
        assertEquals(4, decoded.sequence)
        assertArrayEquals(shortArrayOf(-8192, 32767, -32768, 0), decoded.samples)
    }

    @Test fun extendedDataDaxMatchesRadioAndExcludesOtherVitaClasses() {
        // 284 bytes, 71 words, DAX RX on UDP 4993. Only synthetic samples.
        val id = 0x04000008
        val body = ByteBuffer.allocate(284)
            .putInt(0x38590047).putInt(id).putLong(0x00001c2d534c0123L)
            .putInt(0).putLong(0).putShort(1234).array()
        val decoded = DaxVita.decode(body, body.size, id)!!
        assertEquals(128, decoded.samples.size)
        assertEquals(1234, decoded.samples.first().toInt())
        assertEquals(9, decoded.sequence)
        assertNull(DaxVita.decode(body, body.size, id + 1))
        ByteBuffer.wrap(body).putInt(12, 0x534c8004)
        assertNull(DaxVita.decode(body, body.size, id))
    }

    @Test fun malformedAndUnrelatedPacketsAreRejected() {
        val packet = DaxVita.encode(rx, 2, ShortArray(128), 0)
        for (len in -1 until packet.size) assertNull(DaxVita.decode(packet, len, rx))
        assertNull(DaxVita.decode(packet, packet.size + 1, rx))
        assertNull(DaxVita.decode(packet, packet.size, tx))
        for (index in listOf(0, 3, 11, 12, 14, 15)) {
            val modified = packet.clone().apply { this[index] = 0 }
            assertNull(DaxVita.decode(modified, modified.size, rx))
        }
        val short = packet.copyOf(24).apply { this[3] = 6 }
        assertNull(DaxVita.decode(short, short.size, rx))
    }

    @Test fun playbackReordersAcrossWrapConcealsLossAndRecoversAfterAPause() {
        val output = mutableListOf<Int>()
        val receiver = DaxReceiver { output.add(it[0].toInt()) }
        var now = 0L
        fun feed(seq: Int) {
            now += 5_333_333L
            receiver.receive(DaxVita.Frame(seq, ShortArray(128) { (seq + 1).toShort() }, false), now)
        }
        listOf(14, 0, 0, 15, 2, 3, 4, 1).forEach(::feed)
        assertEquals(listOf(15, 16, 1, 0, 3, 4, 5), output)
        now += 200_000_000L
        feed(3)
        assertEquals(4, output.last())
    }

    @Test fun fasterStreamIsNormalizedToNativeModemRate() {
        var block = ShortArray(0)
        val receiver = DaxReceiver { block = it }
        repeat(395) { index ->
            receiver.receive(
                DaxVita.Frame(index and 15, ShortArray(128) { 1000 }, false),
                index * 1_000_000_000L / 375
            )
        }
        assertArrayEquals(ShortArray(64) { 1000 }, block)
    }

    private fun socket() = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
        soTimeout = 2_000
    }

    private fun DatagramSocket.read(): ByteArray {
        val packet = DatagramPacket(ByteArray(2048), 2048)
        receive(packet)
        return packet.data.copyOf(packet.length)
    }

    @Test fun loopbackFiltersPeerAndStreamThenSendsOneCompleteModemFrame() {
        socket().use { radio ->
            val udp = socket()
            val incoming = LinkedBlockingQueue<ShortArray>()
            FlexDax(udp, radio.localSocketAddress as InetSocketAddress).use { link ->
                link.onAudioPcm = { incoming.offer(it) }
                link.start(rx, tx, 1)
                assertFalse(link.audioLinkUp)
                fun sendFrom(sender: DatagramSocket, stream: Int, value: Short) {
                    val bytes = DaxVita.encode(stream, 0, ShortArray(128) { value }, 0)
                    sender.send(DatagramPacket(bytes, bytes.size, udp.localSocketAddress))
                }
                socket().use { sendFrom(it, rx, 1) }
                sendFrom(radio, tx, 2)
                sendFrom(radio, rx, 3)
                assertArrayEquals(ShortArray(128) { 3 }, incoming.poll(2, TimeUnit.SECONDS))
                assertTrue(link.audioLinkUp)
                val frame = ShortArray(FlexDax.TX_FRAME_SAMPLES) { it.toShort() }
                link.sendAudioFrame(frame)
                repeat(3) { seq ->
                    val bytes = radio.read()
                    val packet = DaxVita.decode(bytes, bytes.size, tx)!!
                    assertEquals(seq, packet.sequence)
                    assertArrayEquals(frame.copyOfRange(seq * 128, (seq + 1) * 128), packet.samples)
                }
            }
            assertTrue(udp.isClosed)
        }
    }

    @Test fun receiveOnlyCannotSendPcm() {
        socket().use { radio ->
            FlexDax(socket(), radio.localSocketAddress as InetSocketAddress).use { link ->
                link.start(rx, null, 1)
                link.sendAudioFrame(ShortArray(FlexDax.TX_FRAME_SAMPLES))
                radio.soTimeout = 150
                assertThrows(SocketTimeoutException::class.java) { radio.read() }
            }
        }
    }

    @Test fun smartLinkRegistersWithClientHandleFromBoundAudioSocket() {
        socket().use { radio ->
            val udp = socket()
            FlexDax(udp, radio.localSocketAddress as InetSocketAddress, wan = true).use { link ->
                link.registerWan(0xabcd1234.toInt())
                val packet = DatagramPacket(ByteArray(128), 128)
                radio.receive(packet)
                assertEquals(udp.localPort, packet.port)
                assertEquals("client udp_register handle=0xABCD1234",
                    String(packet.data, 0, packet.length, Charsets.US_ASCII))
                assertArrayEquals(packet.data.copyOf(packet.length), radio.read())
            }
        }
    }
}
