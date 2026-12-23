// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

internal object SmartLinkTls {
    private const val BROKER = "smartlink.flexradio.com"

    private fun octets(host: String): List<Int>? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        return parts.map {
            val value = it.toIntOrNull() ?: return null
            if (value !in 0..255 || value.toString() != it) return null
            value
        }
    }

    private fun privateLan(ip: List<Int>) =
        ip[0] == 10 || ip[0] == 172 && ip[1] in 16..31 || ip[0] == 192 && ip[1] == 168

    internal fun isPublicIpv4(host: String): Boolean {
        val ip = octets(host) ?: return false
        return !privateLan(ip) && ip[0] in 1..223 && ip[0] != 127 &&
            !(ip[0] == 169 && ip[1] == 254) && !(ip[0] == 100 && ip[1] in 64..127)
    }

    fun normalizePin(value: String): String {
        val pin = value.trim().replace(":", "").replace(" ", "").uppercase(Locale.ROOT)
        require(pin.matches(Regex("[0-9A-F]{64}"))) {
            "Pair on your trusted LAN or enter the radio’s SHA-256 certificate fingerprint."
        }
        return pin
    }

    private fun open(host: String, port: Int, factory: SSLSocketFactory, checkHost: Boolean): SSLSocket {
        val tcp = Socket()
        try {
            tcp.connect(InetSocketAddress(host, port), 8_000)
            tcp.soTimeout = 10_000
            val tls = factory.createSocket(tcp, host, port, true) as SSLSocket
            tls.soTimeout = 10_000
            tls.enabledProtocols = tls.enabledProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            if (checkHost) tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.startHandshake()
            return tls
        } catch (e: Throwable) {
            runCatching { tcp.close() }
            throw e
        }
    }

    // SmartLink itself uses the platform CA store AND hostname verification.
    fun broker(): SSLSocket = open(BROKER, 443, SSLSocketFactory.getDefault() as SSLSocketFactory, true)

    // The radio presents a self-signed certificate. Authenticate its exact leaf,
    // independent of changes to its broker-provided public IP or forwarded port.
    internal class RadioTrust(private val expected: String?) : X509TrustManager {
        var observed: String? = null
            private set

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("Client certificates are not supported.")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull() ?: throw CertificateException("Missing radio certificate.")
            val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                .joinToString("") { "%02X".format(Locale.ROOT, it) }
            observed = digest
            if (expected == null || expected != digest) {
                throw CertificateException("Radio certificate does not match the paired fingerprint.")
            }
        }

        fun factory(): SSLSocketFactory = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(this@RadioTrust), null)
        }.socketFactory
    }

    /** Only for explicit user-initiated pairing on the radio's trusted LAN. */
    fun inspectLanFingerprint(host: String): String {
        require(octets(host)?.let(::privateLan) == true) {
            "Enter the radio’s private IPv4 address while connected to its trusted LAN."
        }
        val trust = RadioTrust(null)
        try {
            // Reading the leaf aborts the handshake. Never send application data during pairing.
            open(host, 4994, trust.factory(), false).close()
        } catch (e: IOException) {
            return trust.observed ?: throw IOException("Cannot read the radio certificate on LAN TCP 4994. Check SmartLink setup.", e)
        }
        throw IOException("Could not inspect the radio certificate.")
    }

    fun radio(radio: SmartLinkRadio, pin: String): SSLSocket {
        require(isPublicIpv4(radio.host) && radio.tcpPort in 1..65535) { "Invalid SmartLink radio endpoint." }
        val trust = RadioTrust(normalizePin(pin))
        try {
            return open(radio.host, radio.tcpPort, trust.factory(), false).apply { soTimeout = 0 }
        } catch (e: IOException) {
            if (trust.observed != null && trust.observed != pin) {
                throw IOException("SmartLink certificate mismatch. Verify the radio on its trusted LAN before pairing again.")
            }
            throw e
        }
    }
}
