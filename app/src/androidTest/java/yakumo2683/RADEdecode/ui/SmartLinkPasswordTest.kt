// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.AutofillTree
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.platform.LocalAutofillTree
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.credentials.PasswordCredential
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class SmartLinkPasswordTest {
    @get:Rule val compose = createComposeRule()
    private val email = mutableStateOf("initial@example.invalid")
    private val password = mutableStateOf(UUID.randomUUID().toString())
    private var picks = 0
    private val emailField get() = compose.onNodeWithTag("sl_email")
    private val passwordField get() = compose.onNodeWithTag("sl_password")
    private val picker get() = compose.onNodeWithTag("sl_pick_password")
    private val visibility get() = compose.onNodeWithTag("sl_visibility")

    private fun showFields(result: PasswordCredential? = null, enabled: Boolean = true) {
        compose.setContent {
            MaterialTheme {
                Column {
                    SmartLinkPasswordFields(email.value, password.value, enabled,
                        onEmail = { email.value = it },
                        onPassword = { password.value = it },
                        choosePassword = { picks++; result })
                }
            }
        }
    }

    private fun assertMasked(masked: Boolean) {
        val semantics = passwordField.fetchSemanticsNode().config
        assertEquals(masked, semantics.contains(SemanticsProperties.Password))
        val action = if (masked) "Show password" else "Hide password"
        visibility.assert(hasContentDescription(action) or hasText(action))
    }

    @Test fun passwordStartsMaskedAndVisibilityCanBeToggledBothWays() {
        val original = password.value
        showFields()
        assertMasked(true)
        visibility.performClick()
        assertMasked(false)
        visibility.performClick()
        assertMasked(true)
        compose.runOnIdle {
            assertTrue(password.value == original)
            assertEquals(0, picks)
        }
    }

    @Test fun choosingAnAccountReplacesBothFieldsAndHidesTheNewPassword() {
        val chosen = PasswordCredential("chosen@example.invalid", UUID.randomUUID().toString())
        showFields(chosen)
        visibility.performClick()
        assertMasked(false)
        picker.performClick()
        compose.runOnIdle {
            assertEquals(1, picks)
            assertTrue(email.value == chosen.id)
            assertTrue(password.value == chosen.password)
        }
        assertMasked(true)
    }

    @Test fun cancelledPickerPreservesTypedValues() {
        val typed = UUID.randomUUID().toString()
        showFields(result = null)
        emailField.performTextReplacement("typed@example.invalid")
        passwordField.performTextReplacement(typed)
        picker.performClick()
        compose.runOnIdle {
            assertEquals(1, picks)
            assertTrue(email.value == "typed@example.invalid")
            assertTrue(password.value == typed)
        }
        assertMasked(true)
    }

    @Test fun disabledFieldsBlockPickingAndRevealingPasswords() {
        showFields(enabled = false)
        emailField.assertIsNotEnabled()
        passwordField.assertIsNotEnabled()
        picker.assertIsNotEnabled().performTouchInput { click() }
        visibility.assertIsNotEnabled().performTouchInput { click() }
        assertMasked(true)
        compose.runOnIdle { assertEquals(0, picks) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun autofillIdentifiesBothFieldsAndMasksTheSelectedLogin() {
        lateinit var tree: AutofillTree
        val present = mutableStateOf(true)
        val dummy = UUID.randomUUID().toString()
        compose.setContent {
            tree = LocalAutofillTree.current
            if (present.value) Column {
                SmartLinkPasswordFields(email.value, password.value, true,
                    { email.value = it }, { password.value = it }, { null })
            }
        }
        visibility.performClick()
        assertMasked(false)
        compose.runOnIdle {
            val username = tree.children.values.single { AutofillType.Username in it.autofillTypes }
            val secret = tree.children.values.single { AutofillType.Password in it.autofillTypes }
            assertTrue(AutofillType.EmailAddress in username.autofillTypes)
            tree.performAutofill(username.id, "fill@example.invalid")
            tree.performAutofill(secret.id, dummy)
        }
        assertMasked(true)
        compose.runOnIdle {
            assertTrue(email.value == "fill@example.invalid" && password.value == dummy)
            present.value = false
        }
        compose.runOnIdle { assertTrue(tree.children.isEmpty()) }
    }
}
