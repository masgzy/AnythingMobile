package com.masgzy.anything.data

import kotlin.math.ceil

internal data class FrameTestStats(
    val count: Int,
    val p50Ns: Long,
    val p95Ns: Long,
    val worstNs: Long,
    val overBudget: Int,
    val lostReports: Long,
    val overflow: Int,
)

/** The listener thread writes; the UI thread takes one snapshot after the run. */
internal class FrameTestSamples(private val budgetNs: Long, limit: Int = 4096) {
    private val samples = LongArray(limit)
    private var count = 0
    private var lostReports = 0L
    private var overflow = 0

    @Synchronized
    fun add(durationNs: Long, droppedReports: Int) {
        lostReports += droppedReports.coerceAtLeast(0)
        if (durationNs <= 0) return
        if (count < samples.size) samples[count++] = durationNs else overflow++
    }

    @Synchronized
    fun summarize(): FrameTestStats? {
        if (count == 0) return null
        val sorted = samples.copyOf(count)
        sorted.sort()
        fun percentile(p: Double) = sorted[ceil(count * p).toInt() - 1]
        return FrameTestStats(
            count, percentile(0.50), percentile(0.95), sorted.last(),
            sorted.count { it > budgetNs }, lostReports, overflow,
        )
    }
}
