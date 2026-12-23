// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.RigController.RigState
import yakumo2683.RADEdecode.ui.theme.*

/** The two readouts always follow the slice, including changes from another client. */
@Composable
internal fun FlexReceiveDial(
    rig: RigState,
    manual: DigitalMode?,
    enabled: Boolean,
    onTune: (Long) -> Unit,
    onMode: (DigitalMode?) -> Unit
) {
    val active = enabled && rig.connected && !rig.ptt && rig.freqHz > 0 && rig.flexPower?.pending == null
    // Drop any open editor on loss of control or a PTT transition.
    var editing by remember(active) { mutableStateOf(false) }
    var choosing by remember(active) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DialButton(
            label = stringResource(R.string.header_frequency),
            value = if (rig.freqHz > 0) dialLabel(rig.freqHz) else "—",
            icon = Icons.Default.Edit, enabled = active,
            modifier = Modifier.weight(2f).testTag("rx_dial")
        ) { editing = true }
        VerticalDivider(Modifier.height(46.dp))
        Box(Modifier.weight(1f)) {
            DialButton(
                label = stringResource(R.string.header_mode), value = rig.mode.ifBlank { "—" },
                icon = Icons.Default.ArrowDropDown, enabled = active,
                modifier = Modifier.fillMaxWidth().testTag("rx_mode")
            ) { choosing = true }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                // The check marks the tuning preference. The button shows the actual mode.
                for (choice in listOf(DigitalMode.DIGL, DigitalMode.DIGU, null)) {
                    DropdownMenuItem(
                        text = { Text(choice?.name ?: stringResource(R.string.rig_sideband_auto)) },
                        trailingIcon = {
                            if (manual == choice) Icon(Icons.Default.Check, null, tint = Cyan400)
                        },
                        enabled = active,
                        modifier = Modifier.testTag("rx_mode_" + (choice?.name ?: "auto")),
                        onClick = {
                            choosing = false
                            onMode(choice)
                        }
                    )
                }
            }
        }
    }
    if (editing) {
        FrequencyDialog(rig.freqHz, onDismiss = { editing = false }, onTune = {
            editing = false
            onTune(it)
        })
    }
}

@Composable
private fun DialButton(
    label: String, value: String, icon: ImageVector, enabled: Boolean,
    modifier: Modifier, onClick: () -> Unit
) {
    val accent = if (enabled) Cyan400 else OnSurfaceDim
    Column(
        modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, color = accent, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.sp)
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Fit the full MHz value, including a possible six decimal places.
            val size = maxWidth.value / (value.length * 0.63f * LocalDensity.current.fontScale)
            Text(value, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                fontSize = size.coerceIn(14f, 26f).sp, letterSpacing = 0.sp)
        }
    }
}

@Composable
private fun FrequencyDialog(hz: Long, onDismiss: () -> Unit, onTune: (Long) -> Unit) {
    // Keep an edit separate from incoming status messages. Use the Rig tab's
    // kHz parser and show its exact MHz equivalent before sending anything.
    var input by remember {
        val initial = FrequencyEntry().observe(hz).text
        mutableStateOf(TextFieldValue(initial, selection = TextRange(0, initial.length)))
    }
    val target = FrequencyEntry(input.text).frequencyHz
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialLabel(hz), fontFamily = FontFamily.Monospace) },
        text = {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                singleLine = true, isError = target == null,
                label = { Text(stringResource(R.string.rig_freq_khz)) },
                supportingText = {
                    Text(target?.let(::dialLabel) ?: stringResource(R.string.rx_dial_invalid))
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { target?.let(onTune) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("rx_frequency_input")
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = {
            Button(onClick = { target?.let(onTune) }, enabled = target != null,
                modifier = Modifier.testTag("rx_frequency_set")) {
                Text(stringResource(R.string.btn_set))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) } }
    )
}
