package com.masgzy.anything.data

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.masgzy.anything.StoragePermissions
import com.masgzy.anything.data.office.LegacyOfficeParser
import com.masgzy.anything.log.AppLogger
import com.masgzy.anything.rust.ProgressListener
import com.masgzy.anything.rust.RustEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class EngineMemoryCallbacks(private val handle: Long) : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onTrimMemory(level: Int) {
        // 含新系统仍会发送的 UI_HIDDEN / BACKGROUND；缓存可随时从索引重建。
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) onLowMemory()
    }

    override fun onLowMemory() {
        runCatching { RustEngine.trimMemory(handle) }
    }
}

/** UI 层搜索结果条目。 */
data class UiHit(
    val path: String,
    val name: String,
    val size: Long,
    val mtime: Long,
    val matched: String, // "name" | "content"
    val kind: String,    // "file" | "folder"
    val snippet: String,
) {
    val isFolder: Boolean get() = kind == "folder"
}

/** 索引状态横条状态。 */
enum class ScanPhase { IDLE, FIRST_BUILD, UPDATING, SAF, SAF_COMMIT }

/** 引擎统计快照（目录页索引状态卡）。 */
data class IndexStats(
    val indexed: Long,
    val docsFound: Long,
    val docsIndexed: Long,
    val external: Long,
    val finishedAt: String,
)

/** 界面状态。 */
data class EngineUiState(
    val ready: Boolean = false,
    /** 引擎初始化失败的原因；null 表示引擎正常。引擎不可用时界面进入降级模式。 */
    val initError: String? = null,
    val phase: ScanPhase = ScanPhase.IDLE,
    /** 本次已扫描文件数（进度提示用）。 */
    val scanned: Long = 0,
    /** 本轮已解析入库的文档篇数（全文索引阶段，与扫描计数分开上报）。 */
    val docsIndexed: Long = 0,
    /** 最近一次扫描摘要（用于"索引更新完成"提示）。 */
    val lastSummary: ScanSummary? = null,
    val statusText: String = "就绪",
)

/**
 * 一次扫描/索引更新的结果摘要。
 *
 * seq：仓库内单调递增序号 —— 参与 equals 判等。若没有它，连续两轮
 * "零变化 + 恰好同毫秒耗时"的增量扫描会产生逐字段相等的摘要，
 * UI 侧 "s == shownSummary 则跳过" 的去重逻辑会把第二轮完成事件
 * 误判为重组重放而直接 return，导致横条永远停在「更新索引中」。
 * recovered：本轮完成非引擎回调正常上报，而是看门狗兑底恢复 —— UI 据此
 * 展示不同文案（而非伪装成正常完成）。
 */
data class ScanSummary(
    val files: Long,
    val added: Long,
    val updated: Long,
    val removed: Long,
    val durationMs: Long,
    val cancelled: Boolean,
    val firstBuild: Boolean,
    val seq: Long = 0L,
    val recovered: Boolean = false,
    /** 监听事件不弹完成横条、不联动 Shizuku 枚举。 */
    val local: Boolean = false,
    val diagnostics: ScanDiagnostics? = null,
) {
    /** 是否发生了实际变化（决定"索引更新完成"提示是否带变化数）。 */
    val changed: Boolean get() = added > 0 || updated > 0 || removed > 0
}

/**
 * Rust 核心引擎的 Kotlin 封装（alpha20 起：libanything.so 替代 Go/gomobile AAR）。
 *
 * 鲁棒性设计：
 *  - 引擎在后台线程构造（构造时会同步恢复磁盘索引快照，避免主线程卡顿），
 *    构造失败（如个别设备 .so 加载异常）不会抛出崩溃，
 *    而是进入降级模式：界面可见 initError 提示，所有引擎调用安全跳过；
 *  - 就绪前 repoState.ready == false，自动扫描与手动按钮均被挡住；
 *  - 所有跨语言调用均 runCatching 包裹，JSON 解析失败不影响 UI 状态。
 *
 * 索引持久化：引擎指向 filesDir/engine_index，扫描收尾自动落盘，
 * 下次启动构造即恢复 —— 打开即可搜索，不再每次全量重建。
 * 正文由 Rust 侧 tantivy 持久化（filesDir/engine_index/fts），
 * 名称/目录/外部条目由快照 index.snap 持久化。
 *
 * 引擎 API（JNI 句柄式，见 rust/RustEngine.kt 契约）：
 *   newEngine(workers, dir) → handle / setListener(h, l) / startScan(h, json) /
 *   searchPage(h, json) / removePaths(h, json) / cancelScan(h) / isScanning(h) / stats(h)
 */
