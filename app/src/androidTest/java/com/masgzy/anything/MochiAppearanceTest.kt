package com.masgzy.anything

import android.view.KeyEvent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.SettingsRepository
import com.masgzy.anything.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MochiAppearanceTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun appearancePickersStayOnSettingsAfterFreshLaunchWithSavedMochiStyle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val settings = SettingsRepository(instrumentation.targetContext)
        val original = settings.load()
        try {
            settings.applyAppearanceTestSettings(original.copy(
                designStyle = DesignStyle.MOCHI,
                themeMode = ThemeMode.LIGHT,
                showPaginator = true,
                liquidGlass = false,
                welcomeSeen = true,
                autoCheckUpdates = false,
                autoScanOnEnter = false,
            ))
            // 先结束旧 Activity，再让新的 ViewModel 从磁盘设置进入 Mochi，
            // 不在同一个界面会话里先切一次风格，也不复用导航状态。
            ActivityScenario.launch(MainActivity::class.java).close()
            ActivityScenario.launch(MainActivity::class.java).use {
                tap(hasText("设置") or hasContentDescription("设置"))

                tap(hasText("主题模式"))
                val dark = rule.onNode(hasText("深色") and hasClickAction())
                dark.assertIsDisplayed()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                dark.assertDoesNotExist()
                rule.onNode(hasText("主题模式") and hasClickAction()).assertIsDisplayed()

                tap(hasText("主题模式"))
                tap(hasText("深色"))
                rule.waitForIdle()
                assertEquals(ThemeMode.DARK, settings.load().themeMode)

                tap(hasText("设计风格"))
                rule.onNode(hasText("Miuix · HyperOS 风格") and hasClickAction()).assertIsDisplayed()
                tap(hasText("Material Design 3"))
                rule.onNode(hasText("设计风格") and hasClickAction()).assertIsDisplayed()
                assertEquals(DesignStyle.MATERIAL, settings.load().designStyle)
            }
        } finally {
            settings.applyAppearanceTestSettings(original)
        }
    }

    private fun tap(label: SemanticsMatcher) {
        rule.onNode(label and hasClickAction()).assertIsDisplayed().performTouchInput { click(center) }
    }

    private fun SettingsRepository.applyAppearanceTestSettings(settings: AppSettings) {
        setDesignStyle(settings.designStyle)
        setThemeMode(settings.themeMode)
        setShowPaginator(settings.showPaginator)
        setLiquidGlass(settings.liquidGlass)
        setWelcomeSeen(settings.welcomeSeen)
        setAutoCheckUpdates(settings.autoCheckUpdates)
        setAutoScanOnEnter(settings.autoScanOnEnter)
    }
}
