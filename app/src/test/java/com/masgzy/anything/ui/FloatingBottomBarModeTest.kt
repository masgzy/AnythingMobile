package com.masgzy.anything.ui

import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FloatingBottomBarModeTest {
    private val glass = AppSettings(liquidGlass = true)

    @Test
    fun mochiUsesGlslOnlyOnSupportedLegacyDevices() {
        val mochi = glass.copy(designStyle = DesignStyle.MOCHI)
        for (sdk in 24..37) {
            for (disable in listOf(false, true)) {
                val settings = mochi.copy(disableAgsl = disable)
                val actual = FloatingBottomBarMode.resolve(settings, sdk, mochiShaders = true)
                val expected = when {
                    sdk in 29..32 -> FloatingBottomBarMode.MochiGlsl
                    sdk >= 33 && !disable -> FloatingBottomBarMode.MochiAgsl
                    else -> FloatingBottomBarMode.CompatGlass
                }
                assertEquals("sdk=$sdk disable=$disable", expected, actual)
                if (disable || sdk < 33) assertFalse(actual.usesAgsl)
                assertEquals(FloatingBottomBarMode.CompatGlass, FloatingBottomBarMode.resolve(settings, sdk, false))
            }
        }
    }

    @Test
    fun mochiDoesNotCaptureThePageForSolidOrDockedTabs() {
        val mochi = glass.copy(designStyle = DesignStyle.MOCHI)
        for (sdk in listOf(24, 29, 31, 33, 37)) {
            for (settings in listOf(mochi.copy(liquidGlass = false), mochi.copy(showPaginator = false))) {
                assertEquals(FloatingBottomBarMode.None, FloatingBottomBarMode.resolve(settings, sdk, true))
            }
            assertEquals(
                FloatingBottomBarMode.resolve(glass, sdk),
                FloatingBottomBarMode.resolve(glass.copy(designStyle = DesignStyle.MIUIX), sdk, true),
            )
        }
    }

    @Test
    fun oldSystemsAndExplicitOptOutNeverUseAgsl() {
        for (sdk in listOf(24, 30, 31, 32, 33, 36)) {
            val forced = FloatingBottomBarMode.resolve(glass.copy(disableAgsl = true), sdk)
            assertEquals(FloatingBottomBarMode.CompatGlass, forced)
            assertFalse(forced.usesAgsl)
            assertEquals(
                if (sdk < 33) FloatingBottomBarMode.CompatGlass else FloatingBottomBarMode.LiquidGlass,
                FloatingBottomBarMode.resolve(glass, sdk),
            )
        }
    }

    @Test
    fun onlyFloatingGlassUsesTheCompatibilityRenderer() {
        val docked = glass.copy(showPaginator = false, disableAgsl = true)
        assertEquals(FloatingBottomBarMode.None, FloatingBottomBarMode.resolve(docked, 24))
        assertEquals(FloatingBottomBarMode.None, FloatingBottomBarMode.resolve(docked, 36))
        assertEquals(FloatingBottomBarMode.None, FloatingBottomBarMode.resolve(AppSettings(), 32))
        assertEquals(FloatingBottomBarMode.Blur, FloatingBottomBarMode.resolve(AppSettings(), 33))
    }
}