class EngineRepository(context: Context) {

    companion object {
        /**
         * 进程级共享引擎句柄（0 = 未创建/失败）。tantivy 索引目录同样
         * 持有独占锁：同目录第二个 writer 实例会创建失败导致全文索引
         * 降级，因此引擎必须单实例 —— Activity/ViewModel 重建一律复用。
         */
        @Volatile
        private var sharedHandle: Long = 0L
        private val engineLock = Any()

        /** FFI ABI 版本期望值（与 Rust 侧 ABI_VERSION 对齐）。 */
        private const val EXPECTED_ABI = 3

        private const val TAG = "AnythingEngine"

        fun acquireEngine(context: Context): Long {
            if (sharedHandle != 0L) return sharedHandle
            synchronized(engineLock) {
                if (sharedHandle != 0L) return sharedHandle
                val directory = File(context.applicationContext.filesDir, "engine_index")
                SafStage.clearAbandoned(directory)
                val dir = directory.absolutePath
                val handle = runCatching {
                    // 先触发 so 加载 + ABI 校验，再创建引擎
                    val abi = RustEngine.abiVersion()
                    if (abi != EXPECTED_ABI) {
                        android.util.Log.e(
                            "AnythingEngine",
                            "FFI ABI 不匹配: 期望 $EXPECTED_ABI 实际 $abi（安装包损坏或版本混装）"
                        )
                        return 0L
                    }
                    RustEngine.newEngine(0, dir)
                }.onFailure { t ->
                    android.util.Log.e("AnythingEngine", "Rust 引擎初始化失败", t)
                }.getOrDefault(0L)
                if (handle != 0L) {
                    // 与进程级句柄同寿命，只注册一次，不持有 Activity 或仓库。
                    sharedHandle = handle
                    runCatching {
                        context.applicationContext.registerComponentCallbacks(EngineMemoryCallbacks(handle))
                    }.onFailure { AppLogger.w(TAG, "无法注册内存回收回调: ${it.message}") }
                }
                return sharedHandle
            }
        }
    }

    private val appContext = context.applicationContext

    /** 引擎句柄；0 = 初始化失败，进入降级模式。后台线程构造，@Volatile 保证可见性。 */
    @Volatile
    private var engine: Long = 0L

    private val _state = MutableStateFlow(
        EngineUiState(statusText = "正在准备引擎…")
    )
    val state: StateFlow<EngineUiState> = _state

    /** 看门狗作用域（alpha21：兑底覆盖扫描异常死亡/回调丢失导致的状态卡死）。 */
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var watchdogJob: Job? = null

    /** 本轮扫描开始时刻（看门狗硬超时用）；0 = 无进行中的扫描。 */
    @Volatile
    private var scanStartedAt = 0L

    /** 完成摘要序号（单调递增，见 [ScanSummary.seq]）。 */
    @Volatile
    private var summarySeq = 0L

    @Volatile private var localScan = false

    internal fun watchDirectories(): List<String> = runCatching {
        val dirs = JSONArray(RustEngine.watchDirectories(engine))
        List(dirs.length()) { dirs.getString(it) }
    }.getOrDefault(emptyList())

