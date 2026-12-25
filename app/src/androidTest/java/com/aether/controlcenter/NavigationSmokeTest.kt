package com.aether.controlcenter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented UI smoke test for real Android devices / emulators.
 * Compile verified in CI and local builds; runtime execution requires a booted Android target.
 */
class NavigationSmokeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun bottomNavigationSwitchesToStudioAndBack() {
        composeRule.onNodeWithTag("btn_nav_ai_studio").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_studio_generate").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_nav_dashboard").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_dash_load_model").assertIsDisplayed()
    }

    @Test fun moreOpensDrawerAndNavigatesToNetwork() {
        composeRule.onNodeWithTag("btn_nav_more").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_drawer_network").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_net_connect_provider").assertIsDisplayed()
    }
}
