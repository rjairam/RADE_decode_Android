// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import yakumo2683.RADEdecode.BuildConfig
import yakumo2683.RADEdecode.ui.theme.*

@Composable
internal fun FlexRigPanel(flex: FlexSetup, connected: Boolean, connecting: Boolean, running: Boolean) {
    val editable = !connecting && !connected && !flex.busy
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("Local network", "SmartLink").forEachIndexed { i, label ->
            FilterChip(selected = flex.wan == (i == 1), enabled = editable,
                onClick = {
                    flex.wan = i == 1
                    flex.message = ""
                    flex.enableTx = false
                }, label = { Text(label) })
        }
    }
    if (connected) {
        val slice = flex.actualSlice ?: "…"
        Text("Slice $slice  ·  DAX ${flex.channel}  ·  " +
            if (flex.enableTx) "RX and TX" else "Receive only", color = Cyan400)
        Text(if (flex.streaming) "DAX audio received" else "Waiting for DAX audio · Tuning is available",
            color = if (flex.streaming) GreenBright else Amber400)
    } else if (!connecting) {
        if (flex.wan) SmartLinkPanel(flex, editable) else {
            OutlinedButton(onClick = flex::discover, enabled = editable) { Text("Discover radios") }
            flex.lanRadios.forEach { radio ->
                FilterChip(flex.host == radio.host, onClick = {
                    flex.host = radio.host
                    flex.port = radio.port.toString()
                    flex.enableTx = false
                }, enabled = editable, label = { Text("${radio.nickname.ifBlank { radio.model }} · ${radio.host}") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlexField("Radio IP or host", flex.host, editable, Modifier.weight(2f)) { flex.host = it }
                FlexField("TCP port", flex.port, editable, Modifier.weight(1f), KeyboardType.Number) {
                    flex.port = it.filter(Char::isDigit).take(5)
                }
            }
        }
        if (flex.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = flex::cancel) { Text("Cancel") }
        }
        if (!flex.wan || flex.serial.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlexField("DAX RX (1–8)", flex.channel, editable, Modifier.weight(1f), KeyboardType.Number) {
                    flex.channel = it.filter { c -> c in '1'..'8' }.take(1)
                }
                FlexField("Slice ID (0–7)", flex.slice, editable, Modifier.weight(1f), KeyboardType.Number) {
                    flex.slice = it.filter { c -> c in '0'..'7' }.take(1)
                }
            }
            Hint(if (flex.slice.isEmpty()) "Leave Slice ID blank for a standalone station. Use a free DAX channel."
                else "Attach to the radio’s numeric slice ID. Match its DAX channel and confirm the digital mode and TX selection in SmartSDR.")
            Toggle("Allow transmit for this connection", flex.enableTx, editable) { flex.enableTx = it }
            if (flex.enableTx) Hint("Check frequency, antenna, drive and radio TX timeout before using PTT. Maximum over is 3 minutes.", true)
        }
        if (running) Hint("Stop the receiver before connecting to a FlexRadio.", true)
    }
    if (flex.message.isNotEmpty()) Hint(flex.message, true)
}

@Composable
private fun SmartLinkPanel(flex: FlexSetup, editable: Boolean) {
    LaunchedEffect(flex.clientId) { flex.refreshSavedLogin() }
    if (!flex.signedIn) {
        var email by remember { mutableStateOf("") }
        // Never use rememberSaveable or persist these fields across screen changes.
        var password by remember { mutableStateOf("") }
        var rememberLogin by remember { mutableStateOf(false) }
        var direct by remember { mutableStateOf(BuildConfig.SMARTLINK_PASSWORD_REALM) }
        if (BuildConfig.SMARTLINK_PASSWORD_REALM) {
            Toggle("Use email and password", direct, editable) {
                direct = it
                password = ""
                flex.clientId = BuildConfig.SMARTLINK_CLIENT_ID
            }
        }
        if (direct) {
            Hint("Only sign in on a trusted build. Credentials go directly to FlexRadio’s Auth0 service.")
            FlexField("SmartLink email", email, editable, type = KeyboardType.Email) { email = it }
            FlexField("Password", password, editable, type = KeyboardType.Password) { password = it }
        } else {
            FlexField("Public OAuth client ID", flex.clientId, editable) { flex.clientId = it.trim() }
            Hint("Browser login requires a registered client with the callback http://127.0.0.1:42193/callback")
        }
        Toggle("Remember login on this device", rememberLogin, editable) { rememberLogin = it }
        Button(onClick = {
            if (direct) flex.login(email, password, rememberLogin) else flex.browser(rememberLogin)
            email = ""
            password = ""
        }, enabled = editable && flex.clientId.isNotBlank() &&
            (!direct || email.isNotBlank() && password.isNotEmpty())) {
            Text(if (direct) "Sign in" else "Open browser")
        }
        if (flex.savedLogin) {
            OutlinedButton(onClick = flex::restore, enabled = editable) { Text("Use saved login") }
            TextButton(onClick = flex::signOut, enabled = editable) { Text("Forget saved login") }
        }
        return
    }
    TextButton(onClick = flex::signOut, enabled = editable) { Text("Sign out and forget login") }
    for (radio in flex.remoteRadios) {
        FilterChip(flex.serial == radio.serial, onClick = { flex.selectRadio(radio.serial) },
            enabled = editable && radio.reachable, label = {
                Text("${radio.nickname.ifBlank { radio.model }} · ${radio.serial}" +
                    if (radio.reachable) "" else " · No forwarded ports")
            })
    }
    if (flex.serial.isEmpty()) return
    FlexField("Radio certificate SHA-256", flex.pin, editable) { flex.pin = it.trim() }
    if (flex.pin.isBlank()) {
        Hint("Pair once on a trusted home network or enter the verified radio fingerprint above.")
        FlexField("Radio LAN IP", flex.host, editable) { flex.host = it; flex.proposedPin = "" }
        OutlinedButton(onClick = flex::inspect, enabled = editable && flex.host.isNotBlank()) {
            Text("Read LAN certificate")
        }
        if (flex.proposedPin.isNotEmpty()) {
            Hint("Confirm this fingerprint belongs to ${flex.serial} before saving.")
            Text(flex.proposedPin, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = flex::acceptPairing, enabled = editable) { Text("Save verified fingerprint") }
        }
    }
}

@Composable
private fun FlexField(
    title: String, value: String, enabled: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(), type: KeyboardType = KeyboardType.Ascii,
    change: (String) -> Unit
) {
    OutlinedTextField(value = value, onValueChange = change, label = { Text(title) },
        enabled = enabled, singleLine = true, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
private fun Toggle(label: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = value, onCheckedChange = change, enabled = enabled)
    }
}

@Composable
private fun Hint(text: String, warning: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (warning) Amber400 else OnSurfaceDim)
}