    private val listener = object : ProgressListener {
            override fun onProgress(phase: String?, done: Long) {
                AppLogger.d(TAG, "onProgress phase=$phase done=$done")
                if (phase == "saf") {
                    _state.update { it.copy(statusText = "正在保存目录索引… 已处理 $done 项") }
                    return
                }
                // phase="index"：文档解析阶段（大文档解析期间文件计数会停顿，
                // 单独上报让用户看到进展而非卡住的扫描数）
                val indexing = phase == "index"
                val text = if (indexing) "正在处理文档内容… 已处理 $done 篇"
                else "更新索引中… 已扫描 $done 项"
                _state.value = _state.value.copy(
                    scanned = if (indexing) _state.value.scanned else done,
                    docsIndexed = if (indexing) done else _state.value.docsIndexed,
                    statusText = text,
                )
            }

            override fun onFinished(statsJson: String?) {
                AppLogger.i(TAG, "onFinished stats=$statsJson")
                val o = runCatching { JSONObject(statsJson ?: "{}") }.getOrNull()
                val summary = ScanSummary(
                    files = o?.optLong("files") ?: 0,
                    added = o?.optLong("added") ?: 0,
                    updated = o?.optLong("updated") ?: 0,
                    removed = o?.optLong("removed") ?: 0,
                    durationMs = o?.optLong("duration_ms") ?: 0,
                    cancelled = o?.optBoolean("cancelled") ?: false,
                    firstBuild = o?.optBoolean("first_build") ?: false,
                    local = localScan,
                    diagnostics = o?.takeIf { it.has("walk_ms") }?.let {
                        ScanDiagnostics(
                            walkMs = it.optLong("walk_ms"), parseMs = it.optLong("parse_ms"),
                            finalizeMs = it.optLong("finalize_ms"), attempted = it.optLong("parse_attempted"),
                            failed = it.optLong("parse_failed"), skipped = it.optLong("parse_skipped"),
                            reused = it.optLong("parse_reused"), indexed = it.optLong("docs_indexed"),
                        )
                    },
                )
                localScan = false
                scanStartedAt = 0L
                watchdogJob?.cancel()
                watchdogJob = null
                _state.value = _state.value.copy(
                    phase = ScanPhase.IDLE,
                    lastSummary = summary.copy(seq = ++summarySeq),
                    statusText = when {
                        summary.cancelled -> "已取消，已索引 ${summary.files} 项"
                        summary.local -> "本地索引已同步"
                        summary.firstBuild -> "首次索引创建完成，共 ${summary.files} 项"
                        summary.changed ->
                            "索引更新完成：新增 ${summary.added}，更新 ${summary.updated}，移除 ${summary.removed}"
                        else -> "索引已是最新（${summary.files} 项）"
                    },
                )
            }

            override fun onError(phase: String?, message: String?) {
                AppLogger.e(TAG, "onError phase=$phase message=$message")
                _state.value = _state.value.copy(
                    statusText = "提醒: ${message ?: "未知错误"}"
                )
            }
    }

    init {
        // 后台线程构造引擎：newEngine 内部会同步恢复磁盘索引快照，
        // 大索引（十万级条目）时避免阻塞主线程。就绪后置 ready=true，
        // ViewModel 监听该状态翻转并触发首次自动增量扫描。
        Thread {
            val t0 = System.currentTimeMillis()
            val h = acquireEngine(appContext)
            engine = h
            AppLogger.i(TAG, "engine acquired handle=$h took=${System.currentTimeMillis() - t0}ms")
            if (h != 0L) {
                runCatching { RustEngine.setListener(h, listener) }
                    .onFailure { AppLogger.e(TAG, "setListener failed", it) }
                // 旧版 Office（.doc/.xls/.ppt/.wps）宿主侧解析兜底；
                // 失败不影响引擎本身（解析器内部自捕获异常返回空串）
                runCatching { RustEngine.setExternalParser(h, LegacyOfficeParser()) }
                    .onFailure { AppLogger.e(TAG, "注册旧版 Office 解析器失败", it) }
            }
            _state.value = _state.value.copy(
                ready = h != 0L,
                initError = if (h == 0L) {
                    "搜索引擎初始化失败，请尝试重新安装应用；若持续出现请提交反馈"
                } else null,
                statusText = if (h == 0L) "引擎不可用" else "就绪",
            )
        }.start()
    }

    val hasEngine: Boolean
        get() = engine != 0L

