// Modified 2026-12-22 to verify FlexRadio power controls, TX readouts and PTT layout.
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import yakumo2683.RADEdecode.network.RigController.RigState
import yakumo2683.RADEdecode.network.flex.FlexPower
import yakumo2683.RADEdecode.network.flex.TxMeters

class TransceiverLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun radio(power: FlexPower, ptt: Boolean = false) =
        RigState(connected = true, freqHz = 14_236_000, mode = "DIGU", flexPower = power, ptt = ptt)

    @Test fun decodedCallsignAndWarningsDoNotMoveControlsOffSmallScreen() {
        val state = mutableStateOf(TransceiverViewModel.UiState(isRunning = true))
        var txClicks = 0
        var stopClicks = 0
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                MaterialTheme {
                    Box(Modifier.requiredSize(320.dp, 360.dp)) {
                        TransceiverContent(state.value, {}, { txClicks++ }, {}, {}, { stopClicks++ })
                    }
                }
            }
        }
        val before = compose.onNodeWithTag("tx_control").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            state.value = state.value.copy(lastCallsign = "DJ4MO", analogMonitor = true,
                unprocessedRejected = true, pttControlError = true, rxRestartError = true)
        }
        compose.onNodeWithTag("tx_control").assertIsDisplayed().performClick()
        compose.onNodeWithTag("start_stop_control").assertIsDisplayed().performClick()
        assertEquals(before, compose.onNodeWithTag("tx_control").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("receiver_information").performTouchInput { swipeUp() }
        compose.onNodeWithTag("tx_control").assertIsDisplayed()
        compose.onNodeWithTag("start_stop_control").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, txClicks); assertEquals(1, stopClicks) }
    }

    @Test fun flexPowerIsAvailableBeforeStartAndAdjustableInRxWithoutKeyingPtt() {
        val state = mutableStateOf(TransceiverViewModel.UiState())
        val power = mutableStateOf<FlexPower?>(null)
        val requests = mutableListOf<Int>()
        var pttEvents = 0
        compose.setContent {
            MaterialTheme {
                TransceiverContent(state.value, {}, { pttEvents++ }, { pttEvents++ }, { pttEvents++ }, {},
                    flexRig = power.value?.let { radio(it) }, onPowerChange = { requests.add(it) })
            }
        }
        val slider = compose.onNodeWithTag("flex_power_slider")
        val ptt = compose.onNodeWithTag("tx_control")
        slider.assertDoesNotExist()
        compose.onNodeWithTag("rx_dial").assertDoesNotExist()
        compose.runOnIdle { power.value = FlexPower(35, 70, adjustable = true) }
        slider.assertIsDisplayed().assertIsEnabled()
        ptt.assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(isRunning = true) }
        ptt.assertIsDisplayed()
        slider.performScrollTo().assertIsEnabled().performTouchInput { click(center.copy(x = center.x * 1.6f)) }
        compose.runOnIdle {
            assertEquals(1, requests.size)
            assertEquals(0, pttEvents)
            state.value = state.value.copy(powerSaveMode = true)
        }
        slider.assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(flexRxOnly = true) }
        slider.assertDoesNotExist()
        ptt.assertDoesNotExist()
        compose.onNodeWithTag("rx_dial").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("rx_mode").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun txShowsMeasuredPowerAndSwrAndClearsStaleValues() {
        val state = mutableStateOf(TransceiverViewModel.UiState(isTx = true, txMeters = TxMeters(87.5f, 1.25f)))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(320.dp, 360.dp)) {
                    TransceiverContent(state.value, {}, {}, {}, {}, {},
                        flexRig = radio(FlexPower(35, 70, adjustable = true), state.value.isTx))
                }
            }
        }
        compose.onNodeWithTag("tx_power").assertIsDisplayed().assertTextContains("%.1f W".format(87.5f))
        compose.onNodeWithTag("rx_dial").assertDoesNotExist()
        compose.onNodeWithTag("tx_swr").assertIsDisplayed().assertTextContains("%.2f:1".format(1.25f))
        val before = compose.onNodeWithTag("tx_control").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { state.value = state.value.copy(txMeters = TxMeters(500f, 3.5f)) }
        compose.onNodeWithTag("tx_power").assertTextContains("600")
        compose.onNodeWithTag("tx_swr").assertTextContains("%.2f:1".format(3.5f))
        compose.runOnIdle { state.value = state.value.copy(txMeters = TxMeters()) }
        compose.onNodeWithTag("tx_power").assertTextContains("— W")
        compose.onNodeWithTag("tx_swr").assertTextContains("—")
        val slider = compose.onNodeWithTag("flex_power_slider")
        slider.performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("flex_power_value").assertTextEquals("35%")
        assertEquals(before, compose.onNodeWithTag("tx_control").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("tx_control").assertIsDisplayed()
        compose.onNodeWithTag("start_stop_control").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(isTx = false, txSwitching = true) }
        slider.assertIsNotEnabled()
        compose.onNodeWithTag("rx_mode").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(isRunning = true, txSwitching = false) }
        compose.onNodeWithTag("tx_power").assertDoesNotExist()
        compose.onNodeWithTag("tx_swr").assertDoesNotExist()
        compose.onNodeWithTag("rx_dial").performScrollTo().assertIsEnabled()
        slider.performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    @Test fun holdToTalkStillReleasesAfterTxHeaderReplacesCallsign() {
        val state = mutableStateOf(TransceiverViewModel.UiState(isRunning = true,
            pttHoldMode = true, lastCallsign = "DJ4MO"))
        val power = mutableStateOf(FlexPower(40, 100, adjustable = true))
        var releases = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(320.dp, 360.dp)) {
                    TransceiverContent(state.value, {}, {},
                        { state.value = state.value.copy(isTx = true, txMeters = TxMeters()) }, { releases++ }, {},
                        flexRig = radio(power.value, state.value.isTx))
                }
            }
        }
        compose.onNodeWithTag("tx_control").performTouchInput { down(center) }
        compose.waitForIdle()
        compose.runOnIdle {
            state.value = state.value.copy(txMeters = TxMeters(42f, 1.2f))
            power.value = power.value.copy(pending = 39)
        }
        compose.onNodeWithTag("flex_power_slider").assertIsNotEnabled()
        compose.onNodeWithTag("tx_control").assertIsDisplayed().performTouchInput { up() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, releases) }
        compose.onNodeWithTag("start_stop_control").assertIsDisplayed()
    }
}
