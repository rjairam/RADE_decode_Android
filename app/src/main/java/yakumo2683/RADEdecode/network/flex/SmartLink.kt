// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSink
import okio.BufferedSource
import okio.buffer
import okio.sink
import okio.source
import java.io.EOFException
import java.io.IOException
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class SmartLinkRadio(
    val serial: String, val nickname: String, val model: String,
    val host: String, val tcpPort: Int, val udpPort: Int
) {
    val reachable get() = host.isNotEmpty() && tcpPort > 0 && udpPort > 0
}

/**
 * The caller owns [socket]. Send "wan validate handle=<wanHandle>" as the first
 * command and use UDP client registration instead of LAN client udpport.
 * Never print a connection handle or a validation command to a log.
 */
class SmartLinkConnection(
    val socket: Socket, val host: String, val udpPort: Int, val wanHandle: String
)

/** Re-read the radio's public endpoints at connect time. Keep only explicitly remembered grants. */
object SmartLink {
    private class Login(val store: SmartLinkStore?) {
        var session: SmartLinkAuth.Session? = null
    }
    private val login = AtomicReference<Login?>()
    private val gate = Mutex()

    fun signOut() {
        login.set(null)
    }

    fun hasSavedLogin(clientId: String, context: Context): Boolean =
        SmartLinkStore(context.noBackupFilesDir, clientId.trim()).hasSavedLogin()

    fun forgetLogin(context: Context) {
        signOut()
        SmartLinkStore(context.noBackupFilesDir, "").forget()
    }

    private fun checkLogin(active: Login) {
        if (login.get() !== active) throw IOException("SmartLink signed out. Sign in again.")
    }

    suspend fun listRadios(clientId: String, openBrowser: (String) -> Unit): List<SmartLinkRadio> =
        discover(clientId, remember = false, context = null) { _, check ->
            SmartLinkAuth.login(clientId.trim(), openBrowser, check)
        }

    suspend fun listRadios(clientId: String, remember: Boolean, context: Context, openBrowser: (String) -> Unit) =
        discover(clientId, remember, context) { _, check -> SmartLinkAuth.login(clientId.trim(), openBrowser, check) }

    suspend fun listRadiosWithPassword(
        clientId: String, email: String, password: String, remember: Boolean, context: Context
    ) = discover(clientId, remember, context) { _, _ ->
        SmartLinkAuth.loginWithPassword(clientId.trim(), email, password)
    }

    suspend fun listRememberedRadios(clientId: String, context: Context) =
        discover(clientId, remember = true, context) { store, _ ->
            SmartLinkAuth.refresh(clientId.trim(), checkNotNull(store).load())
        }

    private suspend fun discover(
        clientId: String, remember: Boolean, context: Context?,
        authenticate: suspend (SmartLinkStore?, () -> Unit) -> SmartLinkAuth.Session
    ): List<SmartLinkRadio> {
        val store = context?.let { SmartLinkStore(it.noBackupFilesDir, clientId.trim()) }
        val active = Login(store.takeIf { remember })
        login.set(active)
        try {
            return withContext(Dispatchers.IO) {
                gate.withLock {
                    checkLogin(active)
                    val session = authenticate(store) { checkLogin(active) }
                    currentCoroutineContext().ensureActive()
                    checkLogin(active)
                    if (remember) {
                        val token = session.refreshToken
                            ?: throw IOException("No refresh token provided. Sign in without Remember or check the registration.")
                        store?.save(token) { checkLogin(active) }
                    } else if (store?.hasSavedLogin() == true) {
                        store.forget()
                    }
                    checkLogin(active)
                    val radios = withBroker(session) { it.radios() }
                    currentCoroutineContext().ensureActive()
                    checkLogin(active)
                    active.session = session
                    radios
                }
            }
        } catch (e: Throwable) {
            login.compareAndSet(active, null)
            throw e
        }
    }

    // Some radios close even a LAN TLS handshake until the broker signals
    // connect_ready. This request is for inspection only. Discard its handle
    // and request a new one after the operator verifies the fingerprint.
    suspend fun inspectLanFingerprint(lanHost: String, serial: String): String =
        withReadyRadio(serial) { _, _ -> SmartLinkTls.inspectLanFingerprint(lanHost.trim()) }

    suspend fun connect(serial: String, certificateSha256: String): SmartLinkConnection {
        val pin = SmartLinkTls.normalizePin(certificateSha256)
        var socket: Socket? = null
        try {
            return withReadyRadio(serial) { radio, handle ->
                val tls = SmartLinkTls.radio(radio, pin)
                socket = tls
                SmartLinkConnection(tls, radio.host, radio.udpPort, handle)
            }
        } catch (e: Throwable) {
            // A dispatcher hop can deliver cancellation after the TLS handshake.
            runCatching { socket?.close() }
            throw e
        }
    }

