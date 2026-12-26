package com.aether.controlcenter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression guard for the v1.4.0 crash: tapping "Connection settings" in the VPN screen threw
 * "Vertically scrollable component was measured with an infinity maximum height constraints".
 * The settings panel is now a Dialog whose LazyColumn has bounded height.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnSettingsSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun vpnSettingsButtonOpensSheetAndEveryProtocolTabWorks() {
        composeRule.onNodeWithTag("vpn_open_settings").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vpn_settings_sheet").assertIsDisplayed()
        for (i in 0 until 9) {
            composeRule.onNodeWithTag("vpn_front_tab_$i").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        // Pick an exit country, then close: no crash on dismiss either.
        composeRule.onNodeWithTag("exit_loc_DE").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vpn_settings_close").performClick()
        composeRule.waitForIdle()
    }
}
