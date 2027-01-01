package com.masgzy.anything.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.data.FRAME_TEST_SECONDS
import com.masgzy.anything.data.WindowFrameTestResult
import com.masgzy.anything.data.measureWindowFrames
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.delay
import java.util.Locale

internal enum class FrameTestAction(val label: String, val instruction: String) {
    ListScroll("滚动列表", "在同一列表连续上下滑动"),
    TabTap("点击底栏切页", "反复点击底栏，在相同页面间切换"),
    PageSwipe("左右滑动切页", "不要点底栏，反复左右滑动页面"),
}

internal data class FrameTestAppearance(val style: String, val mode: FloatingBottomBarMode, val floating: Boolean) {
    val description: String get() = "$style / " + when (mode) {
        FloatingBottomBarMode.LiquidGlass -> "AGSL 液态玻璃"
        FloatingBottomBarMode.CompatGlass -> "兼容液态玻璃"
        FloatingBottomBarMode.MochiAgsl -> "Mochi AGSL 玻璃"
        FloatingBottomBarMode.MochiGlsl -> "Mochi GLSL 玻璃"
        FloatingBottomBarMode.Blur -> "普通模糊（液态玻璃关闭）"
        FloatingBottomBarMode.None -> if (floating) "实色悬浮" else "贴底导航"
    }
}

internal class FrameTestRun(val action: FrameTestAction, val appearance: FrameTestAppearance)

internal class FrameTestState {
    var setup by mutableStateOf(false)
        private set
    var running by mutableStateOf<FrameTestRun?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var showResult by mutableStateOf(false)
        private set
    var report by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val engaged get() = setup || running != null || showResult

    fun open() { if (running == null) setup = true }
    fun closeSetup() { setup = false }
    fun start(action: FrameTestAction, appearance: FrameTestAppearance) {
        if (!setup || running != null) return
        setup = false
        countdown = 3
        running = FrameTestRun(action, appearance)
    }

    fun tick(seconds: Int) { countdown = seconds }
    fun cancel() { running = null; countdown = 0 }
    fun closeResult() { showResult = false }
    fun openPrevious() {
        if (report == null) return
        setup = false
        error = null
        showResult = true
    }

    fun finish(run: FrameTestRun, result: WindowFrameTestResult) {
        if (running !== run) return
        cancel()
        when (result) {
            is WindowFrameTestResult.Measured -> {
                report = result.report(run.action, run.appearance)
                error = null
            }
            is WindowFrameTestResult.Unavailable -> error = result.reason
        }
        showResult = true
    }
}

@Composable
internal fun FrameTestEffects(window: Window, state: FrameTestState, appearance: FrameTestAppearance) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) state.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); state.cancel() }
    }
    val run = state.running
    LaunchedEffect(window, state, run, appearance) {
        if (run == null || state.running !== run) return@LaunchedEffect
        if (run.appearance != appearance) {
            state.finish(run, WindowFrameTestResult.Unavailable("测试期间底栏模式变化，本轮未记录。"))
            return@LaunchedEffect
        }
        for (second in 3 downTo 1) {
            state.tick(second)
            delay(1000)
        }
        state.tick(0)
        // Let the countdown label leave the window before taking the timing baseline.
        repeat(2) { withFrameNanos {} }
        if (state.running === run) state.finish(run, measureWindowFrames(window))
    }
}

@Composable
internal fun FrameTestCountdown(state: FrameTestState, modifier: Modifier = Modifier) {
    val seconds = state.countdown
    val action = state.running?.action
    if (seconds == 0 || action == null) return
    val palette = uiPalette()
    AppText(
        "${seconds} 秒后开始 · ${action.label}",
        modifier.background(palette.primaryContainer, RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = palette.onPrimaryContainer,
        fontSize = 14.sp,
    )
}

@Composable
internal fun FrameTestDialogs(state: FrameTestState, appearance: FrameTestAppearance) {
    if (state.setup) {
        FrameTestDialog("性能测试", state::closeSetup) {
            AppText("${appearance.description}。选一种动作，倒计时结束后连续操作 $FRAME_TEST_SECONDS 秒。测试时请勿切到后台、打开弹窗或修改外观。")
            AppText("对比时请用相同页面和动作，等索引更新结束后再测。")
            FrameTestAction.entries.forEach { action ->
                AppButton({ state.start(action, appearance) }, Modifier.fillMaxWidth()) { AppText(action.label) }
            }
            if (state.report != null) {
                AppTextButton(state::openPrevious, Modifier.fillMaxWidth()) { AppText("查看上次结果") }
            }
            AppTextButton(state::closeSetup, Modifier.fillMaxWidth()) { AppText("取消") }
        }
    } else if (state.showResult) {
        val context = LocalContext.current
        var copied by remember { mutableStateOf(false) }
        val report = state.report.takeIf { state.error == null }
        FrameTestDialog("性能测试结果", state::closeResult) {
            AppText(state.error ?: report.orEmpty())
            if (report != null) {
                AppText("仅统计应用窗口实际报告的帧，不是 FPS 或手势响应延迟。背景是否及时刷新仍需目测。")
                AppButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("AnythingMobile 性能测试", report))
                        copied = true
                    }
                }, modifier = Modifier.fillMaxWidth()) { AppText(if (copied) "已复制" else "复制结果") }
            }
            AppTextButton(state::closeResult, Modifier.fillMaxWidth()) { AppText("关闭") }
        }
    }
}

/** Use a separate window, including on Android 8.1 where Mochi uses the same dialog approach. */
@Composable
private fun FrameTestDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val palette = uiPalette()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().background(palette.surface, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppText(title, color = palette.onSurface, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

private fun WindowFrameTestResult.Measured.report(action: FrameTestAction, appearance: FrameTestAppearance): String {
    fun ns(value: Long) = String.format(Locale.ROOT, "%.2f", value / 1_000_000.0)
    val hz = String.format(Locale.ROOT, "%.2f", refreshHz)
    val pct = String.format(Locale.ROOT, "%.1f", stats.overBudget * 100.0 / stats.count)
    return buildString {
        appendLine("AnythingMobile ${BuildConfig.VERSION_NAME} · ${BuildConfig.FLAVOR}/${BuildConfig.BUILD_TYPE}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine(appearance.description)
        appendLine("${action.label}：${action.instruction} · ${FRAME_TEST_SECONDS} 秒")
        appendLine("起始刷新率 $hz Hz · 帧预算 ${ns(budgetNs)} ms")
        appendLine("有效帧 ${stats.count} · 超预算 ${stats.overBudget} 帧 ($pct%)")
        appendLine("P50 ${ns(stats.p50Ns)} / P95 ${ns(stats.p95Ns)} / 最慢 ${ns(stats.worstNs)} ms")
        append("系统未送达报告 ${stats.lostReports} · 超出采样上限 ${stats.overflow}")
        if (stats.count < 30) append("\n样本少于 30 帧，建议持续操作后重测。")
        if (stats.lostReports > 0 || stats.overflow > 0) append("\n部分报告缺失，结果仅供参考。")
    }
}