    private suspend fun <T> withReadyRadio(serial: String, block: (SmartLinkRadio, String) -> T): T {
        val active = login.get() ?: throw IOException("Sign in to SmartLink first.")
        return withContext(Dispatchers.IO) {
            gate.withLock {
                checkLogin(active)
                val previous = active.session ?: throw IOException("Sign in to SmartLink first.")
                val session = SmartLinkAuth.current(previous)
                // Persist rotated refresh tokens immediately, even if the radio is offline.
                if (session.refreshToken != null && session.refreshToken != previous.refreshToken) {
                    active.store?.save(session.refreshToken) { checkLogin(active) }
                }
                active.session = session
                currentCoroutineContext().ensureActive()
                checkLogin(active)
                withBroker(session) { broker ->
                    val radio = broker.radios().singleOrNull { it.serial == serial }
                        ?: throw IOException("The selected radio is no longer listed on SmartLink.")
                    if (!radio.reachable) throw IOException("SmartLink requires a working forwarded or UPnP port pair.")
                    currentCoroutineContext().ensureActive()
                    checkLogin(active)
                    val handle = broker.connectHandle(radio.serial)
                    currentCoroutineContext().ensureActive()
                    checkLogin(active)
                    val result = block(radio, handle)
                    currentCoroutineContext().ensureActive()
                    checkLogin(active)
                    result
                }
            }
        }
    }

    private inline fun <T> withBroker(session: SmartLinkAuth.Session, block: (SmartLinkBroker) -> T): T =
        SmartLinkTls.broker().use { socket ->
            val broker = SmartLinkBroker(socket.source().buffer(), socket.sink().buffer())
            broker.register(session.idToken)
            block(broker)
        }
}

/** Line protocol from the SmartLink API guide. No raw token, handle or broker line logging. */
internal class SmartLinkBroker(private val input: BufferedSource, private val output: BufferedSink) {
    fun register(idToken: String) {
        require(idToken.matches(Regex("[a-zA-Z0-9_.-]+"))) { "Invalid SmartLink token format." }
        send("application register name=RADEdecode platform=Android token=$idToken")
    }

    private fun send(line: String) {
        output.writeUtf8(line).writeUtf8("\n").flush()
    }

    private fun <T : Any> receive(parse: (String) -> T?): T {
        input.timeout().deadline(15, TimeUnit.SECONDS)
        while (true) {
            val line = try {
                input.readUtf8LineStrict(256 * 1024L).trim()
            } catch (_: EOFException) {
                throw IOException("SmartLink closed the connection or sent an invalid message.")
            }
            when {
                line.startsWith("application registration_invalid") ->
                    throw IOException("SmartLink rejected registration. Check the client ID and sign in again.")
                line.startsWith("radio connect_failed") || line.startsWith("radio connect_error") ->
                    throw IOException("SmartLink could not connect to the selected radio.")
                else -> parse(line)?.let { return it }
            }
        }
    }

    private fun fields(part: String) = part.split(' ').filter { '=' in it }
        .associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun parseRadio(part: String): SmartLinkRadio? {
        val fields = fields(part)
        val serial = fields["serial"]?.takeIf { it.matches(SERIAL) } ?: return null
        val name = fields["radio_name"] ?: fields["name"].orEmpty()
        val ip = fields["public_ip"].orEmpty().takeIf(SmartLinkTls::isPublicIpv4).orEmpty()
        fun port(key: String) = fields[key]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0
        var tcp = port("public_tls_port")
        var udp = port("public_udp_port")
        if (tcp == 0 || udp == 0) {
            // Never combine half a manual port pair with half a UPnP pair.
            tcp = port("public_upnp_tls_port")
            udp = port("public_upnp_udp_port")
        }
        return SmartLinkRadio(serial, name.replace('\u007f', ' '), fields["model"].orEmpty(), ip, tcp, udp)
    }

    fun radios(): List<SmartLinkRadio> = receive { line ->
        when {
            line == "radio list" -> emptyList()
            line.startsWith("radio list ") -> line.removePrefix("radio list ").split('|').mapNotNull(::parseRadio)
            else -> null
        }
    }

    fun connectHandle(serial: String): String {
        require(serial.matches(SERIAL)) { "Invalid SmartLink serial." }
        send("application connect serial=$serial hole_punch_port=0")
        return receive { line ->
            if (!line.startsWith("radio connect_ready ")) return@receive null
            val fields = fields(line)
            if (fields["serial"] != serial) return@receive null
            fields["handle"]?.takeIf(::validWanHandle)
                ?: throw IOException("SmartLink returned a missing or invalid connection handle.")
        }
    }

    private companion object {
        val SERIAL = Regex("[A-Za-z0-9-]{1,80}")
    }
}

// A connect_ready handle can contain a single internal pipe. Keep it intact
// across broker parsing and WAN validation, excluding whitespace and controls.
private val wanHandlePattern = Regex("[A-Za-z0-9_.+/=-]+(?:[|][A-Za-z0-9_.+/=-]+)?")
internal fun validWanHandle(value: String) = value.length in 1..512 && wanHandlePattern.matches(value)
