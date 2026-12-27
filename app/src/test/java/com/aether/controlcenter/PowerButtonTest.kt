package com.aether.controlcenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ui.components.JellyPowerButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PowerButtonTest {
    @get:Rule
    val rule = createComposeRule()

    // State hoisted outside the composition so the test thread can drive it (writes from inside
    // the composition lambda would be treated as a concurrent state change).
    private var on by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var clicks = 0

    @Test
    fun powerButtonShowsStateLabelsAndReportsClicks() {
        rule.setContent {
            Box(Modifier.size(220.dp)) {
                JellyPowerButton(isOn = on, busy = busy, onClick = { clicks++ })
            }
        }
        rule.onNodeWithText("START").assertIsDisplayed()
        rule.onNodeWithTag("vpn_master_power_button").performClick()
        assertEquals(1, clicks)

        on = true
        rule.waitForIdle()
        rule.onNodeWithText("ON").assertIsDisplayed()

        on = false
        busy = true
        rule.waitForIdle()
        // Connecting state: the label is an ellipsis and taps must still be delivered (tap to cancel).
        rule.onNodeWithText("…").assertIsDisplayed()
        rule.onNodeWithTag("vpn_master_power_button").performClick()
        assertTrue(clicks >= 2)

        // Connected again: clicks are still delivered.
        rule.runOnIdle { on = true; busy = false }
        val before = clicks
        rule.onNodeWithTag("vpn_master_power_button").performClick()
        assertEquals(before + 1, clicks)
    }
}
