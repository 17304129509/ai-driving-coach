package com.yujian.drive

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yujian.core.data.settings.SettingsRepository
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A1 role-1 smoke checks: five entries, overview before drive, and the two-tap
 * path to the simulated-drive entry. Runs against the real local database.
 */
@RunWith(AndroidJUnit4::class)
class Role1NavigationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = composeRule.activity.application
    private val container: AppContainer get() = (context as YujianApplication).container

    @Before
    fun prepareOnboardedDriver() {
        val settingsRepository = SettingsRepository(context)
        runBlocking {
            settingsRepository.setConsentGiven(true)
            settingsRepository.setOnboardingDone(true)
            val profiles = container.driverRepository.profiles.first()
            if (profiles.isEmpty()) {
                val created = container.driverRepository.create("测试驾驶员", null, null, null)
                settingsRepository.setActiveDriver(created.id)
            } else if (profiles.none { it.id == settingsRepository.currentActiveDriverId() }) {
                container.driverRepository.switchTo(profiles.first().id)
            }
        }
        composeRule.activityRule.scenario.recreate()
        ensureOverview()
    }

    /** Tests share a process; make sure a previous test's back stack is unwound. */
    private fun ensureOverview() {
        repeat(5) {
            if (composeRule.onAllNodesWithText("今天开得怎么样").fetchSemanticsNodes().isNotEmpty()) return
            val tabs = composeRule.onAllNodesWithText("概览").fetchSemanticsNodes()
            if (tabs.isNotEmpty()) {
                composeRule.onNodeWithText("概览").performClick()
            } else {
                composeRule.activityRule.scenario.onActivity { activity ->
                    activity.onBackPressedDispatcher.onBackPressed()
                }
            }
            composeRule.waitForIdle()
            Thread.sleep(250)
        }
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText("今天开得怎么样").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun fiveRootEntriesRenderAndSwitch() {
        listOf("概览", "行程", "习惯", "周报", "我的").forEach { label ->
            val nodes = composeRule.onAllNodesWithText(label).fetchSemanticsNodes()
            assertTrue("missing bottom tab: $label", nodes.isNotEmpty())
        }

        composeRule.onNodeWithText("行程").performClick()
        waitForText("当前驾驶员：")

        composeRule.onNodeWithText("习惯").performClick()
        waitForText("习惯画像")

        composeRule.onNodeWithText("周报").performClick()
        waitForText("真实采集")

        composeRule.onNodeWithText("我的").performClick()
        waitForText("个人信息")

        composeRule.onNodeWithText("概览").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("今天开得怎么样").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun tripSourceFilterSurvivesTabSwitch() {
        composeRule.onNodeWithText("行程").performClick()
        waitForText("当前驾驶员：")
        composeRule.onNode(hasText("导入回放") and isSelectable()).performClick()

        composeRule.onNodeWithText("概览").performClick()
        waitForText("今天开得怎么样")
        composeRule.onNodeWithText("行程").performClick()
        waitForText("当前驾驶员：")
        composeRule.onNode(hasText("导入回放") and isSelectable()).assertIsSelected()
    }

    @Test
    fun overviewToStartDriveThenDemoWithinTwoTaps() {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("当前驾驶员").fetchSemanticsNodes().isNotEmpty()
        }
        // Tap 1: overview primary action opens the selection page.
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasText("开始驾驶") and hasClickAction())
        composeRule.onNode(hasText("开始驾驶") and hasClickAction()).performClick()
        waitForText("真实行驶")

        // Tap 2: simulated driving enters the scenario page.
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasText("模拟驾驶") and hasClickAction())
        composeRule.onNode(hasText("模拟驾驶") and hasClickAction()).performClick()
        waitForText("选择场景")
        assertTrue(
            "preview badge missing",
            composeRule.onAllNodesWithText("预览，不计入统计").fetchSemanticsNodes().isNotEmpty(),
        )
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
