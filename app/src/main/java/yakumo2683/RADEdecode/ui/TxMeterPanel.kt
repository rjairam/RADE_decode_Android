// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.flex.TxMeters
import yakumo2683.RADEdecode.ui.theme.*

private fun TxMeters.wattsLabel() = forwardWatts?.let { "%.1f W".format(it) } ?: "— W"
private fun TxMeters.swrLabel() = swr?.let { "%.2f:1".format(it) } ?: "—"
private fun swrColor(value: Float) = when {
    value >= 3f -> Red400
    value >= 2f -> Amber400
    else -> GreenBright
}

@Composable
internal fun TxMeterPanel(readings: TxMeters) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth.value < 280 * LocalDensity.current.fontScale
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TxMeter(readings, false, Modifier.fillMaxWidth())
                TxMeter(readings, true, Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TxMeter(readings, false, Modifier.weight(1f))
                TxMeter(readings, true, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TxMeter(readings: TxMeters, swr: Boolean, modifier: Modifier) {
    val value = if (swr) readings.swr else readings.forwardWatts
    val label = if (swr) "SWR" else stringResource(R.string.label_forward_power)
    val number = if (swr) readings.swrLabel() else readings.wattsLabel()
    // Step up for high-power radios and hold the scale until the end of the over.
    var range by remember { mutableIntStateOf(100) }
    val scale = when {
        swr || value == null || value <= range -> range
        value <= 200f -> 200
        value <= 600f -> 600
        else -> 2000
    }
    if (scale > range) SideEffect { range = scale }
    val color = when {
        value == null -> OnSurfaceDim
        swr -> swrColor(value)
        else -> Cyan400
    }
    val fraction = when {
        value == null -> 0f
        swr -> (value - 1f) / 2f
        else -> value / scale
    }.coerceIn(0f, 1f)
    Surface(
        modifier = modifier.testTag(if (swr) "tx_swr" else "tx_power").semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(12.dp),
        color = SurfaceCard,
        contentColor = Color.White
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(label, color = Cyan400, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.sp)
            Text(number, color = if (swr || value == null) color else Color.White,
                fontSize = 23.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Canvas(Modifier.fillMaxWidth().height(9.dp)) {
                val count = 24
                val step = size.width / count
                val gap = minOf(1.5.dp.toPx(), step / 3)
                for (i in 0 until count) {
                    val fill = if (i >= fraction * count) Color(0xFF333E49)
                        else if (swr) swrColor(minOf(value ?: 1f, 1f + 2f * (i + 1) / count)) else Cyan400
                    drawRoundRect(fill, Offset(i * step, 0f), Size(step - gap, size.height), CornerRadius(1.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val marks = if (swr) listOf("1", "2", "3+") else listOf("0", (scale / 2).toString(), scale.toString())
                marks.forEach { Text(it, color = OnSurfaceDim, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

/** Small readouts above the bottom-anchored PTT control on Stations and Map. */
@Composable
internal fun CompactTxMeters(readings: TxMeters) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp).testTag("tx_meters_compact"),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
    ) {
        Text("FWD " + readings.wattsLabel(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Cyan400)
        Text("SWR " + readings.swrLabel(), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
            color = readings.swr?.let(::swrColor) ?: OnSurfaceDim)
    }
}
