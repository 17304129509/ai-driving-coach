package com.yujian.drive

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun brandOrOverviewRendersOnFirstScreen() {
        // A fresh install lands on onboarding ("驭见"); an upgraded install lands
        // on the role-1 overview ("今天开得怎么样").
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText("驭见").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText("今天开得怎么样").fetchSemanticsNodes().isNotEmpty()
        }
        val sawBrand = composeRule.onAllNodesWithText("驭见").fetchSemanticsNodes().isNotEmpty()
        val sawOverview = composeRule.onAllNodesWithText("今天开得怎么样").fetchSemanticsNodes().isNotEmpty()
        assertTrue("Neither onboarding brand nor overview title rendered", sawBrand || sawOverview)
    }
}
