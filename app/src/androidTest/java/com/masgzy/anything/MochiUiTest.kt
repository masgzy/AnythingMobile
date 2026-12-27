package com.masgzy.anything

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.ThemeMode
import com.masgzy.anything.ui.BottomBarLayers
import com.masgzy.anything.ui.FloatingBottomBar
import com.masgzy.anything.ui.FloatingBottomBarMode
import com.masgzy.anything.ui.rememberBottomBarLayers
import com.masgzy.anything.ui.theme.AnythingTheme
import com.masgzy.anything.ui.theme.uiPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiTheme

class MochiUiTest {
    @get:Rule val rule = createAndroidComposeRule<DiagActivity>()
    private val settings = mutableStateOf(
        AppSettings(designStyle = DesignStyle.MOCHI, dynamicColor = false, themeMode = ThemeMode.LIGHT),
    )

    @Test
    fun nativeThemeTracksCustomPaletteAndBlackSurfaces() {
        var primary = Color.Unspecified
        var surface = Color.Unspecified
        rule.setContent {
            AnythingTheme(settings.value) {
                val native = MochiTheme.colorScheme
                val palette = uiPalette()
                SideEffect {
                    assertEquals(palette.primary, native.primary)
                    assertEquals(palette.secondary, native.secondary)
                    assertEquals(palette.error, native.error)
                    primary = native.primary
                    surface = palette.surface
                }
            }
        }
        val light = rule.runOnIdle { primary }
        rule.runOnIdle {
            val old = settings.value
            settings.value = old.copy(roleColors = old.roleColors.copy(primary = 0xFFE53935.toInt()))
        }
        rule.runOnIdle {
            assertNotEquals(light, primary)
            settings.value = settings.value.copy(themeMode = ThemeMode.DARK, amoled = true)
        }
        rule.runOnIdle { assertEquals(Color.Black, surface) }
    }

    @Test
    fun switchingRenderersKeepsSelectionAndOnlyOneBackgroundSource() {
        val selected = mutableIntStateOf(0)
        lateinit var layers: BottomBarLayers
        rule.setContent {
            val current = settings.value
            AnythingTheme(current) {
                val surface = uiPalette().surface
                val active = rememberBottomBarLayers(current, surface)
                SideEffect { layers = active }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.matchParentSize().then(active.pageModifier).background(surface))
                    FloatingBottomBar(selected.intValue, { selected.intValue = it }, current.showPaginator, active)
                }
            }
        }
        fun tab(label: String) = rule.onNode(hasContentDescription(label) or hasText(label))
        tab("设置").performClick()
        rule.runOnIdle {
            assertEquals(2, selected.intValue)
            assertEquals(FloatingBottomBarMode.None, layers.mode)
            settings.value = settings.value.copy(liquidGlass = true)
        }
        tab("设置").assertIsSelected()
        rule.runOnIdle {
            assertNull(layers.backdrop)
            assertTrue((layers.mochi != null) xor (layers.compat != null))
            if (layers.mode == FloatingBottomBarMode.MochiGlsl) assertTrue(MochiGraphics.legacyFullLiquidGlass)
        }
        // 分开按下与松开，让镜片确实经历一段绘制时间，而非只触发无障碍点击。
        tab("目录").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(240)
        tab("目录").performTouchInput { up() }
        rule.runOnIdle {
            assertEquals(1, selected.intValue)
            settings.value = settings.value.copy(disableAgsl = true)
        }
        rule.runOnIdle {
            assertFalse(layers.mode.usesAgsl)
            if (Build.VERSION.SDK_INT >= 33) assertEquals(FloatingBottomBarMode.CompatGlass, layers.mode)
            settings.value = settings.value.copy(showPaginator = false)
        }
        tab("目录").assertIsSelected()
        rule.runOnIdle {
            assertNull(layers.mochi)
            assertNull(layers.compat)
            assertNull(layers.backdrop)
        }
    }
}
