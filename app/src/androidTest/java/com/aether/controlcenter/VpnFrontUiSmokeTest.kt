package com.aether.controlcenter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class VpnFrontUiSmokeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun vpnFrontOpensByDefaultAndAllNineEngineTabsRender() {
        composeRule.onNodeWithTag("mode_system_vpn").assertIsDisplayed()
        for (i in 0 until 9) {
            composeRule.onNodeWithTag("vpn_front_tab_$i").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        // Select Tor tab and toggle a mix underlay chip
        composeRule.onNodeWithTag("vpn_front_tab_4").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mix_underlay_TOR_AETHER").performScrollTo().performClick()
        composeRule.waitForIdle()
    }
}
