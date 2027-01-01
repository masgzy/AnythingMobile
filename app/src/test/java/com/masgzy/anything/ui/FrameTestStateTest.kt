package com.masgzy.anything.ui

import com.masgzy.anything.data.WindowFrameTestResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTestStateTest {
    @Test
    fun cancelledRunCannotPublishItsResultToAnotherRunOfTheSameAction() {
        val state = FrameTestState()
        val appearance = FrameTestAppearance("MOCHI", FloatingBottomBarMode.CompatGlass, true)
        state.open()
        state.start(FrameTestAction.TabTap, appearance)
        val old = checkNotNull(state.running)
        state.cancel()
        assertFalse(state.engaged)
        state.open()
        state.start(old.action, appearance)
        val current = checkNotNull(state.running)
        assertNotSame(old, current)
        state.finish(old, WindowFrameTestResult.Unavailable("已取消"))
        assertSame(current, state.running)
        assertFalse(state.showResult)
        state.finish(current, WindowFrameTestResult.Unavailable("无样本"))
        assertNull(state.running)
        assertTrue(state.showResult)
    }
}
