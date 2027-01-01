package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTestSamplesTest {
    @Test
    fun reportsNearestRankPercentilesAndFramesOverBudget() {
        val samples = FrameTestSamples(budgetNs = 16_000_000)
        for (ms in 20 downTo 1) samples.add(ms * 1_000_000L, 0)
        assertEquals(FrameTestStats(20, 10_000_000, 19_000_000, 20_000_000, 4, 0, 0), samples.summarize())
    }

    @Test
    fun invalidDurationsAreNotFramesAndMissingReportsAreNotJank() {
        val samples = FrameTestSamples(budgetNs = 10, limit = 2)
        samples.add(0, 3)
        samples.add(-1, 0)
        assertNull(samples.summarize())
        samples.add(10, 0)
        samples.add(11, 2)
        samples.add(30, 0)
        assertEquals(FrameTestStats(2, 10, 11, 11, 1, 5, 1), samples.summarize())
    }
}
