package com.masgzy.anything.ui

import com.masgzy.anything.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FloatingBottomBarModeTest {
    private val glass = AppSettings(liquidGlass = true)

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
