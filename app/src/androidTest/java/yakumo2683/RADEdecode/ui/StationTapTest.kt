// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.FreeDVReporter.ReporterStation

class StationTapTest {
    @get:Rule val compose = createComposeRule()
    private val station = ReporterStation("one", "K1ABC", "FN42", 14_236_125, "RADE", "v1", false, transmitting = true)
    private val stations = listOf(
        station,
        station.copy(connectionId = "two", callsign = "K2ABC", frequency = 14_236_000),
        station.copy(connectionId = "three", callsign = "K3ABC", frequency = 0)
    )
    private val sort = mutableStateOf(StationSort.FREQUENCY)
    private val tuning = mutableStateOf(StationTuning(dialHz = 14_100_000))
    private val taps = mutableListOf<Long>()

    private fun showRows() = compose.setContent {
        MaterialTheme {
            Column { StationRows(stations, sort.value, tuning.value, taps::add) }
        }
    }

    @Test fun eachSortTunesTheExactReportEvenWhenTheRemoteStationIsTransmitting() {
        showRows()
        for (order in StationSort.entries) {
            compose.runOnIdle { sort.value = order }
            compose.onNodeWithText("K1ABC").assertHasClickAction().performClick()
            compose.onNodeWithText("K2ABC").performClick()
        }
        compose.runOnIdle {
            assertEquals(StationSort.entries.flatMap { listOf(14_236_125L, 14_236_000L) }, taps)
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val onDial = context.getString(R.string.stations_on_frequency)
        compose.onNodeWithContentDescription(onDial).assertDoesNotExist()
        compose.runOnIdle { tuning.value = StationTuning(dialHz = station.frequency) }
        compose.onNodeWithContentDescription(onDial).assertTextContains("K1ABC")
    }

    @Test fun missingFrequencyAndUnavailableRadioDoNotOfferTuning() {
        showRows()
        compose.onNodeWithText("K3ABC").assertHasNoClickAction()
        val ready = tuning.value
        for (blocked in listOf(ready.copy(transmitting = true), ready.copy(connecting = true), StationTuning())) {
            compose.runOnIdle { tuning.value = blocked }
            compose.onNodeWithText("K1ABC").assertHasNoClickAction().performTouchInput { click() }
        }
        compose.runOnIdle { assertEquals(emptyList<Long>(), taps) }
    }
}
