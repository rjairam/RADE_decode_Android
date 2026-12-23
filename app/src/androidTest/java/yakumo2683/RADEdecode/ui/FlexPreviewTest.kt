// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import yakumo2683.RADEdecode.BuildConfig
import yakumo2683.RADEdecode.network.flex.SmartLinkStore
import java.io.File
import java.util.UUID

class FlexPreviewTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun localAndRemoteSettingsDoNotShareTransmitConsent() {
        lateinit var setup: FlexSetup
        compose.setContent {
            val scope = rememberCoroutineScope()
            setup = androidx.compose.runtime.remember {
                FlexSetup(app, scope).apply { wan = false; host = ""; port = "4992" }
            }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FlexRigPanel(setup, connected = false, connecting = false, running = false)
                }
            }
        }
        compose.onNodeWithText("Discover radios").assertIsDisplayed()
        compose.runOnIdle { assertNull(setup.settings()) }
        compose.onNodeWithText("Radio IP or host").performTextInput("127.0.0.1")
        compose.runOnIdle {
            assertFalse(setup.settings()!!.enableTx)
            setup.enableTx = true
        }
        compose.onNodeWithText("SmartLink").performScrollTo().performClick()
        if (BuildConfig.SMARTLINK_PASSWORD_REALM) {
            compose.onNodeWithText("Sign in").assertIsNotEnabled()
            compose.onNodeWithText("Password").assertExists()
        } else compose.onNodeWithText("Open browser").assertExists()
        compose.runOnIdle { assertFalse(setup.enableTx); assertNull(setup.settings()) }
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