    /**
     * 启动索引更新。
     * @param incremental true=增量（只处理变动，进入应用自动触发）；
     *                    false=全量重建（设置页"重建索引"）。
     */
    fun startScan(
        roots: Array<String>, incremental: Boolean, keepSaf: Boolean = false, includeAndroidData: Boolean = false,
        excludedDirs: List<String> = emptyList(), changes: List<String>? = null,
        local: Boolean = false,
    ): Boolean {
        val eng = engine
        if (eng == 0L) return false
        if (_state.value.phase != ScanPhase.IDLE) {
            AppLogger.w(TAG, "startScan ignored: phase=${_state.value.phase}")
            return false
        }
        AppLogger.i(
            TAG,
            "startScan mode=${if (incremental) "incremental" else "full"} roots=${roots.contentToString()}"
        )
        val opt = JSONObject().apply {
            put("roots", JSONArray(roots.toList()))
            put("mode", if (incremental) "incremental" else "full")
            put("worker_limit", ScanBudget.current(appContext))
            put("keep_saf", keepSaf)
            put("include_android_data", includeAndroidData)
            put("exclude_dirs", JSONArray(excludedDirs))
            if (changes != null) put("changes", JSONArray(changes))
        }
        localScan = local
        val first = changes == null && incremental && isIndexEmpty()
        _state.value = _state.value.copy(
            phase = if (first) ScanPhase.FIRST_BUILD else ScanPhase.UPDATING,
            scanned = 0,
            docsIndexed = 0,
            statusText = if (first) "正在建立本地索引…" else "更新索引中…",
        )
        val started = runCatching { RustEngine.startScan(eng, opt.toString()) }
            .onFailure {
                AppLogger.e(TAG, "startScan failed", it)
                localScan = false
                _state.value = _state.value.copy(
                    phase = ScanPhase.IDLE,
                    statusText = "扫描启动失败: ${it.message}",
                )
            }.isSuccess
        if (started && _state.value.phase != ScanPhase.IDLE) {
            scanStartedAt = System.currentTimeMillis()
            startScanWatchdog(first)
        }
        return started
    }

    /**
     * 扫描看门狗（alpha21）：兑底覆盖「扫描线程异常死亡/完成回调丢失」
     * 导致的遮罩永久卡死。每 4s 核对 Rust 侧真实扫描标志：引擎已空闲
     * 而 phase 未复位（OnFinished 丢失）→ 强制恢复 UI；连续两个周期
     * 确认避免与正常收尾的毫秒级窗口竞态。另设 30 分钟硬超时：
     * 引擎仍报扫描中但远超合理时长（遍历/解析挂死）→ 主动取消并恢复。
     */
    private fun startScanWatchdog(firstBuild: Boolean) {
        watchdogJob?.cancel()
        watchdogJob = watchdogScope.launch {
            var idleSeen = false
            while (isActive) {
                delay(4000)
                val h = engine
                if (h == 0L) continue
                val phase = _state.value.phase
                if (phase != ScanPhase.FIRST_BUILD && phase != ScanPhase.UPDATING) break
                val scanning = runCatching { RustEngine.isScanning(h) }.getOrNull()
                if (scanning == false) {
                    if (idleSeen) {
                        // alpha22 关键：恢复时必须补发 lastSummary ——
                        // UI 横条只在 lastSummary 变化时收起，只复位 phase
                        // 会让「更新索引中」横幅永久残留（alpha21 真机反馈的
                        // 「一直显示正在索引中」根因）。
                        // alpha23：seq 必须与 onFinished 同源递增 —— 漏设
                        // 会让两次恢复摘要字段相同（seq 均为 0）时 equals
                        // 判等，UI 去重逻辑误跳第二次恢复提示。
                        val stats = runCatching {
                            JSONObject(RustEngine.stats(h))
                        }.getOrNull()
                        val indexed = stats?.optLong("indexed", 0) ?: 0L
                        val cbErr = stats?.optLong("host_cb_errors", 0) ?: 0L
                        AppLogger.w(
                            TAG,
                            "watchdog: engine idle but phase stuck -> force recover (indexed=$indexed hostCbErr=$cbErr)"
                        )
                        if (cbErr > 0L) {
                            // 回调链路异常：典型为 release 构建混淆了
                            // ProgressListener（proguard keep 缺失），
                            // Rust 侧 call_method 找不到方法静默失败。
                            AppLogger.e(
                                TAG,
                                "watchdog: host callback failures=$cbErr —— 引擎完成事件从未到达宿主，请检查混淆 keep 规则（com.masgzy.anything.rust）"
                            )
                        }
                        _state.value = _state.value.copy(
                            phase = ScanPhase.IDLE,
                            lastSummary = ScanSummary(
                                files = indexed,
                                added = 0, updated = 0, removed = 0,
                                durationMs = if (scanStartedAt > 0)
                                    System.currentTimeMillis() - scanStartedAt else 0,
                                cancelled = false,
                                firstBuild = false,
                                seq = ++summarySeq,
                                recovered = true,
                            ),
                            statusText = "索引流程异常中断，已自动恢复；如索引不完整请在设置页重建",
                        )
                        scanStartedAt = 0L
                        watchdogJob = null
                        break
                    }
                    idleSeen = true
                    continue
                }
                idleSeen = false
                // 硬超时：远超首轮建索引的合理上限（30 分钟）仍报扫描中，
                // 判定为底层挂死 —— 请求取消并恢复 UI，避免永久遮罩。
                val startedAt = scanStartedAt
                if (scanning == true && startedAt > 0 &&
                    System.currentTimeMillis() - startedAt > 30 * 60_000L
                ) {
                    AppLogger.e(TAG, "watchdog: scan exceeded 30min -> cancel and recover")
                    runCatching { RustEngine.cancelScan(h) }
                    _state.value = _state.value.copy(
                        phase = ScanPhase.IDLE,
                        lastSummary = ScanSummary(
                            files = runCatching {
                                JSONObject(RustEngine.stats(h)).optLong("indexed", 0)
                            }.getOrDefault(0L),
                            added = 0, updated = 0, removed = 0,
                            durationMs = System.currentTimeMillis() - startedAt,
                            cancelled = true,
                            firstBuild = false,
                            seq = ++summarySeq,
                            recovered = true,
                        ),
                        statusText = "索引耗时异常已中止（${if (firstBuild) "首次建索引" else "增量更新"}），请重试或反馈日志",
                    )
                    scanStartedAt = 0L
                    watchdogJob = null
                    break
                }
            }
        }
    }

