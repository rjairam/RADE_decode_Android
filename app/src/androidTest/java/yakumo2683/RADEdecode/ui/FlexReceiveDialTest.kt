// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.RigController

class FlexReceiveDialTest {
    @get:Rule val compose = createComposeRule()
    private val rig = mutableStateOf(RigController.RigState(connected = true, freqHz = 7_100_001L, mode = "DIGL"))
    private val manual = mutableStateOf<DigitalMode?>(null)
    private val enabled = mutableStateOf(true)
    private val tunes = mutableListOf<Long>()
    private val modes = mutableListOf<DigitalMode?>()
    private val dial get() = compose.onNodeWithTag("rx_dial")
    private val mode get() = compose.onNodeWithTag("rx_mode")
    private val input get() = compose.onNodeWithTag("rx_frequency_input")
    private val setButton get() = compose.onNodeWithTag("rx_frequency_set")

    @Before fun showDial() {
        compose.setContent {
            MaterialTheme {
                FlexReceiveDial(rig.value, manual.value, enabled.value,
                    onTune = { tunes.add(it) },
                    onMode = { modes.add(it); manual.value = it })
            }
        }
    }

    @Test fun cancelDiscardsTheEditAndReopeningUsesTheLatestRadioFrequency() {
        dial.assertTextContains(dialLabel(7_100_001L), substring = true).performClick()
        input.assertTextContains("7100.001").performTextReplacement("14236")
        val cancel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.btn_cancel)
        compose.onNodeWithText(cancel).performClick()
        input.assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(tunes.isEmpty())
            rig.value = rig.value.copy(freqHz = 14_236_123L)
        }
        dial.assertTextContains(dialLabel(14_236_123L), substring = true).performClick()
        input.assertTextContains("14236.123")
    }

    @Test fun invalidEntriesCannotTuneAndValidKhzPreservesOneHzPrecision() {
        dial.performClick()
        for (invalid in listOf("", "9.999", "1300000.001", "7100.0001", "5,357.5")) {
            input.performTextReplacement(invalid)
            setButton.assertIsNotEnabled()
        }
        input.performTextReplacement("14236,001")
        setButton.assertIsEnabled().performClick()
        input.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(14_236_001L), tunes) }
        dial.assertTextContains(dialLabel(7_100_001L), substring = true)
        compose.runOnIdle { rig.value = rig.value.copy(freqHz = tunes.single()) }
        dial.assertTextContains(dialLabel(14_236_001L), substring = true)
    }

    @Test fun modeTracksReadbackAndAutoClearsTheManualSelection() {
        mode.assertTextContains("DIGL", substring = true).performClick()
        compose.onNodeWithTag("rx_mode_DIGU").performClick()
        mode.assertTextContains("DIGL", substring = true)
        compose.runOnIdle { rig.value = rig.value.copy(mode = "DIGU") }
        mode.assertTextContains("DIGU", substring = true).performClick()
        compose.onNodeWithTag("rx_mode_DIGL").performClick()
        mode.performClick()
        compose.onNodeWithTag("rx_mode_auto").performClick()
        compose.runOnIdle {
            assertEquals(listOf(DigitalMode.DIGU, DigitalMode.DIGL, null), modes)
            assertTrue(tunes.isEmpty())
        }
    }

    @Test fun disabledControlsIgnoreTaps() {
        compose.runOnIdle { enabled.value = false }
        dial.assertIsNotEnabled().performTouchInput { click() }
        mode.assertIsNotEnabled().performTouchInput { click() }
        input.assertDoesNotExist()
        compose.onNodeWithTag("rx_mode_DIGU").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(tunes.isEmpty())
            assertTrue(modes.isEmpty())
        }
    }
}
