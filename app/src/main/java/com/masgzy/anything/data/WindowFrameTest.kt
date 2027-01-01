package com.masgzy.anything.data

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import kotlinx.coroutines.delay
import kotlin.math.roundToLong

internal const val FRAME_TEST_SECONDS = 15

internal sealed interface WindowFrameTestResult {
    data class Measured(val refreshHz: Float, val budgetNs: Long, val stats: FrameTestStats) : WindowFrameTestResult
    data class Unavailable(val reason: String) : WindowFrameTestResult
}

/** Measures the actual Activity window, not a synthetic Compose canvas or the dialog window. */
internal suspend fun measureWindowFrames(
    window: Window,
    durationMs: Long = FRAME_TEST_SECONDS * 1000L,
): WindowFrameTestResult {
    val decor = window.decorView
    if (!decor.isHardwareAccelerated) return WindowFrameTestResult.Unavailable("此窗口未启用硬件加速。")
    if (!decor.hasWindowFocus()) return WindowFrameTestResult.Unavailable("窗口未获得焦点，请关闭其他弹窗后重试。")
    val refreshHz = decor.display?.refreshRate?.takeIf { it.isFinite() && it > 0f }
        ?: return WindowFrameTestResult.Unavailable("无法读取屏幕刷新率。")
    val budgetNs = (1_000_000_000.0 / refreshHz).roundToLong()
    val samples = FrameTestSamples(budgetNs)
    val worker = HandlerThread("AnythingFrameTest").apply { start() }
    var lostFocus = false
    val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) lostFocus = true
    }
    val observer = decor.viewTreeObserver
    val startNs = System.nanoTime()
    val endNs = startNs + durationMs * 1_000_000L
    val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val timestamp = if (Build.VERSION.SDK_INT >= 26) {
            metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP).takeIf { it > 0 }
        } else null
        // 24–25 do not expose the intended vsync timestamp; bound by delivery time there.
        if ((timestamp ?: System.nanoTime()) in startNs until endNs) {
            samples.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION), dropped)
        }
    }
    var installed = false
    try {
        observer.addOnWindowFocusChangeListener(focusListener)
        try {
            window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
            installed = true
        } catch (_: RuntimeException) {
            return WindowFrameTestResult.Unavailable("设备未能启用窗口帧采集。")
        }
        // Give the render thread time to deliver the last in-range frames.
        delay(durationMs + 250L)
        if (lostFocus || !decor.hasWindowFocus()) {
            return WindowFrameTestResult.Unavailable("测试期间窗口失去焦点，本轮未记录。")
        }
        if (decor.display?.refreshRate != refreshHz) {
            return WindowFrameTestResult.Unavailable("测试前后屏幕刷新率不同，请固定刷新率后重试。")
        }
        return samples.summarize()?.let { WindowFrameTestResult.Measured(refreshHz, budgetNs, it) }
            ?: WindowFrameTestResult.Unavailable("没有采到有效帧，请在测试期间持续操作页面。")
    } finally {
        if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focusListener)
        if (installed) window.removeOnFrameMetricsAvailableListener(listener)
        worker.quitSafely()
    }
}