    private fun isIndexEmpty(): Boolean = runCatching {
        // 必须读 indexed（索引内现存条目数，含快照恢复，与引擎 first_build 同口径）；
        // files 是"本轮遍历计数器"，冷启动尚未扫描时恒为 0，
        // 误读会导致每次进入应用都误判首次使用并弹出建索引遮罩。
        val h = engine
        if (h == 0L) return true
        JSONObject(RustEngine.stats(h)).optLong("indexed", 1) == 0L
    }.getOrDefault(false)

    fun cancelScan() {
        val eng = engine
        if (eng == 0L) return
        runCatching { RustEngine.cancelScan(eng) }
        _state.value = _state.value.copy(statusText = "已请求取消…")
    }

    /** 直写状态栏文案（特权通道枚举等引擎外流程的进度提示）。 */
    fun setStatusText(text: String) {
        _state.update { it.copy(statusText = text) }
    }

    internal fun beginSafScan() {
        _state.update { it.copy(phase = ScanPhase.SAF, scanned = 0L, docsIndexed = 0L, statusText = "正在读取授权目录…") }
    }

    internal fun reportSafProgress(count: Int) {
        _state.update { it.copy(scanned = count.toLong(), statusText = "正在同步授权目录…") }
    }

    internal fun endSafScan() {
        _state.update {
            if (it.phase == ScanPhase.SAF || it.phase == ScanPhase.SAF_COMMIT) it.copy(phase = ScanPhase.IDLE) else it
        }
    }

    // ---- 扩展索引（Shizuku/Stellar 特权通道收录的 Android/data 等） ----

    /**
     * 用宿主枚举的完整清单替换扩展索引；引擎扫描中时返回 false（
     * 调用方应等 onFinished 后重试）。
     */
    fun replaceExternalEntries(root: String, dirs: List<String>, files: List<String>): Boolean {
        val eng = engine
        if (eng == 0L) return false
        val json = JSONObject().apply {
            put("root", root)
            put("dirs", JSONArray(dirs))
            put("files", JSONArray(files))
        }.toString()
        return runCatching { RustEngine.replaceExternalEntries(eng, json) }
            .onFailure { android.util.Log.w("AnythingEngine", "扩展索引更新失败", it) }
            .isSuccess
    }

    /** 扩展条目总数（文件+目录），供设置页展示。 */
    fun externalCount(): Int = runCatching {
        val h = engine
        if (h == 0L) return 0
        JSONObject(RustEngine.stats(h)).optInt("external", 0)
    }.getOrDefault(0)

