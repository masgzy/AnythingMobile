package com.masgzy.anything.ui

import com.masgzy.anything.data.EngineBenchmarkResult
import com.masgzy.anything.data.EngineBenchmarkSize
import org.junit.Assert.*
import org.junit.Test

class EngineBenchmarkStateTest {
    @Test fun cancellationKeepsRunEngagedUntilNativeCleanupFinishes() {
        val state = EngineBenchmarkState()
        state.open()
        state.start(EngineBenchmarkSize.Quick)
        val run = checkNotNull(state.running)
        state.cancel()
        assertTrue(run.cancelled.get())
        assertTrue(state.engaged)
        assertTrue(state.cancelling)
        state.open()
        assertFalse(state.setup)
        state.finish(run, EngineBenchmarkResult("cancelled and cleaned", false, true))
        assertNull(state.running)
        assertFalse(state.cancelling)
        assertTrue(state.showResult)
    }

    @Test fun staleRunCannotPublishProgressOrResultToNewRun() {
        val state = EngineBenchmarkState()
        state.open()
        state.start(EngineBenchmarkSize.Quick)
        val old = checkNotNull(state.running)
        state.finish(old, EngineBenchmarkResult("old", true, true))
        state.closeResult()
        state.open()
        state.start(EngineBenchmarkSize.Standard)
        val current = checkNotNull(state.running)
        state.updateProgress(current, "new")
        state.updateProgress(old, "stale")
        state.finish(old, EngineBenchmarkResult("stale", true, true))
        assertSame(current, state.running)
        assertEquals("new", state.progress)
        assertFalse(state.showResult)
    }
}
