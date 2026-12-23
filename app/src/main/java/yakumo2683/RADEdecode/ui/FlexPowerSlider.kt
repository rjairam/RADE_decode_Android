// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.flex.FlexPower
import yakumo2683.RADEdecode.ui.theme.*

/** Only the release or an explicit one-step button writes to the radio. */
@Composable
internal fun FlexPowerSlider(power: FlexPower, enabled: Boolean, onSet: (Int) -> Unit) {
    val label = stringResource(R.string.flex_rf_power)
    val max = power.limit ?: 0
    val active = enabled && power.adjustable && power.pending == null && power.level != null && max > 0
    // Drop unfinished gestures on a new readback, changed limit, or loss of control.
    var draft by remember(power, active) { mutableStateOf<Int?>(null) }
    val display = draft ?: power.pending ?: power.level
    val thumb = (display ?: 0).coerceIn(0, max)
    Surface(color = SurfaceCard, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, color = Cyan400, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(power.limit?.let { stringResource(R.string.flex_rf_max, it) }.orEmpty(),
                    modifier = Modifier.weight(1f), color = OnSurfaceDim, fontSize = 12.sp)
                if (power.pending != null) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(display?.let { "$it%" } ?: "—", color = if (active) Cyan400 else OnSurfaceDim,
                    fontSize = 20.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("flex_power_value"))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onSet(thumb - 1) }, enabled = active && thumb > 0 && draft == null) {
                    Icon(Icons.Default.Remove, stringResource(R.string.flex_rf_less), tint = if (active && thumb > 0) Cyan400 else OnSurfaceDim)
                }
                Slider(
                    value = thumb.toFloat(),
                    valueRange = 0f..max.coerceAtLeast(1).toFloat(),
                    onValueChange = { if (active) draft = it.roundToInt().coerceIn(0, max) },
                    onValueChangeFinished = {
                        val next = draft
                        draft = null
                        if (active && next != null && (next != power.level || power.error.isNotEmpty())) onSet(next)
                    },
                    enabled = active,
                    colors = SliderDefaults.colors(thumbColor = Cyan400, activeTrackColor = Cyan400),
                    modifier = Modifier.weight(1f).testTag("flex_power_slider").semantics { contentDescription = label }
                )
                IconButton(onClick = { onSet(thumb + 1) }, enabled = active && thumb < max && draft == null) {
                    Icon(Icons.Default.Add, stringResource(R.string.flex_rf_more), tint = if (active && thumb < max) Cyan400 else OnSurfaceDim)
                }
            }
            if (power.error.isNotBlank()) Text(power.error, color = Red400, fontSize = 12.sp)
            else if (enabled && !power.adjustable && power.pending == null) {
                Text(stringResource(R.string.flex_rf_locked), color = OnSurfaceDim, fontSize = 12.sp)
            }
        }
    }
}
