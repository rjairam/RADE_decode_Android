// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Loopback radio. Deliberately publishes some status changes before the replies. */
internal class FakeFlexRadio(
    private val attach: Boolean = false,
    private val confirmTx: Boolean = true,
    private val sendStreamIds: Boolean = true,
    private val wan: Boolean = false,
    private val legacyTx: Boolean = false,
    private val restoreRadio: Boolean = false,
    private val rejectPower: Boolean = false
) : Closeable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port get() = server.localPort
    val commands = CopyOnWriteArrayList<String>()
    @Volatile var udpPort: Int = 0
    @Volatile var rfPower = 35
    @Volatile var holdPowerReadback = false
    @Volatile var rejectPowerReadback = false
    @Volatile private var radio: Socket? = null
    private val owner = if (attach) "0xFEDCBA98" else "0xAABBCCDD"

    fun connect() = Socket(server.inetAddress, port)
    fun send(line: String) {
        val socket = checkNotNull(radio)
        synchronized(socket) { socket.getOutputStream().write("$line\r\n".toByteArray()) }
    }

    private fun hello() {
        send("V1.4.0.0")
        send("HAABBCCDD")
    }

    private var dial = if (restoreRadio) "14.100000" else "14.236000"
    private var sideband = if (restoreRadio) "USB" else "DIGU"
    private var dax = if (attach) "1" else "0"

    private fun publishSlice() = send("S0|slice 2 in_use=1 RF_frequency=$dial client_handle=$owner index_letter=A mode=$sideband tx=1 active=1 dax=1")

    private fun publishTransmit() {
        send("S0|transmit dax=$dax tx_rf_power_changes_allowed=1")
        send("S0|transmit max_power_level=75 tune=0 tunepower=10")
        if (!holdPowerReadback) send("S0|transmit rfpower=$rfPower")
        // Saved band data can follow active settings, even when no active level was sent.
        send("S0|transmit band 2 band_name=80 rfpower=90 tunepower=15")
    }

    private val worker = thread(name = "simulated-FlexRadio", isDaemon = true) {
        try {
            server.accept().use { socket ->
                radio = socket
                if (!wan) hello()
                socket.getInputStream().bufferedReader().forEachLine { request ->
                    val seq = request.substringBefore('|').drop(1)
                    val cmd = request.substringAfter('|')
                    commands.add(cmd)
                    var result = ""
                    when {
                        cmd.startsWith("wan validate ") -> hello()
                        cmd.startsWith("client udpport ") -> udpPort = cmd.substringAfterLast(' ').toInt()
                        cmd == "sub client all" && attach ->
                            send("S0|client $owner connected client_id=ABCDEF12-ABCD-1234-5678-ABCDEF012345 station=Desk")
                        cmd.startsWith("client bind ") -> result = owner
                        cmd == "sub radio all" -> send("S0|interlock state=READY tx_client_handle=0x00000000 tx_allowed=1")
                        cmd == "sub tx all" -> {
                            if (rejectPowerReadback) {
                                send("R$seq|50000033|")
                                return@forEachLine
                            }
                            publishTransmit()
                        }
                        cmd == "meter list" -> result = "meter 12.src=TX-#12.nam=FWDPWR#12.unit=dBm#" +
                            "13.src=TX-#13.nam=REFPWR#13.unit=dBm#14.src=TX-#14.nam=SWR#14.unit=SWR#" +
                            "18.src=AMP#18.nam=FWD#18.unit=dBm#"
                        cmd == "sub slice all" && (attach || restoreRadio) -> publishSlice()
                        cmd == "slice list" && (attach || restoreRadio) -> result = "2 "
                        cmd.startsWith("slice create") -> {
                            publishSlice()
                            result = "2"
                        }
                        cmd.startsWith("slice tune 2 ") -> {
                            dial = cmd.split(" ")[3]
                            if (!restoreRadio) send("S0|slice 2 RF_frequency=$dial")
                        }
                        cmd.startsWith("slice set 2 ") -> {
                            if (cmd.contains("mode=")) sideband = cmd.substringAfter("mode=")
                            if (!restoreRadio) send("S0|slice 2 " + cmd.substringAfter("slice set 2 "))
                        }
                        cmd.startsWith("transmit set rfpower=") -> {
                            if (rejectPower) {
                                send("R$seq|50000033|")
                                return@forEachLine
                            }
                            // Acknowledge silently. Only a status refresh reports the new level.
                            rfPower = cmd.substringAfterLast('=').toInt()
                        }
                        cmd.startsWith("transmit set dax=") -> {
                            dax = cmd.substringAfterLast('=')
                            send("S0|transmit dax=$dax")
                        }
                        cmd.startsWith("transmit set ") -> send("S0|transmit " + cmd.substringAfter("transmit set "))
                        cmd.startsWith("stream create type=dax_") -> {
                            val tx = cmd.contains("dax_tx")
                            val id = if (tx) "84000013" else "84000012"
                            val desc = if (tx) "type=dax_tx tx=0" else "type=dax_rx dax_channel=1 slice=2"
                            send("S0|stream 0x$id $desc client_handle=0xAABBCCDD")
                            if (sendStreamIds) result = id
                        }
                        cmd.startsWith("stream set ") && legacyTx -> {
                            send("R$seq|50000016|")
                            return@forEachLine
                        }
                        cmd.startsWith("stream set ") || cmd.startsWith("dax audio set ") ->
                            send("S0|stream 0x84000013 " + cmd.substringAfterLast(' '))
                        cmd == "xmit 1" && confirmTx ->
                            send("S0|interlock state=TRANSMITTING tx_client_handle=$owner source=SW")
                        cmd == "xmit 0" ->
                            send("S0|interlock state=READY tx_client_handle=0x00000000")
                    }
                    send("R$seq|0|$result")
                }
            }
        } catch (_: java.net.SocketException) {
            // A test can disconnect during any command.
        }
    }

    override fun close() {
        server.close()
        radio?.close()
        worker.join(1_000)
    }
}
