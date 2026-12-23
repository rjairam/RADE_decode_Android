// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import android.content.Context
import android.os.Build
import android.view.autofill.AutofillManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAutofill
import androidx.compose.ui.platform.LocalAutofillTree
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

/** Only request a password for this app. The user still decides when to sign in. */
private suspend fun chooseSmartLinkPassword(context: Context): PasswordCredential? {
    // The system provider is built into Android 14+. Earlier Android versions
    // can use the framework Autofill service without bundling Play Services.
    if (Build.VERSION.SDK_INT < 34) throw NoCredentialException()
    val request = GetCredentialRequest(listOf(GetPasswordOption(isAutoSelectAllowed = false)))
    return try {
        CredentialManager.create(context).getCredential(context, request).credential as? PasswordCredential
    } catch (_: GetCredentialCancellationException) {
        null
    }
}

/** Register virtual fields for Android Autofill on this project's Compose 1.7. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.smartLinkAutofill(node: AutofillNode): Modifier {
    val tree = LocalAutofillTree.current
    val service = LocalAutofill.current
    DisposableEffect(tree, node) {
        tree += node
        onDispose { tree.children.remove(node.id) }
    }
    return onGloballyPositioned { node.boundingBox = it.boundsInWindow() }
        .onFocusChanged {
            if (it.isFocused && node.boundingBox != null) service?.requestAutofillForNode(node)
            else service?.cancelAutofillForNode(node)
        }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SmartLinkPasswordFields(
    email: String,
    password: String,
    enabled: Boolean,
    onEmail: (String) -> Unit,
    onPassword: (String) -> Unit,
    choosePassword: suspend (Context) -> PasswordCredential? = ::chooseSmartLinkPassword
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val host = LocalView.current
    val manager = context.getSystemService(AutofillManager::class.java)
    val passwordFocus = remember { FocusRequester() }
    var visible by remember(enabled) { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var autofillRequest by remember { mutableIntStateOf(0) }
    val editable = enabled && !picking
    val fillEmail by rememberUpdatedState<(String) -> Unit> {
        if (editable) { onEmail(it); hint = "" }
    }
    val fillPassword by rememberUpdatedState<(String) -> Unit> {
        if (editable) { visible = false; onPassword(it); hint = "" }
    }
    val usernameNode = remember {
        AutofillNode(listOf(AutofillType.Username, AutofillType.EmailAddress), onFill = { fillEmail(it) })
    }
    val passwordNode = remember {
        AutofillNode(listOf(AutofillType.Password), onFill = { fillPassword(it) })
    }
    DisposableEffect(lifecycle, enabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) visible = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    OutlinedTextField(
        value = email, onValueChange = onEmail, label = { Text("SmartLink email") },
        singleLine = true, enabled = editable,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email,
            autoCorrectEnabled = false, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("sl_email").smartLinkAutofill(usernameNode)
    )
    OutlinedTextField(
        value = password, onValueChange = onPassword, label = { Text("Password") },
        singleLine = true, enabled = editable,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false, imeAction = ImeAction.Done),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = editable,
                modifier = Modifier.testTag("sl_visibility")) {
                Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Hide password" else "Show password")
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("sl_password")
            .focusRequester(passwordFocus).smartLinkAutofill(passwordNode)
    )
    OutlinedButton(
        enabled = editable, modifier = Modifier.testTag("sl_pick_password"),
        onClick = {
            visible = false
            hint = ""
            picking = true
            scope.launch {
                try {
                    val selected = choosePassword(context) ?: return@launch
                    onEmail(selected.id)
                    onPassword(selected.password)
                } catch (_: GetCredentialException) {
                    // A website login need not be associated with this app. Let
                    // the system provider offer its own Autofill selection UI.
                    if (manager?.isEnabled == true) {
                        hint = "Choose a login from Autofill or your keyboard’s password manager."
                        autofillRequest++
                    } else {
                        hint = "Enable a password manager for Autofill in Android settings or type your login."
                    }
                } finally {
                    picking = false
                }
            }
        }
    ) {
        Icon(Icons.Default.Key, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Use saved password")
    }
    if (hint.isNotEmpty()) {
        Text(hint, style = MaterialTheme.typography.bodySmall)
    }
    LaunchedEffect(autofillRequest) {
        if (autofillRequest > 0 && editable && manager?.isEnabled == true) {
            passwordFocus.requestFocus()
            withFrameNanos { }
            passwordNode.boundingBox?.let {
                manager.requestAutofill(host, passwordNode.id, it.toAndroidRect())
            }
        }
    }
}
