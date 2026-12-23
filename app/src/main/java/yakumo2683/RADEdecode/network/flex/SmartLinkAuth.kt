// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.source
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Use the system browser by default. The optional trusted-client flow uses the same fixed issuer. */
internal object SmartLinkAuth {
    private const val ISSUER = "https://frtest.auth0.com/"
    private const val PORT = 42193
    private const val AUTHORITY = "127.0.0.1:$PORT"
    const val REDIRECT_URI = "http://$AUTHORITY/callback"
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    // Do not use a data class. Its generated toString() would expose both tokens.
    class Session(
        val clientId: String, val subject: String, val idToken: String,
        val expires: Long, val refreshToken: String?
    )

    private fun randomValue() = encoder.encodeToString(ByteArray(32).also(random::nextBytes))

    internal fun challenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    internal fun authorizeUrl(clientId: String, state: String, nonce: String, verifier: String) =
        "${ISSUER}authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", "openid profile email offline_access")
            .addQueryParameter("redirect_uri", REDIRECT_URI)
            .addQueryParameter("state", state)
            .addQueryParameter("nonce", nonce)
            .addQueryParameter("code_challenge", challenge(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .build().toString()

    private fun checkClient(clientId: String) {
        require(clientId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            "Enter a SmartLink native client ID issued by FlexRadio."
        }
    }

    /** Only enabled in builds explicitly configured for this FlexRadio grant. */
    fun loginWithPassword(clientId: String, email: String, password: String): Session =
        exchange(passwordForm(clientId, email, password), clientId, null, null)

    internal fun passwordForm(clientId: String, email: String, password: String): FormBody {
        checkClient(clientId)
        require(email.isNotBlank() && password.isNotEmpty()) { "Enter your SmartLink email and password." }
        return FormBody.Builder().add("client_id", clientId)
            .add("grant_type", "http://auth0.com/oauth/grant-type/password-realm")
            .add("realm", "Username-Password-Authentication")
            .add("scope", "openid profile email offline_access")
            .add("username", email.trim())
            .add("password", password)
            .build()
    }

    suspend fun login(clientId: String, openBrowser: (String) -> Unit, checkActive: () -> Unit): Session {
        checkClient(clientId)
        val verifier = randomValue()
        val state = randomValue()
        val nonce = randomValue()
        val code = ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 500
            withContext(Dispatchers.Main.immediate) {
                checkActive()
                openBrowser(authorizeUrl(clientId, state, nonce, verifier))
            }
            awaitCallback(server, state, checkActive)
        }
        currentCoroutineContext().ensureActive()
        checkActive()
        val form = FormBody.Builder().add("client_id", clientId)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", REDIRECT_URI)
            .add("code", code).add("code_verifier", verifier).build()
        return exchange(form, clientId, nonce, null)
    }

    private suspend fun awaitCallback(server: ServerSocket, state: String, checkActive: () -> Unit): String {
        val start = System.nanoTime()
        while (System.nanoTime() - start < TimeUnit.MINUTES.toNanos(3)) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val peer = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            val result = peer.use {
                it.soTimeout = 2_000
                try { handleRequest(it, state) } catch (_: IOException) { null }
            } ?: continue
            return result.ifEmpty { throw IOException("SmartLink sign-in was declined.") }
        }
        throw IOException("SmartLink sign-in timed out. Please try again.")
    }

    // null means an unrelated request (e.g. browser prefetch), empty means an OAuth error.
    internal fun callbackCode(target: String, host: String?, state: String): String? {
        if (host != AUTHORITY || !target.startsWith("/callback?") || '#' in target) return null
        val url = "http://$AUTHORITY$target".toHttpUrlOrNull() ?: return null
        if (url.queryParameterValues("state") != listOf(state)) return null
        if ("error" in url.queryParameterNames) return ""
        return url.queryParameterValues("code").singleOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun handleRequest(socket: Socket, state: String): String? {
        val input = socket.source().buffer()
        input.timeout().deadline(2, TimeUnit.SECONDS)
        val request = input.readUtf8LineStrict(8192).split(' ')
        if (request.size != 3 || request[0] != "GET") return null
        var host: String? = null
        var remaining = 16_384L
        while (remaining > 0) {
            val header = input.readUtf8LineStrict(remaining)
            if (header.isEmpty()) break
            remaining -= header.length + 2
            if (header.startsWith("Host:", ignoreCase = true)) {
                if (host != null) return null
                host = header.substringAfter(':').trim()
            }
        }
        if (remaining <= 0) return null
        val code = callbackCode(request[1], host, state)
        val status = if (code == null) "400 Bad Request" else "200 OK"
        val text = if (code.isNullOrEmpty()) "Sign-in was not completed." else "Return to RADE Connect to finish signing in."
        val response = "HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n$text"
        socket.getOutputStream().write(response.toByteArray())
        return code
    }

    fun current(session: Session): Session {
        if (session.expires > System.currentTimeMillis() / 1000 + 10) return session
        val refresh = session.refreshToken ?: throw IOException("SmartLink session expired. Sign in again.")
        return refresh(session.clientId, refresh, session.subject)
    }

    fun refresh(clientId: String, token: String, subject: String? = null): Session {
        checkClient(clientId)
        val form = FormBody.Builder().add("client_id", clientId)
            .add("grant_type", "refresh_token").add("refresh_token", token).build()
        return exchange(form, clientId, null, subject, token)
    }

    private fun exchange(form: FormBody, clientId: String, nonce: String?, previousSubject: String?, previousRefresh: String? = null): Session {
        val request = Request.Builder().url("${ISSUER}oauth/token").post(form).build()
        val body = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("SmartLink sign-in failed (HTTP ${response.code}). Check the client registration or sign in again.")
            response.body?.string() ?: throw IOException("No SmartLink token response.")
        }
        // OIDC Core 3.1.3.7 (6): only accept ID tokens directly from the authenticated
        // HTTPS token endpoint. Never accept a token from a redirect, file or UI field.
        // SmartLink validates this ID token on registration, not the OAuth access token.
        return try {
            val json = JSONObject(body)
            val token = json.getString("id_token")
            val parts = token.split('.')
            require(parts.size == 3 && parts.all { it.matches(Regex("[A-Za-z0-9_-]+")) })
            fun part(i: Int) = JSONObject(String(Base64.getUrlDecoder().decode(parts[i]), Charsets.UTF_8))
            require(part(0).getString("alg") == "RS256")
            val claims = part(1)
            val now = System.currentTimeMillis() / 1000
            require(claims.getString("iss") == ISSUER && claims.getString("aud") == clientId)
            require(!claims.has("azp") || claims.getString("azp") == clientId)
            require(claims.getLong("exp") > now && claims.getLong("iat") <= now + 60)
            require(nonce == null || claims.getString("nonce") == nonce)
            val subject = claims.getString("sub")
            require(subject.isNotBlank() && (previousSubject == null || previousSubject == subject))
            val refresh = (json.opt("refresh_token") as? String)?.takeIf { it.isNotBlank() } ?: previousRefresh
            Session(clientId, subject, token, claims.getLong("exp"), refresh)
        } catch (_: Exception) {
            // JSON errors may include the raw response. Never forward them to logs or UI.
            throw IOException("SmartLink returned an invalid or expired ID token. Check device time and sign in again.")
        }
    }
}