    /** 引擎统计快照（目录页索引状态卡展示用）；引擎不可用返回 null。 */
    fun indexStats(): IndexStats? {
        val h = engine
        if (h == 0L) return null
        return runCatching {
            val o = JSONObject(RustEngine.stats(h))
            IndexStats(
                indexed = o.optLong("indexed", 0),
                docsFound = o.optLong("docs_found", 0),
                docsIndexed = o.optLong("docs_indexed", 0),
                external = o.optLong("external", 0),
                finishedAt = o.optString("finished_at", ""),
            )
        }.getOrNull()
    }

    // 正文和名称/目录分别限流；取消标志不经这两个调度器，已排队的旧请求不会进 JNI。
    private val contentSearch = Dispatchers.Default.limitedParallelism(1)
    private val nameSearch = Dispatchers.Default.limitedParallelism(1)
    @Volatile private var cancellableSearchAvailable = true

    /** 只返回本次请求的数据，不与任意线程回调的扫描进度共写同一份 UI 状态。 */
    internal suspend fun searchPage(criteria: SearchCriteria, offset: Long): SearchPage? {
        if (!state.first { it.ready || it.initError != null }.ready) return null
        val eng = engine
        val dispatcher = if (criteria.tab == SearchTab.CONTENT) contentSearch else nameSearch
        return withSearchCancellation(dispatcher) { cancelled ->
            runCatching {
                val request = JSONObject().apply {
                    put("query", criteria.query)
                    put("tab", criteria.tab.wireName)
                    put("sort", criteria.sort.key.name)
                    put("descending", criteria.sort.direction == SortDirection.DESCENDING)
                    put("extensions", JSONArray(criteria.extensions))
                    put("offset", offset)
                    put("limit", SEARCH_PAGE_SIZE)
                }
                val payload = request.toString()
                val json = if (cancellableSearchAvailable) {
                    try {
                        RustEngine.searchPageCancellable(eng, payload, cancelled)
                    } catch (_: UnsatisfiedLinkError) {
                        // 同 ABI 的旧库仍可搜索；JNI 本身不可停，但不发布取消后的结果。
                        cancellableSearchAvailable = false
                        if (cancelled.get()) null else RustEngine.searchPage(eng, payload)
                    }
                } else if (cancelled.get()) null else RustEngine.searchPage(eng, payload)
                if (json == null || cancelled.get()) throw CancellationException("search page cancelled")
                val obj = JSONObject(json)
                val hits = obj.getJSONArray("hits")
                SearchPage(
                    hits = List(hits.length()) { i ->
                        val hit = hits.getJSONObject(i)
                        UiHit(
                            path = hit.getString("path"),
                            name = hit.getString("name"),
                            size = hit.optLong("size"),
                            mtime = hit.optLong("mtime"),
                            matched = hit.optString("matched", "name"),
                            kind = hit.optString("kind", "file"),
                            snippet = hit.optString("snippet"),
                        )
                    },
                    total = obj.getLong("total"),
                    totalExact = obj.getBoolean("total_exact"),
                    hasMore = obj.getBoolean("has_more"),
                    elapsedMs = obj.getLong("elapsed_ms"),
                )
            }.onFailure {
                if (it is CancellationException) throw it
                AppLogger.e(TAG, "searchPage failed: ${criteria.tab} offset=$offset", it)
            }
                .getOrNull()
        }
    }

    /** 删除文件后同步移出索引；返回成功删除的个数。 */
    fun removePaths(paths: List<String>): Int {
        val eng = engine
        if (eng == 0L) return 0
        if (paths.isEmpty()) return 0
        val json = JSONArray(paths).toString()
        val resp = runCatching { RustEngine.removePaths(eng, json) }.getOrNull() ?: return 0
        return runCatching { JSONObject(resp).optInt("removed", 0) }.getOrDefault(0)
    }

    /** 只传递清单描述；完整正文由引擎从私有暂存文件分批读取。 */
    suspend fun ingest(entriesJSON: String): Boolean {
        val eng = engine
        if (eng == 0L) return false
        val previous = state.value.lastSummary?.seq
        _state.update { it.copy(phase = ScanPhase.SAF_COMMIT, statusText = "正在保存目录索引…") }
        currentCoroutineContext().ensureActive()
        // 提交开始后不能中途取消：JNI 同步写入，但完成通知在另一线程，收尾前必须持有写锁。
        return withContext(NonCancellable) {
            if (runCatching { RustEngine.ingest(eng, entriesJSON) }.isFailure) return@withContext false
            kotlinx.coroutines.withTimeoutOrNull(8_000) {
                state.first { it.lastSummary?.seq != previous }.lastSummary?.cancelled == false
            } ?: false
        }
    }

