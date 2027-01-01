package com.masgzy.anything.data

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanBudgetTest {
    private fun workers(
        cores: Int = 8, spareMiB: Long? = 2048, lowMemory: Boolean = false,
        lowRam: Boolean = false, thermal: Int? = null,
    ) = ScanBudget.workerLimit(cores, spareMiB?.times(1024L * 1024L), lowMemory, lowRam, thermal)

    @Test fun cpuAndEngineBoundsStillApplyWithoutThermalSupport() {
        assertEquals(1, workers(cores = 0))
        assertEquals(3, workers(cores = 3))
        assertEquals(8, workers(cores = 16))
        assertEquals(4, workers(spareMiB = null))
    }

    @Test fun reserveIsMeasuredAboveTheSystemsLowMemoryThreshold() {
        assertEquals(1, workers(spareMiB = -1))
        assertEquals(1, workers(spareMiB = 127))
        assertEquals(2, workers(spareMiB = 128))
        assertEquals(4, workers(spareMiB = 512))
        assertEquals(8, workers(spareMiB = 1024))
        assertEquals(2, workers(lowRam = true))
        assertEquals(1, workers(lowMemory = true))
    }

    @Test fun strongestConstraintWinsAndRecoveryIsNotSticky() {
        assertEquals(4, workers(thermal = PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(2, workers(thermal = PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(1, workers(thermal = PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(1, workers(thermal = PowerManager.THERMAL_STATUS_CRITICAL))
        assertEquals(2, workers(lowRam = true, thermal = PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(1, workers(cores = 1, thermal = PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(8, workers(thermal = PowerManager.THERMAL_STATUS_NONE))
    }
}
