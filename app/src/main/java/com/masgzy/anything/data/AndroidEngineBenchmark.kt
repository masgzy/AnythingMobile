package com.masgzy.anything.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.rust.ProgressListener
import com.masgzy.anything.rust.RustEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private val benchmarkMutex = Mutex()

internal suspend fun runAndroidEngineBenchmark(
    context: Context,
    size: EngineBenchmarkSize,
    cancelled: AtomicBoolean,
    progress: (String) -> Unit,
): EngineBenchmarkResult = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    if (!benchmarkMutex.tryLock()) return@withContext EngineBenchmarkResult("上一轮测试仍在关闭清理，请稍后再试。", false, false)
    try {
        EngineBenchmarkRunner(app.cacheDir, benchmarkEnvironment(app), ::AndroidBenchmarkEngine)
            .run(size, cancelled, progress)
    } finally {
        benchmarkMutex.unlock()
    }
}

/** This adapter is only constructed on Android, so every timed operation crosses the real JNI. */
private class AndroidBenchmarkEngine(indexDirectory: File) : BenchmarkEngine {
    private val handle = RustEngine.newEngine(2, indexDirectory.absolutePath).also { check(it != 0L) { "独立引擎初始化失败" } }
    override val version: String get() = "${RustEngine.engineVersion()} / ABI ${RustEngine.abiVersion()}"

    override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats {
        val finished = CompletableDeferred<String>()
        val error = AtomicReference<String?>(null)
        RustEngine.setListener(handle, object : ProgressListener {
            override fun onProgress(phase: String?, done: Long) = Unit
            override fun onFinished(statsJson: String?) {
                if (statsJson == null) finished.completeExceptionally(IllegalStateException("扫描未返回统计"))
                else finished.complete(statsJson)
            }
            override fun onError(phase: String?, message: String?) { error.compareAndSet(null, "$phase: $message") }
        })
        try {
            RustEngine.startScan(handle, JSONObject().put("roots", JSONArray().put(root.absolutePath))
                .put("mode", if (incremental) "incremental" else "full").put("worker_limit", 2).toString())
            val json = try {
                withTimeout(120_000L) {
                    coroutineScope {
                        val cancelWatcher = launch {
                            while (!finished.isCompleted) {
                                currentCoroutineContext().ensureActive()
                                if (cancelled.get()) finished.cancel(CancellationException("用户取消"))
                                delay(20)
                            }
                        }
                        // No timer polling on the success path: resume directly from the callback.
                        // isScanning=false precedes onFinished and must not finish this stage.
                        try { JSONObject(finished.await()) } finally { cancelWatcher.cancel() }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                throw IllegalStateException("扫描超过 120 秒，已请求取消并等待安全清理", e)
            }
            check(error.get() == null) { "扫描报告错误：${error.get()}" }
            val extras = listOf("walk_ms", "parse_ms", "finalize_ms", "parse_attempted", "parse_skipped", "parse_failed", "parse_reused")
                .filter(json::has).joinToString(" / ") { "$it=${json.optLong(it)}" }
            return BenchmarkScanStats(json.getLong("files"), json.getLong("indexed"), json.getLong("added"),
                json.getLong("updated"), json.getLong("removed"), json.getLong("docs_found"), json.getLong("docs_indexed"),
                json.getLong("duration_ms"), json.optBoolean("cancelled"), if (extras.isEmpty()) "" else "；$extras")
        } finally {
            // A timeout/cancel only affects this owned handle; close() later joins before cleanup.
            if (!finished.isCompleted || finished.isCancelled) RustEngine.cancelScan(handle)
            RustEngine.setListener(handle, null)
        }
    }

    override fun extract(name: String, bytes: ByteArray): String = RustEngine.extractDoc(handle, name, bytes)

    override fun search(query: String, content: Boolean, cancelled: AtomicBoolean): BenchmarkSearchResult {
        val request = JSONObject().put("query", query).put("tab", if (content) "content" else "name")
            .put("sort", "original").put("descending", false).put("extensions", JSONArray())
            .put("offset", 0).put("limit", 50).toString()
        val response = RustEngine.searchPageCancellable(handle, request, cancelled)
            ?: throw CancellationException("查询已取消")
        val json = JSONObject(response)
        return BenchmarkSearchResult(json.getJSONArray("hits").length(), json.getLong("total"), json.getBoolean("total_exact"))
    }

    override fun close() { RustEngine.close(handle) }
}

private fun benchmarkEnvironment(context: Context): String {
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
    val power = context.getSystemService(PowerManager::class.java)
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val batteryPercent = if (level >= 0 && scale > 0) "${level * 100 / scale}%" else "未知"
    val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
    val thermal = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus?.toString() ?: "未知" else "API<29"
    return buildString {
        appendLine("AnythingMobile ${BuildConfig.VERSION_NAME} · ${BuildConfig.FLAVOR}/${BuildConfig.BUILD_TYPE}")
        appendLine("开始时间 ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.ROOT).format(java.util.Date())}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("进程 ${if (Process.is64Bit()) "64" else "32"} 位 · ABI ${Build.SUPPORTED_ABIS.joinToString()} · 可用 CPU ${Runtime.getRuntime().availableProcessors()}")
        appendLine("内存可用/总计 ${memory.availMem / 1024 / 1024}/${memory.totalMem / 1024 / 1024} MiB · 缓存可用 ${context.cacheDir.usableSpace / 1024 / 1024} MiB")
        append("开始时：电量 $batteryPercent · 电池温度 ${if (temperature >= 0) "${temperature / 10.0}℃" else "未知"} · 省电 ${power?.isPowerSaveMode} · 热状态 $thermal（系统枚举 0=正常，数值越高越热）")
    }
}
