package com.masgzy.anything

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.AndroidDataFiles
import com.masgzy.anything.data.AutoScanGate
import com.masgzy.anything.data.EngineRepository
import com.masgzy.anything.data.ExcludedDirs
import com.masgzy.anything.data.LocalFileWatcher
import com.masgzy.anything.data.WatchScope
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.IndexScope
import com.masgzy.anything.data.IndexStats
import com.masgzy.anything.data.ScanPhase
import com.masgzy.anything.data.ScanPlan
import com.masgzy.anything.data.ScanQueue
import com.masgzy.anything.data.ScanRequest
import com.masgzy.anything.data.ScanSummary
import com.masgzy.anything.data.SafDirs
import com.masgzy.anything.data.SafStage
import com.masgzy.anything.data.SearchPageState
import com.masgzy.anything.data.SearchPager
import com.masgzy.anything.data.SettingsRepository
import com.masgzy.anything.data.ShizukuAccess
import com.masgzy.anything.data.ThemeMode
import com.masgzy.anything.data.UpdateRepository
import com.masgzy.anything.log.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.io.File

/**
 * 应用级状态持有者：设置、搜索、索引更新、多选与删除。
 *
 * 鲁棒性：
 *  - 搜索输入经 150ms 防抖后再触达引擎，避免高频 JNI 调用；
 *  - 同范围自动扫描按上次耗时冷却，手动刷新不受限制，
 *    且引擎就绪翻转时立即补发一次（覆盖"就绪晚于首个 ON_RESUME"的窗口）；
 *  - 所有引擎调用由 EngineRepository 内部兜底，异常不外泄。
 *
 * 扫描速度（v0.3）：索引随快照磁盘持久化，进入应用时恢复即搜，
 * 自动增量扫描只处理变动文件，通常一闪而过。
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {

    val repo = EngineRepository(application)
    private val settingsRepo = SettingsRepository.get(application)

    private val _settings = MutableStateFlow(settingsRepo.load())
    val settings: MutableStateFlow<AppSettings> = _settings

    internal val searchPages = SearchPager(viewModelScope, repo::searchPage)

    /** Shizuku/Stellar 特权通道状态（设置页展示与授权入口）。 */
    val shizukuState: StateFlow<ShizukuAccess.State> = ShizukuAccess.state
    val usesLegacyAndroidDataAccess = StoragePermissions.usesLegacyAndroidDataAccess()

    /** 扩展条目数（Android/data 已收录条目，设置页展示）。 */
    private val _externalCount = MutableStateFlow(0)
    val externalCount: StateFlow<Int> = _externalCount

    /** Shizuku 特权导出缓存占用字节；-1 表示尚未统计（设置页展示）。 */
    private val _privCacheBytes = MutableStateFlow(-1L)
    val privCacheBytes: StateFlow<Long> = _privCacheBytes

    /** 引擎统计快照（目录页索引状态卡展示）。 */
    private val _indexStats = MutableStateFlow<IndexStats?>(null)
    val indexStats: StateFlow<IndexStats?> = _indexStats

    /** 应用更新检查状态（设置页「版本」项 + 更新弹窗消费）。 */
    sealed interface UpdateState {
        data object Idle : UpdateState
        data object Checking : UpdateState
        data class Available(val release: UpdateRepository.ReleaseInfo) : UpdateState
        data object UpToDate : UpdateState
        data class Failed(val message: String) : UpdateState
    }

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState

    /** 自动检查被用户关过弹窗后，本次会话不再自动弹（ImageToolbox cancelledUpdate 同语义）。 */
    private var autoCheckSuppressed = false

    /** 启动自动检查只触发一次。 */
    private var autoCheckStarted = false
    private var updateCheckJob: Job? = null
    private var updateCheckGeneration = 0L

    private val autoScanGate = AutoScanGate()
    private val scanQueue = ScanQueue()
    private var scanJob: Job? = null
    private var foreground = false
    private val missedChanges = java.util.concurrent.atomic.AtomicBoolean()
    private val watchPlan = MutableStateFlow<ScanPlan?>(null)
    private var watcher: LocalFileWatcher? = null

    // 物理扫描、SAF 同步与删除互斥。Android/data 枚举在锁外执行，提交前检查代次。
    private val indexWrites = Mutex()
    private var externalJob: Job? = null
    private val externalRevision = java.util.concurrent.atomic.AtomicLong()

    init {
        if (!usesLegacyAndroidDataAccess) ShizukuAccess.init(application)
        // 日志等级：设置加载后立即生效（后续变更在 updateSettings 内同步）
        AppLogger.level = _settings.value.logLevel
        AppLogger.i(TAG, "app start, logLevel=${AppLogger.levelName(AppLogger.level)}")
        viewModelScope.launch {
            watchPlan.collectLatest { plan ->
                if (plan == null) return@collectLatest
                val current = LocalFileWatcher(WatchScope(plan, usesLegacyAndroidDataAccess))
                watcher = current
                try {
                    withContext(Dispatchers.IO) {
                        current.run(repo::watchDirectories) { changes ->
                            indexWrites.withLock {
                                if (watchPlan.value == plan && resolvePlan(_settings.value) == plan) {
                                    updateLocal(plan, changes)
                                }
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.e(TAG, "前台监听不可用，保留常规更新", e)
                } finally {
                    watcher = null
                }
            }
        }
        // 引擎从后台线程就绪时，主动补一次自动扫描：
        // 冷启动时首个 ON_RESUME 往往早于引擎就绪，若不补发，
        // 本次进入应用的自动索引更新会被跳过。
        // 扫描收尾后联动刷新扩展索引（Android/data 只在常规扫描后追加）。
        viewModelScope.launch {
            var wasReady = false
            var lastSummarySeen: ScanSummary? = null
            repo.state.collect { st ->
                if (st.ready && !wasReady) {
                    AppLogger.i(TAG, "engine ready -> auto scan")
                    autoScanIfNeed()
                    if (_settings.value.excludedDirs.isNotEmpty() && watchPlan.value == null) {
                        applyExclusions(emptyList())
                    }
                    refreshExternalCount()
                    refreshIndexStats()
                    if (usesLegacyAndroidDataAccess || !_settings.value.scanAndroidData || !_settings.value.autoScanOnEnter) {
                        refreshAndroidData()
                    }
                }
                if (st.lastSummary != null && st.lastSummary !== lastSummarySeen) {
                    lastSummarySeen = st.lastSummary
                    searchPages.refresh(local = st.lastSummary.local)
                    if (!st.lastSummary.local) {
                        watcher?.refreshDirectories()
                        if (!usesLegacyAndroidDataAccess && (!st.lastSummary.cancelled || !_settings.value.scanAndroidData)) {
                            refreshAndroidData()
                        }
                    }
                    refreshIndexStats()
                }
                wasReady = st.ready
            }
        }
        // Shizuku/Stellar 授权成功（含运行中授权弹窗返回）后立即刷新
        if (!usesLegacyAndroidDataAccess) viewModelScope.launch {
            var wasGranted = false
            ShizukuAccess.state.collect { s ->
                val granted = s.status == ShizukuAccess.Status.GRANTED
                if (granted && !wasGranted) refreshAndroidData()
                wasGranted = granted
            }
        }
    }

    // ---- 设置 ----

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val previous = _settings.value
        val next = transform(previous)
        _settings.value = next
        if (AppLogger.level != next.logLevel) {
            AppLogger.level = next.logLevel
            AppLogger.i("AnythingVM", "log level changed to ${AppLogger.levelName(next.logLevel)}")
        }
        settingsRepo.run {
            setThemeMode(next.themeMode)
            setDesignStyle(next.designStyle)
            setDynamicColor(next.dynamicColor)
            setRoleColors(next.roleColors)
            setPaletteStyle(next.paletteStyle)
            setThemeContrast(next.themeContrast)
            setInvertColors(next.invertColors)
            setAmoled(next.amoled)
            setAutoScanOnEnter(next.autoScanOnEnter)
            setScanAndroidData(next.scanAndroidData)
            setFilterLabelSeconds(next.filterLabelSeconds)
            setSearchSort(next.searchSort)
            setShowPaginator(next.showPaginator)
            setLiquidGlass(next.liquidGlass)
            setDisableAgsl(next.disableAgsl)
            setIndexScope(next.indexScope)
            setSearchDirs(next.searchDirs)
            setExcludedDirs(next.excludedDirs)
            setLogLevel(next.logLevel)
            setAutoCheckUpdates(next.autoCheckUpdates)
            setUpdateChannel(next.updateChannel)
        }
        if (previous.updateChannel != next.updateChannel) {
            // 即使 A→B→A，也不能让旧 A 请求覆盖新选择后的状态。
            updateCheckGeneration++
            updateCheckJob?.cancel()
            updateCheckJob = null
            _updateState.value = UpdateState.Idle
        }
        if (previous.autoScanOnEnter != next.autoScanOnEnter || previous.searchDirs != next.searchDirs ||
            previous.indexScope != next.indexScope || previous.excludedDirs != next.excludedDirs) {
            configureWatcher()
            if (!previous.autoScanOnEnter && next.autoScanOnEnter) autoScanIfNeed()
        }
    }

    fun setExcludedDirs(paths: List<String>) {
        val next = ExcludedDirs.sanitize(paths)
        val previous = _settings.value.excludedDirs
        if (next == previous) return
        updateSettings { it.copy(excludedDirs = next) }
        applyExclusions(previous)
    }

    /** 用户保存时不依赖自动开关；即使权限已撤回，也能仅清理排除树的旧索引。 */
    private fun applyExclusions(previous: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.state.first { it.ready || it.initError != null }
            if (!repo.state.value.ready) return@launch
            indexWrites.withLock {
                val plan = resolvePlan(_settings.value)
                val roots = StoragePermissions.scanRoots()
                for (paths in plan.excludedDirs.chunked(128)) {
                    // changes 全在 exclude_dirs 内时 Rust 仅清索引，不访问磁盘。
                    updateLocal(plan.copy(roots = roots), paths)
                }
                for (paths in plan.restoredPaths(previous).chunked(128)) {
                    if (plan != resolvePlan(_settings.value)) break
                    updateLocal(plan, paths)
                }
            }
            withContext(Dispatchers.Main) { watcher?.refreshDirectories() }
        }
    }

    fun markWelcomeSeen() {
        settingsRepo.setWelcomeSeen(true)
        _settings.value = _settings.value.copy(welcomeSeen = true)
    }

    /** 悬浮导航栏（默认开）。 */
    fun setShowPaginator(v: Boolean) = updateSettings { s -> s.copy(showPaginator = v) }

    /** 设计风格：Material Design 3 / Miuix / Mochi。 */
    fun setDesignStyle(v: DesignStyle) = updateSettings { s -> s.copy(designStyle = v) }

    /** 液态玻璃仅用于悬浮底栏。 */
    fun setLiquidGlass(v: Boolean) = updateSettings { s -> s.copy(liquidGlass = v) }

    fun setDisableAgsl(v: Boolean) = updateSettings { it.copy(disableAgsl = v) }

    /** 索引/搜索范围：全盘+目录 / 仅目录 / 仅全盘（alpha26 三模式）。 */
    fun setIndexScope(v: IndexScope) = updateSettings { s -> s.copy(indexScope = v) }

    // ---- 索引更新 ----

    fun setForeground(visible: Boolean) {
        foreground = visible
        if (!visible && watcher?.hasPending() == true) missedChanges.set(true)
        if (visible) autoScanIfNeed() else watchPlan.value = null
    }

    private fun resolvePlan(s: AppSettings): ScanPlan {
        val context = getApplication<Application>()
        val roots = if (StoragePermissions.hasStorageAccess(context)) StoragePermissions.scanRoots() else emptyList()
        return ScanPlan.resolve(s.indexScope, s.searchDirs, roots) { SafDirs.treeToPath(context, it) }
            .copy(excludedDirs = s.excludedDirs)
    }

    private fun configureWatcher() {
        val s = _settings.value
        watchPlan.value = if (foreground && s.autoScanOnEnter && repo.state.value.ready) {
            resolvePlan(s).takeIf { it.roots.isNotEmpty() }
        } else null
    }

    /** 已持有 indexWrites。取消监听立即释放观察器，但已提交的异步扫描要等回调后才可让出写锁。 */
    private suspend fun updateLocal(plan: ScanPlan, changes: List<String>?) {
        if (!repo.startScan(
                plan.roots.toTypedArray(), incremental = true, keepSaf = true,
                includeAndroidData = usesLegacyAndroidDataAccess, excludedDirs = plan.excludedDirs,
                changes = changes, local = true,
            )) return
        withContext(NonCancellable) { repo.state.first { it.phase == ScanPhase.IDLE } }
    }

    /** 引擎就绪和 ON_RESUME 可能同时触发；共用同一个任务及冷却窗口。 */
    fun autoScanIfNeed() {
        configureWatcher()
        if (watchPlan.value != null) {
            enqueueScan(ScanRequest.AUTO)
        }
    }

    fun startScan(incremental: Boolean) = enqueueScan(if (incremental) ScanRequest.UPDATE else ScanRequest.REBUILD)

    private fun enqueueScan(request: ScanRequest) {
        if (repo.state.value.ready && scanQueue.offer(request)) launchScan(request)
    }

    private fun launchScan(request: ScanRequest, justScanned: ScanPlan? = null) {
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var completedAuto: ScanPlan? = null
            try {
                completedAuto = runScan(request, justScanned)
            } finally {
                scanJob = null
                val next = scanQueue.finish()
                if (next != null && viewModelScope.isActive) launchScan(next, completedAuto)
            }
        }
        scanJob = job
        job.start()
    }

    private suspend fun runScan(request: ScanRequest, justScanned: ScanPlan?): ScanPlan? {
        val automatic = request == ScanRequest.AUTO
        val incremental = request != ScanRequest.REBUILD
        val context = getApplication<Application>()
        var completedAuto: ScanPlan? = null
        withContext(Dispatchers.IO) {
            indexWrites.lock()
            try {
                if (!repo.state.value.ready || repo.state.value.phase != ScanPhase.IDLE) return@withContext
                val s = _settings.value
                if (automatic && !s.autoScanOnEnter) return@withContext
                val plan = resolvePlan(s)
                if (automatic && watchPlan.value != plan) return@withContext
                if (automatic && !missedChanges.getAndSet(false) && !autoScanGate.shouldRun(plan, SystemClock.elapsedRealtime())) return@withContext
                if (plan.roots.isEmpty() && plan.saf.isEmpty()) {
                    scanNotice(if (s.indexScope == IndexScope.DIRS_ONLY) "请先添加搜索目录" else "请先在搜索页授予文件访问权限")
                    return@withContext
                }
                if (plan.scanPhysical(request, justScanned)) {
                    autoScanGate.started()
                    val started = repo.startScan(
                        plan.roots.toTypedArray(), incremental, keepSaf = plan.saf.isNotEmpty(),
                        includeAndroidData = usesLegacyAndroidDataAccess, excludedDirs = plan.excludedDirs,
                    )
                    if (!started) return@withContext
                    val summary = repo.state.first { it.phase == ScanPhase.IDLE }.lastSummary ?: return@withContext
                    if (summary.cancelled || summary.recovered) return@withContext
                    autoScanGate.completed(plan, SystemClock.elapsedRealtime(), summary.durationMs)
                    if (automatic) completedAuto = plan
                }
                if (!plan.refreshSaf(automatic)) return@withContext
                repo.beginSafScan()
                SafStage.useFile(File(context.filesDir, "engine_index")) { file ->
                    val feed = SafDirs.collectEntries(
                        context, plan.saf, file, repo::extractDoc,
                        canReuse = if (incremental) repo::canReuseSaf else null,
                        merge = plan.mergeSaf, onProgress = repo::reportSafProgress,
                    )
                    if (s.searchDirs != _settings.value.searchDirs || s.indexScope != _settings.value.indexScope) {
                        scanNotice("目录范围已变化，请重新同步")
                    } else if (!repo.ingest(feed.json)) {
                        scanNotice("目录索引写入失败，请稍后重试")
                    } else if (feed.failed.isNotEmpty()) {
                        scanNotice("${feed.failed.size} 个目录保留旧索引，其他目录已更新。${feed.failed.first()}")
                    } else if (feed.unreadable > 0) {
                        scanNotice("${feed.unreadable} 篇文档读取失败或大小已变化，仅收录文件名")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                repo.setStatusText("已取消目录同步")
                throw e
            } catch (e: java.io.IOException) {
                scanNotice("无法暂存目录索引，请检查剩余存储空间")
            } catch (e: SafDirs.SyncFailure) {
                scanNotice(e.message ?: "目录同步失败")
            } catch (e: Exception) {
                AppLogger.e(TAG, "目录同步失败", e)
                if (!automatic) scanNotice("目录同步失败，请检查授权")
            } finally {
                repo.endSafScan()
                indexWrites.unlock()
            }
        }
        return completedAuto
    }

    private fun scanNotice(message: String) {
        repo.setStatusText(message)
        viewModelScope.launch { Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show() }
    }

    fun cancelScan() {
        scanQueue.cancelPending()
        when (repo.state.value.phase) {
            ScanPhase.SAF -> scanJob?.cancel()
            ScanPhase.SAF_COMMIT, ScanPhase.IDLE -> Unit
            else -> repo.cancelScan()
        }
    }

    // ---- 目录页（SAF 文件夹选择器授权）----

    /** 添加已授权目录（UI 回调里已 takePersistableUriPermission）。 */
    fun addSearchDir(uriStr: String) {
        updateSettings { s -> s.copy(searchDirs = (s.searchDirs + uriStr).distinct()) }
        settingsRepo.setSearchDirs(_settings.value.searchDirs)
    }

    /** 移除目录并释放持久化授权。 */
    fun removeSearchDir(uriStr: String) {
        SafDirs.release(getApplication(), uriStr)
        updateSettings { s -> s.copy(searchDirs = s.searchDirs - uriStr) }
        settingsRepo.setSearchDirs(_settings.value.searchDirs)
    }

    /**
     * 目录页"同步索引"，按索引范围三模式分流（alpha26）：
     *  - 仅全盘：等同常规全量重建（快）；
     *  - 仅目录：全部可映射且已授所有文件访问 → 常规扫描；否则 SAF 遍历 +
     *    Ingest 注入（content:// 的唯一通路）；
     *  - 全盘+目录：先全盘重建，再对目录清单中不可物理映射的目录
     *    （DocumentsProvider 虚拟目录，全盘扫描覆盖不到）逐个 SAF 注入；
     *    可映射目录已被全盘覆盖，跳过以免重复遍历。
     */
    fun syncDirIndex() = startScan(incremental = false)

    // ---- Android/data 扩展扫描（Shizuku/Stellar 特权通道） ----

    fun refreshExternalCount() {
        // externalCount() 内部同步调 stats()（JNI + JSON 解析），放 IO 线程
        viewModelScope.launch(Dispatchers.IO) {
            _externalCount.value = repo.externalCount()
        }
    }

    /** 刷新索引统计快照（目录页状态卡）；进入目录页/扫描收尾时调用。 */
    fun refreshIndexStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _indexStats.value = repo.indexStats()
        }
    }

    /** 统计特权导出缓存占用（进入设置页时调用）。 */
    fun refreshPrivCacheStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _privCacheBytes.value = repo.privilegedCacheStats().second
        }
    }

    /** 清空特权导出缓存（打开 Android/data 文件时产生的临时副本）。 */
    fun clearPrivilegedCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = repo.clearPrivilegedCache()
            _privCacheBytes.value = if (ok) 0L else repo.privilegedCacheStats().second
            repo.setStatusText(if (ok) "已清理特权导出缓存" else "清理失败，稍后重试")
        }
    }

    /** 目录页「Android/data」条目开关（alpha26 自设置页迁入）：
     *  开启立即枚举；关闭清空扩展条目（随快照同步）。 */
    fun setAndroidDataEnabled(on: Boolean) {
        if (usesLegacyAndroidDataAccess) return
        updateSettings { s -> s.copy(scanAndroidData = on) }
        refreshAndroidData()
    }

    /** 发起 Shizuku/Stellar 授权（设置页授权按钮）。 */
    fun requestShizukuPermission() {
        ShizukuAccess.requestPermission()
        // 弹窗关闭后监听器会刷新状态；这里再主动刷一次兜底
        ShizukuAccess.refresh()
    }

    /** Shizuku/Stellar 不可用时引导用户去官网下载（浏览器打开，不违背离线承诺）。 */
    fun openShizukuDownload() {
        val context = getApplication<Application>()
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** 旧枚举即使晚于关闭、删除或新一轮刷新返回，也不能回填过期清单。 */
    fun refreshAndroidData() {
        externalJob?.cancel()
        val revision = externalRevision.incrementAndGet()
        if (!repo.hasEngine) return
        externalJob = viewModelScope.launch(Dispatchers.IO) {
            if (usesLegacyAndroidDataAccess || !_settings.value.scanAndroidData) {
                indexWrites.withLock {
                    repo.state.first { it.phase == ScanPhase.IDLE }
                    if (!isActive || revision != externalRevision.get() ||
                        (!usesLegacyAndroidDataAccess && _settings.value.scanAndroidData)) return@launch
                    if (repo.externalCount() > 0 && repo.replaceExternalEntries("", emptyList(), emptyList())) {
                        refreshSearch()
                    }
                    refreshExternalCount()
                }
                return@launch
            }
            if (ShizukuAccess.ready && repo.state.value.phase == ScanPhase.IDLE) {
                val base = Environment.getExternalStorageDirectory()?.absolutePath
                    ?: return@launch
                val root = "$base/Android/data"
                AppLogger.i(TAG, "refreshAndroidData: enumerating via shizuku root=$root")
                repo.setStatusText("正在通过 Shizuku 读取 Android/data…")
                val dirs = ShizukuAccess.listTree(root, "d")
                if (!isActive || revision != externalRevision.get()) return@launch
                val files = ShizukuAccess.listTree(root, "f")
                if (!isActive || revision != externalRevision.get()) return@launch
                if (dirs == null || files == null) {
                    AppLogger.w(TAG, "refreshAndroidData: listTree failed (shizuku not running/denied)")
                    repo.setStatusText("Android/data 读取失败：请确认 Shizuku/Stellar 正在运行且已授权")
                    return@launch
                }
                val ok = indexWrites.withLock {
                    if (!isActive || revision != externalRevision.get() || !_settings.value.scanAndroidData || !ShizukuAccess.ready) return@launch
                    repo.replaceExternalEntries(root, dirs, files)
                }
                AppLogger.i(
                    TAG,
                    "refreshAndroidData: replace ok=$ok dirs=${dirs.size} files=${files.size}"
                )
                if (ok) {
                    refreshSearch()
                    refreshExternalCount()
                    repo.setStatusText("已收录 Android/data ${dirs.size + files.size} 项")
                } else {
                    repo.setStatusText("扩展索引更新失败（引擎忙或不可用，稍后自动重试）")
                }
            }
        }
    }

    /** 在系统设置里打开本应用详情（兜底授权入口）。 */
    fun openAppDetails() {
        val context = getApplication<Application>()
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** IO 线程修改索引后，回主线程刷新届时正在查看的页，而非操作开始时的页。 */
    private fun refreshSearch() {
        viewModelScope.launch { searchPages.refresh() }
    }

    // ---- 结果操作 ----

    /** 打开文件；仅在需要特权时才经 Shizuku 导出缓存副本。 */
    fun openFile(path: String) {
        viewModelScope.launch { repo.openFile(path) }
    }

    /** 分享文件；特权路径同上。 */
    fun shareFile(path: String) {
        viewModelScope.launch { repo.shareFile(path) }
    }

    private fun deletionNotice(message: String) {
        viewModelScope.launch { Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show() }
    }

    /** 只处理当前页已确认的目标；特权文件不回退到普通删除，也不自动重放。 */
    internal fun deleteItems(from: SearchPageState?, paths: Collection<String>) {
        if (!searchPages.canDelete(from, paths)) return
        val hits = from?.page?.hits?.filter { it.path in paths } ?: return
        val hasAndroidData = hits.any { AndroidDataFiles.isUnderData(it.path) }
        val restricted = hasAndroidData && !usesLegacyAndroidDataAccess
        if (hits.any { !it.path.startsWith('/') }) return deletionNotice("暂不支持删除文件提供器中的项目")
        if (hasAndroidData && hits.any { it.isFolder }) {
            return deletionNotice("不支持删除 Android/data 目录，请只选择文件")
        }
        if (restricted && (!_settings.value.scanAndroidData || !ShizukuAccess.ready)) {
            return deletionNotice("请开启 Android/data 扫描并授权 Shizuku 或 Stellar")
        }
        viewModelScope.launch {
            if (!indexWrites.tryLock()) return@launch deletionNotice("索引更新或文件操作中，请稍后再试")
            try {
                if (repo.state.value.phase != ScanPhase.IDLE || !searchPages.canDelete(from, paths)) {
                    return@launch deletionNotice("索引或当前页已改变，请重新选择")
                }
                val removed = mutableSetOf<String>()
                var failed = 0
                val indexed = withContext(Dispatchers.IO) {
                    for (hit in hits) {
                        val p = hit.path
                        if (p in removed) continue
                        if (restricted && AndroidDataFiles.isUnderData(p)) {
                            if (_settings.value.scanAndroidData && ShizukuAccess.deleteDataFile(p)) {
                                removed.add(p)
                            } else failed++
                        } else if (!deleteLocal(File(p), hit.isFolder, removed)) failed++
                    }
                    if (removed.isEmpty()) 0 else repo.removePaths(removed.toList())
                }
                if (restricted && externalJob?.isActive == true) refreshAndroidData()
                if (removed.isNotEmpty()) {
                    searchPages.refresh()
                    refreshExternalCount()
                    refreshIndexStats()
                }
                deletionNotice(when {
                    failed > 0 -> "已删除 ${removed.size} 项，另有 $failed 项未确认成功，请检查权限或刷新索引"
                    indexed < hits.size -> "已删除 ${removed.size} 项，部分索引未同步，请刷新"
                    else -> "已删除 ${removed.size} 项"
                })
            } finally {
                indexWrites.unlock()
            }
        }
    }

    private fun deleteLocal(file: File, folder: Boolean, removed: MutableSet<String>): Boolean = runCatching {
        if (file.canonicalPath != file.path || folder != file.isDirectory) return false
        if (!folder) {
            if (!file.isFile || !file.delete()) return false
            removed.add(file.path)
            return true
        }
        var ok = true
        val entries = file.walkBottomUp().onEnter {
            val allowed = !AndroidDataFiles.isUnderData(it.path) && it.canonicalPath == it.path
            if (!allowed) ok = false
            allowed
        }.onFail { _, _ -> ok = false }
        for (item in entries) {
            if (AndroidDataFiles.isUnderData(item.path) || !item.delete()) ok = false
            else removed.add(item.path)
        }
        ok
    }.getOrDefault(false)

    /** 打开目录（系统文件管理器/文档 UI）。失败返回 false 由 UI 提示。 */
    fun openFolder(path: String): Boolean {
        val context = getApplication<Application>()
        return runCatching {
            // DocumentsUI 支持以 vnd.android.document/directory 类型打开目录
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(path), "vnd.android.document/directory")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrElse { false }
    }

    // ---- 检查更新（正常版 Releases / 体验版 Android CI）----

    /**
     * 启动自动检查：MainShell 首次挂载后调用，延迟几秒避开冷启动繁忙期；
     * 开关关闭或本会话已被抑制（用户关过弹窗）则不查。无更新/失败静默回 Idle。
     * offline 渠道（BuildConfig.UPDATE_CHECK=false）直接短路：
     * 该渠道同时已在 Manifest 层移除 INTERNET 权限。
     */
    fun maybeAutoCheckOnStartup() {
        if (!BuildConfig.UPDATE_CHECK) return
        if (autoCheckStarted) return
        autoCheckStarted = true
        if (!_settings.value.autoCheckUpdates) return
        viewModelScope.launch {
            delay(4_000)
            if (!autoCheckSuppressed && _settings.value.autoCheckUpdates) checkForUpdates(manual = false)
        }
    }

    /**
     * 检查更新（设置页「版本」项点击 = manual；自动 = silent）。
     * 手动检查结果全量反馈到 [updateState]（含失败提示）；
     * 自动检查仅在有新版本时置 Available，无更新/失败静默回 Idle 不打扰。
     * offline 渠道不发请求，也不宣称已是最新版。
     */
    fun checkForUpdates(manual: Boolean) {
        if (!BuildConfig.UPDATE_CHECK) {
            _updateState.value = UpdateState.Idle
            return
        }
        if (_updateState.value is UpdateState.Checking) return
        val channel = _settings.value.updateChannel
        val generation = ++updateCheckGeneration
        _updateState.value = UpdateState.Checking
        updateCheckJob = viewModelScope.launch {
            AppLogger.i(TAG, "update check, manual=$manual channel=$channel")
            val result = try {
                Result.success(UpdateRepository.findUpdate(channel))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (!isActive || generation != updateCheckGeneration || channel != _settings.value.updateChannel) return@launch
            val release = result.getOrNull()
            when {
                release != null -> {
                    // 有新版本：手动检查也应弹出（清除会话抑制）
                    autoCheckSuppressed = false
                    AppLogger.i(TAG, "update available, tag=${release.tagName}")
                    _updateState.value = UpdateState.Available(release)
                }
                result.isSuccess -> {
                    AppLogger.i(TAG, "no newer downloadable update")
                    _updateState.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
                }
                manual -> {
                    val msg = result.exceptionOrNull()?.message ?: "网络错误"
                    AppLogger.w(TAG, "update check failed: $msg")
                    _updateState.value = UpdateState.Failed(msg)
                }
                else -> {
                    AppLogger.d(TAG, "auto update check failed (silent): ${result.exceptionOrNull()?.message}")
                    _updateState.value = UpdateState.Idle
                }
            }
        }
    }

    /** 用户关闭更新弹窗：回 Idle 并抑制本次会话的自动弹窗（手动检查不受限）。 */
    fun dismissUpdate() {
        updateCheckGeneration++
        updateCheckJob?.cancel()
        updateCheckJob = null
        _updateState.value = UpdateState.Idle
        autoCheckSuppressed = true
    }

    companion object {
        private const val TAG = "AnythingVM"

        fun factory(application: Application): ViewModelProvider.Factory =
            ViewModelProvider.AndroidViewModelFactory.getInstance(application)
    }
}
