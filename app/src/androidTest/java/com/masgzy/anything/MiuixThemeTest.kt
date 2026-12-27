package com.masgzy.anything

import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.ThemeMode
import com.masgzy.anything.ui.theme.AnythingTheme
import com.masgzy.anything.ui.theme.PaletteStyle
import com.masgzy.anything.ui.theme.uiPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(AndroidJUnit4::class)
class MiuixThemeTest {
    @get:Rule
    val rule = createAndroidComposeRule<DiagActivity>()

    private val settings = mutableStateOf(
        AppSettings(designStyle = DesignStyle.MIUIX, themeMode = ThemeMode.LIGHT, dynamicColor = false),
    )

    private data class Colors(val primary: Color, val sharedPrimary: Color, val background: Color)

    private lateinit var colors: Colors

    private fun setContent() = rule.setContent {
        AnythingTheme(settings.value) {
            val native = MiuixTheme.colorScheme
            val snapshot = Colors(native.primary, uiPalette().primary, native.background)
            SideEffect { colors = snapshot }
        }
    }

    private fun currentColors(): Colors = rule.runOnIdle {
        colors.also { assertEquals(it.primary, it.sharedPrimary) }
    }

    private fun updateSettings(update: AppSettings.() -> AppSettings) {
        rule.runOnIdle { settings.value = settings.value.update() }
    }

    private fun AppSettings.withRedSeed() = copy(roleColors = roleColors.copy(primary = 0xFFE53935.toInt()))

    @Test
    fun customSeedAndPaletteUpdateAcrossThemeModes() {
        setContent()
        val light = currentColors()
        updateSettings { withRedSeed() }
        val redLight = currentColors()
        assertNotEquals(light.primary, redLight.primary)

        updateSettings { copy(paletteStyle = PaletteStyle.Monochrome) }
        val monoLight = currentColors()
        assertNotEquals(redLight.primary, monoLight.primary)

        updateSettings { copy(themeMode = ThemeMode.DARK) }
        val monoDark = currentColors()
        assertTrue(monoDark.background.luminance() < monoLight.background.luminance())
        updateSettings { copy(paletteStyle = PaletteStyle.TonalSpot) }
        val redDark = currentColors()
        assertNotEquals(monoDark.primary, redDark.primary)

        val systemIsDark = rule.runOnIdle {
            val uiMode = rule.activity.resources.configuration.uiMode
            (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        updateSettings { copy(themeMode = ThemeMode.SYSTEM) }
        assertEquals(if (systemIsDark) redDark else redLight, currentColors())
    }

    @Test
    fun dynamicColorUsesWallpaperOnlyOnSupportedAndroidVersions() {
        settings.value = settings.value.copy(dynamicColor = true)
        setContent()
        val before = currentColors()
        updateSettings { withRedSeed() }
        val after = currentColors()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertEquals(before, after)
        } else {
            assertNotEquals(before.primary, after.primary)
        }
    }
}