    internal fun canReuseSaf(path: String, name: String, size: Long, mtime: Long): Boolean =
        runCatching { RustEngine.canReuseSaf(engine, path, name, size, mtime) }.getOrDefault(false)

    /** SAF 全文抽取：读字节后转调引擎 extractDoc（落临时文件复用同一套解析分发）。 */
    fun extractDoc(name: String, data: ByteArray): String? {
        val eng = engine
        if (eng == 0L) return null
        return runCatching { RustEngine.extractDoc(eng, name, data) }.getOrNull()
    }

    /**
     * 用系统查看器打开命中的文件。
     * Android/data 等特权路径对应用进程不可读：先经 Shizuku/Stellar
     * 导出为缓存副本再打开（未授权或导出失败返回 false 由 UI 提示）。
     */
    suspend fun openFile(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // SAF 命中：条目路径是 content URI，直接交系统查看器（授权已随树持久化）
            if (path.startsWith("content:")) {
                val uri = Uri.parse(path)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, appContext.contentResolver.getType(uri) ?: "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
                return@runCatching true
            }
            var file = File(path)
            if (!file.exists()) {
                if (!isPrivilegedPath(path)) return@runCatching false
                file = exportPrivileged(path) ?: return@runCatching false
            }
            val uri = fileUri(file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeOf(path))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** 分享文件（详情页"发送"）；特权路径先导出缓存副本。 */
    suspend fun shareFile(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // SAF 命中：content URI 直接作为分享流
            if (path.startsWith("content:")) {
                val uri = Uri.parse(path)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = appContext.contentResolver.getType(uri) ?: "*/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(Intent.createChooser(intent, "发送").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                return@runCatching true
            }
            var file = File(path)
            if (!file.exists()) {
                if (!isPrivilegedPath(path)) return@runCatching false
                file = exportPrivileged(path) ?: return@runCatching false
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeOf(path)
                putExtra(Intent.EXTRA_STREAM, fileUri(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(Intent.createChooser(intent, "发送").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        }.getOrDefault(false)
    }

    /** 特权路径：Android 11+ 对应用隔离的目录（数据目录/OBB）。 */
    private fun isPrivilegedPath(path: String): Boolean {
        if (StoragePermissions.usesLegacyAndroidDataAccess()) return false
        val base = Environment.getExternalStorageDirectory()?.absolutePath ?: return false
        return path.startsWith("$base/Android/data/") || path.startsWith("$base/Android/obb/")
    }

    /** Shizuku 特权导出缓存占用：（文件数, 总字节）。 */
    fun privilegedCacheStats(): Pair<Int, Long> {
        val dir = File(appContext.cacheDir, "shizuku_export")
        if (!dir.isDirectory) return 0 to 0L
        var count = 0
        var bytes = 0L
        dir.walkBottomUp().filter { it.isFile }.forEach {
            count++
            bytes += it.length()
        }
        return count to bytes
    }

    /** 清空特权导出缓存；返回是否成功（目录不存在视为成功）。 */
    fun clearPrivilegedCache(): Boolean = runCatching {
        File(appContext.cacheDir, "shizuku_export").deleteRecursively()
    }.getOrDefault(false)

    /** 经 Shizuku/Stellar 把特权路径导出为缓存副本；失败返回 null。 */
    private suspend fun exportPrivileged(path: String): File? {
        if (!ShizukuAccess.ready) return null
        val dir = File(appContext.cacheDir, "shizuku_export/${path.hashCode()}")
        return ShizukuAccess.exportFile(path, File(dir, File(path).name))
    }

    private fun fileUri(file: File) = FileProvider.getUriForFile(
        appContext, "${appContext.packageName}.fileprovider", file
    )

    private fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "xls" -> "application/vnd.ms-excel"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "ppt" -> "application/vnd.ms-powerpoint"
        "txt" -> "text/plain"
        else -> "*/*"
    }
}
