package com.masgzy.anything

import android.util.Log
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.masgzy.anything.data.EngineBenchmarkSize
import com.masgzy.anything.data.runAndroidEngineBenchmark
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** Dedicated Actions timing run; ordinary instrumentation still covers the quick lifecycle tests. */
@LargeTest
class EnginePerformanceTest {
    @Test fun controlledAndroidEngineBenchmark() = runBlocking {
        // Emit each line separately to avoid logcat's per-entry length limit. The host collector
        // requires both markers and successful checks: a crash/timeout cannot yield a valid report.
        Log.i(TAG, "AM_ENGINE_BENCHMARK_BEGIN")
        val size = when (val argument = InstrumentationRegistry.getArguments().getString("engineBenchmarkSize", "standard")) {
            "standard" -> EngineBenchmarkSize.Standard
            "quick" -> EngineBenchmarkSize.Quick
            else -> error("Unknown engineBenchmarkSize: $argument")
        }
        Log.i(TAG, "Android 仪器化引擎性能测试 · ${size.label}样本 · Debug 包；不是 UI 帧耗时。")
        Log.i(TAG, "共享 runner / 模拟器结果只供趋势参考，不代表手机真机或 Release 性能，不设置固定耗时门槛。")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val result = runAndroidEngineBenchmark(context, size, AtomicBoolean(false)) {}
        result.report.lineSequence().forEach { Log.i(TAG, it) }
        Log.i(TAG, "AM_ENGINE_BENCHMARK_END completed=${result.completed} cleaned=${result.cleaned}")
        assertTrue(result.report, result.completed)
        assertTrue(result.report, result.cleaned)
    }

    private companion object {
        const val TAG = "EngineBenchmarkCi"
    }
}
