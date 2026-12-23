// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import yakumo2683.RADEdecode.BuildConfig
import yakumo2683.RADEdecode.R
import yakumo2683.RADEdecode.network.DigitalMode
import yakumo2683.RADEdecode.network.flex.FlexPower
import yakumo2683.RADEdecode.network.flex.SmartLinkRadio
import yakumo2683.RADEdecode.network.flex.SmartLinkStore
import java.io.File
import java.util.UUID

class FlexPreviewTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun sidebandButtonsFollowOnlyConfirmedModeAndOfferAuto() {
        val actual = mutableStateOf("DIGL")
        val enabled = mutableStateOf(true)
        val taps = mutableListOf<DigitalMode?>()
        compose.setContent {
            MaterialTheme {
                Column {
                    FlexModeSelector(actual.value, null, true, enabled.value) { taps.add(it) }
                }
            }
        }
        compose.onNodeWithText("DIGL").assertIsSelected()
        compose.onNodeWithText("DIGU").performClick().assertIsNotSelected()
        compose.runOnIdle { actual.value = "DIGU" }
        compose.onNodeWithText("DIGU").assertIsSelected()
        compose.onNodeWithText("DIGL").performClick()
        compose.onNodeWithText(app.getString(R.string.rig_sideband_auto)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(DigitalMode.DIGU, DigitalMode.DIGL, null), taps)
            enabled.value = false
        }
        compose.onNodeWithText("DIGL").assertIsNotEnabled()
        compose.onNodeWithText("DIGU").assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.rig_sideband_auto)).assertIsNotEnabled()
    }

    @Test fun powerDragWritesOnceOnReleaseAndWaitsForReadback() {
        val power = mutableStateOf(FlexPower(50, 100, adjustable = true))
        val writes = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                FlexPowerSlider(power.value, enabled = true) {
                    writes.add(it)
                    power.value = power.value.copy(pending = it)
                }
            }
        }
        val slider = compose.onNodeWithTag("flex_power_slider")
        val value = compose.onNodeWithTag("flex_power_value")
        value.assertTextEquals("50%")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        slider.assertIsEnabled().performTouchInput {
            down(center)
            moveTo(center.copy(x = center.x * 1.4f))
            moveTo(center.copy(x = center.x * 1.7f))
        }
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        slider.performTouchInput { up() }
        val requested = compose.runOnIdle {
            assertEquals(1, writes.size)
            writes.single().also { assertTrue(it in 51..100) }
        }
        value.assertTextEquals("$requested%")
        slider.assertIsNotEnabled()
        compose.onNodeWithContentDescription(app.getString(R.string.flex_rf_less)).assertIsNotEnabled()
        compose.onNodeWithContentDescription(app.getString(R.string.flex_rf_more)).assertIsNotEnabled()
        compose.runOnIdle { power.value = power.value.copy(level = 45, pending = null) }
        slider.assertIsEnabled()
        value.assertTextEquals("45%")
        compose.runOnIdle { assertEquals(listOf(requested), writes) }
    }

    @Test fun powerButtonsStepByOneAndRespectRadioLimits() {
        val power = mutableStateOf(FlexPower(39, 40, adjustable = true))
        val writes = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                FlexPowerSlider(power.value, enabled = true) {
                    writes.add(it)
                    power.value = power.value.copy(level = it)
                }
            }
        }
        val more = compose.onNodeWithContentDescription(app.getString(R.string.flex_rf_more))
        val less = compose.onNodeWithContentDescription(app.getString(R.string.flex_rf_less))
        more.performClick().assertIsNotEnabled()
        less.performClick()
        more.assertIsEnabled()
        compose.runOnIdle {
            assertEquals(listOf(40, 39), writes)
            power.value = power.value.copy(level = 0)
        }
        less.assertIsNotEnabled()
        compose.runOnIdle { power.value = power.value.copy(adjustable = false) }
        more.assertIsNotEnabled()
        compose.onNodeWithTag("flex_power_slider").assertIsNotEnabled()
    }

    @Test fun localAndRemoteTransmitDefaultOnAndRememberIndependentOptOuts() {
        val target = app
        val prefsName = "flex_setup_test_" + UUID.randomUUID()
        val isolated = object : Application() {
            override fun getSharedPreferences(name: String?, mode: Int) = target.getSharedPreferences(prefsName, mode)
            override fun getNoBackupFilesDir() = File(target.cacheDir, prefsName)
        }
        val generation = mutableStateOf(0)
        lateinit var setup: FlexSetup
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                setup = remember(generation.value) { FlexSetup(isolated, scope) }
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FlexRigPanel(setup, connected = false, connecting = false, running = false)
                    }
                }
            }
            val tx = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            val remote = compose.onNodeWithText("SmartLink")
            compose.onNodeWithText("Discover radios").assertIsDisplayed()
            compose.runOnIdle { assertNull(setup.settings()) }
            compose.onNodeWithText("Radio IP or host").performTextInput("127.0.0.1")
            compose.runOnIdle { assertTrue(setup.settings()!!.enableTx) }
            tx.performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.runOnIdle {
                assertFalse(setup.settings()!!.enableTx)
                generation.value++
            }
            tx.assertIsOff()
            remote.performScrollTo().performClick()
            if (BuildConfig.SMARTLINK_PASSWORD_REALM) {
                compose.onNodeWithText("Sign in").assertIsNotEnabled()
                compose.onNodeWithText("Password").assertExists()
                val loginSwitch = compose.onAllNodes(
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                )[0]
                loginSwitch.performScrollTo().assertIsOn().performClick()
                compose.onNodeWithText("Open browser").assertIsNotEnabled()
                compose.runOnIdle { assertTrue(setup.clientId.isEmpty()) }
                compose.onNodeWithText("Public OAuth client ID").performTextInput("example-browser")
                compose.onNodeWithText("Open browser").assertIsEnabled()
                loginSwitch.performScrollTo().performClick()
                compose.runOnIdle {
                    assertTrue(setup.clientId == BuildConfig.SMARTLINK_CLIENT_ID)
                    assertEquals("example-browser", setup.browserClientId)
                }
                compose.onNodeWithText("Sign in").assertIsNotEnabled()
            } else compose.onNodeWithText("Open browser").assertExists()
            compose.runOnIdle {
                assertTrue(setup.enableTx)
                assertNull(setup.settings())
                val radio = SmartLinkRadio("test", "Test", "FLEX", "127.0.0.1", 4994, 4993)
                setup.remoteRadios = listOf(radio)
                setup.signedIn = true
                setup.selectRadio(radio.serial)
                setup.pin = "c".repeat(64)
            }
            compose.runOnIdle { assertTrue(setup.settings()!!.enableTx) }
            tx.performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.runOnIdle {
                assertFalse(setup.settings()!!.enableTx)
                generation.value++
            }
            tx.performScrollTo().assertIsOff().performClick().assertIsOn()
            remote.performScrollTo().performClick()
            compose.runOnIdle { assertFalse(setup.enableTx) }
        } finally {
            target.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun loginIsEncryptedBoundToClientAndForgettable() {
        val alias = "rade.test." + UUID.randomUUID()
        val dir = File(app.cacheDir, alias).apply { mkdirs() }
        val store = SmartLinkStore(dir, "example", alias)
        val marker = UUID.randomUUID().toString()
        try {
            store.save(marker) {}
            assertTrue(store.hasSavedLogin())
            assertEquals(marker, store.load())
            assertFalse(SmartLinkStore(dir, "other", alias).hasSavedLogin())
            assertTrue(dir.listFiles()!!.none { it.readBytes().toString(Charsets.ISO_8859_1).contains(marker) })
        } finally {
            store.forget()
            assertFalse(store.hasSavedLogin())
            dir.delete()
        }
    }
}
