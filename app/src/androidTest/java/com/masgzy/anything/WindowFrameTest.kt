package com.masgzy.anything

import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import com.masgzy.anything.data.WindowFrameTestResult
import com.masgzy.anything.data.measureWindowFrames
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class WindowFrameTest {
    @Test
    fun capturesHardwareWindowFramesWithoutRootOrAdb() {
        val completed = LinkedBlockingQueue<Result<WindowFrameTestResult>>()
        ActivityScenario.launch(DiagActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val content = View(activity).apply { setBackgroundColor(Color.RED) }
                activity.setContentView(content)
                activity.lifecycleScope.launch {
                    completed.offer(runCatching {
                        withTimeout(5_000) { while (!content.hasWindowFocus()) delay(50) }
                        val animation = ValueAnimator.ofFloat(0.2f, 1f).apply {
                            duration = 300
                            repeatMode = ValueAnimator.REVERSE
                            repeatCount = ValueAnimator.INFINITE
                            addUpdateListener { content.alpha = it.animatedValue as Float }
                            start()
                        }
                        try {
                            measureWindowFrames(activity.window, durationMs = 1_500)
                        } finally {
                            animation.cancel()
                        }
                    })
                }
            }
            val result = checkNotNull(completed.poll(10, TimeUnit.SECONDS)).getOrThrow()
            assertTrue("Expected window frame samples: $result", result is WindowFrameTestResult.Measured)
            assertTrue((result as WindowFrameTestResult.Measured).stats.count >= 5)
        }
    }
}
