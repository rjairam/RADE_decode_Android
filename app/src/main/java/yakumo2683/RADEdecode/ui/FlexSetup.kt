// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import yakumo2683.RADEdecode.BuildConfig
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.flex.*

/** Screen state owned by the ViewModel. No password, token or callback URL in saved state. */
internal class FlexSetup(private val app: Application, private val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("flex_setup", Context.MODE_PRIVATE)
    var wan by mutableStateOf(prefs.getBoolean("wan", false))
    var host by mutableStateOf(prefs.getString("host", "").orEmpty())
    var port by mutableStateOf(prefs.getInt("port", 4992).toString())
    var channel by mutableStateOf(prefs.getInt("channel", 1).toString())
    var slice by mutableStateOf("")
    private var lanTx by mutableStateOf(prefs.getBoolean("allow_tx_lan", true))
    private var smartLinkTx by mutableStateOf(prefs.getBoolean("allow_tx_smartlink", true))
    var enableTx: Boolean
        get() = if (wan) smartLinkTx else lanTx
        set(value) {
            if (wan) smartLinkTx = value else lanTx = value
            prefs.edit().putBoolean(if (wan) "allow_tx_smartlink" else "allow_tx_lan", value).apply()
        }
    var lanRadios by mutableStateOf(listOf<FlexRadio>())
    var remoteRadios by mutableStateOf(listOf<SmartLinkRadio>())
    var serial by mutableStateOf("")
    // The password grant and the browser callback can require different registrations.
    var directLogin by mutableStateOf(BuildConfig.SMARTLINK_PASSWORD_REALM)
    var browserClientId by mutableStateOf(
        if (BuildConfig.SMARTLINK_PASSWORD_REALM) "" else BuildConfig.SMARTLINK_CLIENT_ID
    )
    val clientId get() = if (directLogin) BuildConfig.SMARTLINK_CLIENT_ID else browserClientId
    var pin by mutableStateOf("")
    var proposedPin by mutableStateOf("")
    var busy by mutableStateOf(false)
    var message by mutableStateOf("")
    var signedIn by mutableStateOf(false)
    var savedLogin by mutableStateOf(false)
    var actualSlice by mutableStateOf<Int?>(null)
    // A manual choice belongs to the current waveform and connection only.
    var manualMode by mutableStateOf<DigitalMode?>(null)
    var streaming by mutableStateOf(false)
    private var task: Job? = null

    private fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        task = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = e.message?.take(220) ?: "FlexRadio request failed."
            } finally {
                busy = false
                refreshSavedLogin()
            }
        }
    }

    suspend fun refreshSavedLogin() {
        val id = clientId
        savedLogin = false
        if (id.isBlank()) return
        val available = withContext(Dispatchers.IO) { SmartLink.hasSavedLogin(id, app) }
        if (id == clientId) savedLogin = available
    }

    fun cancel() {
        task?.cancel()
        if (!signedIn) SmartLink.signOut()
    }

    fun signOut() {
        cancel()
        perform { withContext(Dispatchers.IO) { SmartLink.forgetLogin(app) } }
        signedIn = false
        savedLogin = false
        remoteRadios = emptyList()
        selectRadio("")
        message = ""
    }

    fun discover() = perform {
        lanRadios = FlexDiscovery.discover()
        if (lanRadios.isEmpty()) message = "No broadcasts found. Enter the radio IP address manually."
    }

    fun selectRadio(radioSerial: String) {
        serial = radioSerial
        proposedPin = ""
        pin = if (serial.isBlank()) "" else prefs.getString("pin.$serial", "").orEmpty()
    }

    private fun showRadios(radios: List<SmartLinkRadio>) {
        signedIn = true
        remoteRadios = radios
        if (radios.isEmpty()) message = "No radios listed. Register the radio with SmartLink first."
        radios.singleOrNull()?.takeIf { it.reachable }?.let { selectRadio(it.serial) }
    }

    fun browser(rememberLogin: Boolean) = perform {
        check(!directLogin && browserClientId.isNotBlank()) { "Enter a client ID registered for browser sign-in." }
        showRadios(SmartLink.listRadios(browserClientId.trim(), rememberLogin, app) { url ->
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
    }

    fun login(email: String, password: String, rememberLogin: Boolean) = perform {
        check(BuildConfig.SMARTLINK_PASSWORD_REALM && directLogin)
        showRadios(SmartLink.listRadiosWithPassword(clientId.trim(), email.trim(), password, rememberLogin, app))
    }

    fun restore() = perform {
        showRadios(SmartLink.listRememberedRadios(clientId.trim(), app))
    }

    fun acceptPairing() {
        if (serial.isEmpty() || proposedPin.isEmpty()) return
        pin = proposedPin
        proposedPin = ""
        prefs.edit().putString("pin.$serial", pin).apply()
    }

    fun inspect() = perform {
        proposedPin = ""
        proposedPin = SmartLink.inspectLanFingerprint(host.trim(), serial)
    }

    fun settings(): FlexSettings? {
        if (channel.toIntOrNull() !in 1..8 || slice.isNotEmpty() && slice.toIntOrNull() !in 0..7) return null
        val normalized = pin.replace(":", "").filterNot { it.isWhitespace() }
        if (wan && (!signedIn || remoteRadios.none { it.serial == serial && it.reachable } ||
                !normalized.matches(Regex("[A-Fa-f0-9]{64}")))) return null
        if (!wan && (host.isBlank() || port.toIntOrNull() !in 1..65535)) return null
        return FlexSettings(host.trim(), if (wan) 4992 else port.toInt(), channel.toInt(),
            slice.toIntOrNull(), enableTx, if (wan) serial else null, if (wan) normalized else "")
    }

    fun connected(config: FlexSettings, index: Int?) {
        actualSlice = index
        prefs.edit().putBoolean("wan", wan).putString("host", host.trim())
            .putInt("port", port.toIntOrNull() ?: 4992).putInt("channel", config.daxChannel)
            .apply { if (wan) putString("pin.$serial", config.certificateSha256) }.apply()
    }
}
