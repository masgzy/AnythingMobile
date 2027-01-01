package com.masgzy.anything.ui

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.masgzy.anything.data.EngineBenchmarkResult
import com.masgzy.anything.data.EngineBenchmarkSize
import com.masgzy.anything.data.runAndroidEngineBenchmark
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal class EngineBenchmarkRun(val size: EngineBenchmarkSize) {
    val cancelled = AtomicBoolean(false)
}

internal class EngineBenchmarkState {
    var setup by mutableStateOf(false)
        private set
    var running by mutableStateOf<EngineBenchmarkRun?>(null)
        private set
    var progress by mutableStateOf("")
        private set
    var cancelling by mutableStateOf(false)
        private set
    var showResult by mutableStateOf(false)
        private set
    var report by mutableStateOf<String?>(null)
        private set

    val engaged get() = setup || running != null || showResult

    fun open() { if (running == null) setup = true }
    fun closeSetup() { setup = false }
    fun start(size: EngineBenchmarkSize) {
        if (!setup || running != null) return
        setup = false
        showResult = false
        cancelling = false
        progress = "等待后台测试线程"
        running = EngineBenchmarkRun(size)
    }
    fun cancel() {
        running?.let { it.cancelled.set(true); cancelling = true }
    }
    fun updateProgress(run: EngineBenchmarkRun, text: String) { if (running === run) progress = text }
    fun finish(run: EngineBenchmarkRun, result: EngineBenchmarkResult) {
        if (running !== run) return
        running = null
        cancelling = false
        report = result.report
        showResult = true
    }
    fun closeResult() { showResult = false }
    fun openPrevious() { if (report != null) { setup = false; showResult = true } }
}

@Composable
internal fun EngineBenchmarkEffects(state: EngineBenchmarkState) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) state.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); state.cancel() }
    }
    val run = state.running
    LaunchedEffect(state, run) {
        if (run == null) return@LaunchedEffect
        try {
            val result = runAndroidEngineBenchmark(context, run.size, run.cancelled) { text ->
                // Native work and cleanup stay on IO; Compose state is only written on Main.
                launch(Dispatchers.Main.immediate) { state.updateProgress(run, text) }
            }
            state.finish(run, result)
        } catch (_: CancellationException) {
            // Native cleanup has already completed before the runner propagates cancellation.
            state.finish(run, EngineBenchmarkResult("测试因页面或生命周期变化取消，已执行独立资源的安全收尾。若原生关闭失败，测试缓存会保留，避免删除仍在写入的索引。", false, false))
        } catch (e: Exception) {
            state.finish(run, EngineBenchmarkResult("无法开始 Android 引擎测试：${e.message}", false, false))
        }
    }
}

@Composable
internal fun EngineBenchmarkDialogs(state: EngineBenchmarkState, productionScanning: Boolean) {
    if (state.setup) {
        EngineBenchmarkDialog("Android 引擎性能测试", state::closeSetup) {
            AppText("在本机通过 JNI 测量文件与全文建索引、DOCX 字节解析、无变更增量、少量变更增量和分页搜索，不是界面帧率测试。")
            AppText("使用独立临时目录和独立 RustEngine（2 个工作线程），不读取用户文档、不修改现有索引，也不会取消实际扫描。受控 DOCX 不代表真实文档性能。")
            AppText("快速：共 1000 文件（含 12 DOCX），至少 32 MiB 空间余量。标准：共 12000 文件（含 90 DOCX），至少 192 MiB 余量。余量含文件块与索引，不是实际占用；结束自动清理。")
            AppText("可能耗时数秒到数分钟并增加发热和耗电；扫描每阶段最多等待 120 秒。可随时取消，当前 JNI 解析可能需等待最多约 45 秒后再关闭清理。切到后台自动取消。")
            if (productionScanning) AppText("实际索引正在扫描：为避免资源竞争，请等待完成后再开始。")
            listOf(EngineBenchmarkSize.Standard, EngineBenchmarkSize.Quick).forEach { size ->
                AppButton(onClick = { state.start(size) }, modifier = Modifier.fillMaxWidth(), enabled = !productionScanning) {
                    AppText("开始${size.label}测试 · ${size.files} 文件（含 ${size.documents} DOCX）")
                }
            }
            if (state.report != null) AppTextButton(state::openPrevious, Modifier.fillMaxWidth()) { AppText("查看上次结果") }
            AppTextButton(state::closeSetup, Modifier.fillMaxWidth()) { AppText("取消") }
        }
    } else if (state.running != null) {
        EngineBenchmarkDialog("Android 引擎测试中", state::cancel) {
            AppText(state.progress)
            AppText(if (state.cancelling) "正在取消并清理独立索引，请稍候。当前 JNI 解析不能强行中断。" else "受控临时样本；实际用户索引保持独立。请勿同时更新索引，避免影响计时。")
            if (!state.cancelling) AppButton(state::cancel, Modifier.fillMaxWidth()) { AppText("取消测试并清理") }
        }
    } else if (state.showResult) {
        val context = LocalContext.current
        var copied by remember(state.report) { mutableStateOf(false) }
        EngineBenchmarkDialog("Android 引擎测试结果", state::closeResult) {
            AppText(state.report.orEmpty())
            AppButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)?.let {
                    it.setPrimaryClip(ClipData.newPlainText("AnythingMobile Android 引擎基准", state.report.orEmpty()))
                    copied = true
                }
            }, modifier = Modifier.fillMaxWidth()) { AppText(if (copied) "已复制" else "复制结果") }
            AppTextButton(state::closeResult, Modifier.fillMaxWidth()) { AppText("关闭") }
        }
    }
}

@Composable
private fun EngineBenchmarkDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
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
