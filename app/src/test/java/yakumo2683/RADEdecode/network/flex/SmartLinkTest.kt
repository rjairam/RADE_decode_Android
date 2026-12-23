// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class SmartLinkTest {
    @Test fun directLoginUsesFormBodyAndNoClientSecret() {
        val marker = java.util.UUID.randomUUID().toString() + " +&="
        val form = SmartLinkAuth.passwordForm("example", " test@example.org ", marker)
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("http://auth0.com/oauth/grant-type/password-realm", fields["grant_type"])
        assertEquals("Username-Password-Authentication", fields["realm"])
        assertEquals("test@example.org", fields["username"])
        assertEquals(marker, fields["password"])
        assertNull(fields["client_secret"])
        assertFalse(form.toString().contains(marker))
        assertThrows(IllegalArgumentException::class.java) {
            SmartLinkAuth.passwordForm("", "test@example.org", marker)
        }
    }

    @Test fun browserUsesPkceAndOnlyReturnsAnAuthorizationCode() {
        // Public test vector from RFC 7636 Appendix B.
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val url = SmartLinkAuth.authorizeUrl("unit-test", "secret-state", "nonce", verifier).toHttpUrl()
        assertEquals("https", url.scheme)
        assertEquals("frtest.auth0.com", url.host)
        assertEquals("/authorize", url.encodedPath)
        assertEquals("http://127.0.0.1:42193/callback", url.queryParameter("redirect_uri"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", url.queryParameter("code_challenge"))
        assertEquals("nonce", url.queryParameter("nonce"))
        assertFalse(url.toString().contains(verifier))
        assertNull(url.queryParameter("client_secret"))
    }

    @Test fun callbackRejectsWrongHostStatePathAndDuplicates() {
        val target = "/callback?code=one%2Btwo&state=right"
        fun read(path: String, host: String = "127.0.0.1:42193") = SmartLinkAuth.callbackCode(path, host, "right")
        assertEquals("one+two", read(target))
        assertNull(read(target, "evil.example"))
        assertNull(read(target.replace("right", "wrong")))
        assertNull(read(target.replace("/callback", "/other")))
        assertNull(read("$target&code=another"))
        assertNull(read("$target&state=right"))
        assertNull(read("$target#token"))
        assertNull(read("/callback?state=right&id_token=ignored"))
        assertEquals("", read("/callback?state=right&error=access_denied"))
    }

    @Test fun brokerMatchesSerialAndChoosesOnlyCompleteEndpointPairs() {
        val input = Buffer().writeUtf8(
            "application info public_ip=192.0.2.18\r\n" +
                "radio list radio_name=Home\u007fRadio model=FLEX-6600 serial=123-1 public_ip=203.0.113.2 " +
                "public_tls_port=21200 public_udp_port=22200 public_upnp_tls_port=21000 public_upnp_udp_port=22000|" +
                "name=Other serial=123-2 public_ip=203.0.113.3 public_tls_port=21999 public_udp_port=-1 " +
                "public_upnp_tls_port=21001 public_upnp_udp_port=22001|" +
                "serial=123-3 public_ip=203.0.113.4 public_tls_port=21201 public_upnp_udp_port=22001|" +
                "serial=123-4 public_ip=127.0.0.1 public_tls_port=21202 public_udp_port=22001|model=missing\r\n" +
                "radio connect_ready handle=ignore serial=123-2\n" +
                "radio connect_ready serial=123-1 handle=0xA0199\n"
        )
        val output = Buffer()
        val broker = SmartLinkBroker(input, output)
        broker.register("fake.jwt.payload")
        val radios = broker.radios()
        assertEquals(4, radios.size)
        assertEquals(SmartLinkRadio("123-1", "Home Radio", "FLEX-6600", "203.0.113.2", 21200, 22200), radios[0])
        assertEquals(SmartLinkRadio("123-2", "Other", "", "203.0.113.3", 21001, 22001), radios[1])
        assertFalse(radios[2].reachable)
        assertFalse(radios[3].reachable)
        assertEquals("0xA0199", broker.connectHandle("123-1"))
        assertEquals("application register name=RADEdecode platform=Android token=fake.jwt.payload\n" +
            "application connect serial=123-1 hole_punch_port=0\n", output.readUtf8())
    }

    @Test fun acceptsOpaqueTwoPartHandleButRejectsEmptyPartsAndExtraCommands() {
        val handle = "realm|" + "x".repeat(61)
        fun broker(value: String) = SmartLinkBroker(
            Buffer().writeUtf8("radio connect_ready serial=123-1 handle=$value\n"), Buffer()
        )
        assertEquals(handle, broker(handle).connectHandle("123-1"))
        for (invalid in listOf("", "|second", "first|", "a|b|c", "x".repeat(513))) {
            assertThrows(IOException::class.java) { broker(invalid).connectHandle("123-1") }
        }
        for (invalid in listOf("a|b\nxmit 1", "a|b\rc", "a|b c", "a|b\u0000")) {
            assertFalse(validWanHandle(invalid))
        }
    }

    @Test fun noRadiosAndFailuresDoNotLeakBrokerContents() {
        assertTrue(SmartLinkBroker(Buffer().writeUtf8("radio list \n"), Buffer()).radios().isEmpty())
        for (message in listOf("application registration_invalid token=private\n", "truncated response token=private")) {
            val broker = SmartLinkBroker(Buffer().writeUtf8(message), Buffer())
            val error = assertThrows(IOException::class.java) { broker.radios() }
            assertFalse(error.message.orEmpty().contains("private"))
        }
    }

    @Test fun commandFieldsMustNotInjectMessages() {
        val output = Buffer()
        val broker = SmartLinkBroker(Buffer(), output)
        assertThrows(IllegalArgumentException::class.java) { broker.register("ok\ncommand") }
        assertThrows(IllegalArgumentException::class.java) { broker.connectHandle("one\ncommand") }
        assertEquals(0L, output.size)
    }

    @Test fun pairingRequiresPrivateLanAndAFullLeafFingerprint() {
        val hex = "AB".repeat(32)
        assertEquals(hex, SmartLinkTls.normalizePin(hex.lowercase().chunked(2).joinToString(":")))
        for (pin in listOf("", "01:23", "x".repeat(64))) {
            assertThrows(IllegalArgumentException::class.java) { SmartLinkTls.normalizePin(pin) }
        }
        for (host in listOf("localhost", "127.0.0.1", "::1", "198.51.100.8", "010.0.0.1")) {
            assertThrows(IllegalArgumentException::class.java) { SmartLinkTls.inspectLanFingerprint(host) }
        }
    }

    @Test fun trustRequiresExactLeafAndReadOnlyInspectionRejectsTheHandshake() {
        // Use a public certificate from the test JVM. No real device, network or signing keys.
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        managers.init(null as KeyStore?)
        val leaf = managers.trustManagers.filterIsInstance<X509TrustManager>().first().acceptedIssuers.first()
        val chain = arrayOf(leaf)
        val inspect = SmartLinkTls.RadioTrust(null)
        assertThrows(CertificateException::class.java) { inspect.checkServerTrusted(chain, "RSA") }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            .joinToString("") { "%02X".format(it) }
        assertEquals(fingerprint, inspect.observed)
        SmartLinkTls.RadioTrust(fingerprint).checkServerTrusted(chain, "RSA")
        assertThrows(CertificateException::class.java) {
            SmartLinkTls.RadioTrust("00".repeat(32)).checkServerTrusted(chain, "RSA")
        }
    }

    @Test fun storedTokenIsAuthenticatedAndBoundToItsClient() {
        val key = KeyGenerator.getInstance("AES").run { init(256); generateKey() }
        val binding = ByteArray(32) { 1 }
        val token = "test-refresh-value"
        val first = SmartLinkStore.seal(token, binding, key)
        val second = SmartLinkStore.seal(token, binding, key)
        assertFalse(first.contentEquals(second))
        assertFalse(String(first, Charsets.UTF_8).contains(token))
        assertEquals(token, SmartLinkStore.open(first, binding, key))
        val other = ByteArray(32) { 2 }
        assertThrows(IllegalArgumentException::class.java) { SmartLinkStore.open(first, other, key) }
        assertThrows(AEADBadTagException::class.java) {
            SmartLinkStore.open(other + first.copyOfRange(32, first.size), other, key)
        }
    }
}
