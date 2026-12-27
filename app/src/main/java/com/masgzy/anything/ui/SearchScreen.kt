package com.masgzy.anything.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.masgzy.anything.AppViewModel
import com.masgzy.anything.StoragePermissions
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.ScanPhase
import com.masgzy.anything.data.SearchSort
import com.masgzy.anything.data.UiHit
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.delay
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.list.rows


/** 搜索状态与交互共享；页面控件分别采用 Material 3、Miuix 与 Mochi。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: AppViewModel,
    onRequestAllFiles: () -> Unit,
    onOpenSyntaxHelp: () -> Unit,
) {
    val context = LocalContext.current
    val repoState by viewModel.repo.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(pageCount = { 3 })

    var query by remember { mutableStateOf("") }
    var hasAccess by remember { mutableStateOf(StoragePermissions.hasStorageAccess(context)) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var detailHit by remember { mutableStateOf<UiHit?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    // 各页签的类别筛选（与底部筛选圆钮双向同步）
    var nameFilter by remember { mutableStateOf(FileCategory.ALL) }
    var officeFilter by remember { mutableStateOf(FileCategory.ALL) }

    // “所有”负责展开类别，也可一次清除当前筛选。
    var filterExpanded by remember { mutableStateOf(false) }

    val inSelectMode = selected.isNotEmpty()

    // 授权返回（ON_RESUME）后刷新权限状态。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAccess = StoragePermissions.hasStorageAccess(context)
                viewModel.autoScanIfNeed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 索引状态横条：扫描中延迟 600ms 出现
    // （增量扫描无变动时一闪而过反而吵），完成后短暂显示再自动收起。
    var stripText by remember { mutableStateOf<String?>(null) }
    var shownSummary by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(repoState.lastSummary) {
        val s = repoState.lastSummary ?: return@LaunchedEffect
        // 避免从设置页返回等重组场景重复提示（seq 保证每轮扫描的摘要判等不同）
        if (s == shownSummary) return@LaunchedEffect
        shownSummary = s
        stripText = when {
            s.recovered && s.cancelled -> "索引耗时异常已中止"
            s.recovered -> "索引流程已自动恢复"
            s.cancelled -> "索引更新已取消"
            else -> "索引更新完成"
        }
        delay(2500)
        // 只收起"完成/恢复"类文案；若期间新一轮扫描已接管横条则不动它
        if (repoState.phase == ScanPhase.IDLE) stripText = null
    }
    LaunchedEffect(repoState.phase) {
        when (repoState.phase) {
            ScanPhase.UPDATING -> {
                delay(600)
                if (repoState.phase == ScanPhase.UPDATING) stripText = "更新索引中..."
            }
            // alpha22 第二道保险：扫描结束回 IDLE 后，若横条仍残留"更新索引中"
            // （任何未预见的完成事件丢失路径），宽限 1.2s 后强制收起 ——
            // 正常路径里 lastSummary 效果会先替换文案，此分支不会命中。
            ScanPhase.IDLE -> {
                if (stripText == "更新索引中...") {
                    delay(1200)
                    if (repoState.phase == ScanPhase.IDLE && stripText == "更新索引中...") {
                        stripText = null
                    }
                }
            }
            else -> Unit
        }
    }

    // 多选模式下拦截返回键
    BackHandler(enabled = inSelectMode) { selected = emptySet() }

    AppScaffold(
            drawBehindBottomNavigation = true,
            topBar = {
                // 顶栏切换带淡入淡出，避免生硬跳变
                AnimatedContent(
                    targetState = inSelectMode,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "topbar",
                ) { selecting ->
                    if (selecting) {
                        SelectionTopBar(
                            count = selected.size,
                            onClose = { selected = emptySet() },
                            onSelectAll = {
                                selected = repoState.hits.map { it.path }.toSet()
                            },
                            onDelete = { confirmDelete = true },
                        )
                    } else {
                        SearchTopBar(
                            query = query,
                            onQueryChange = {
                                query = it
                                viewModel.search(it)
                            },
                            onOpenSyntaxHelp = onOpenSyntaxHelp,
                        )
                    }
                }
            },
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                Column(Modifier.fillMaxSize()) {
                    // 引擎降级横幅
                    repoState.initError?.let { err -> ErrorBanner(err) }

                    // 权限引导（还原原版首次授权流程）
                    if (!hasAccess) {
                        PermissionCard(
                            onRequest = onRequestAllFiles,
                            onAppDetails = { viewModel.openAppDetails() },
                        )
                    }

                    SearchTabs(pagerState)

                    // 横条随内容布局，扫描时显示不确定进度。
                    androidx.compose.animation.AnimatedVisibility(
                        visible = stripText != null,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(220)) + shrinkVertically(tween(240)),
                    ) {
                        IndexStatusStrip(
                            text = stripText.orEmpty(),
                            scanning = repoState.phase == ScanPhase.UPDATING,
                        )
                    }

                    val showResultControls = repoState.phase != ScanPhase.FIRST_BUILD
                    val barPadding = LocalFloatingBarPadding.current
                    var filterHeightPx by remember(showResultControls) { mutableIntStateOf(0) }
                    val filterPadding = with(LocalDensity.current) { filterHeightPx.toDp() }
                    // 列表可滚动至浮层和底栏后方供玻璃采样，尾部仍可完整滚出。
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                            val filter = when (page) {
                                0 -> nameFilter
                                1 -> officeFilter
                                else -> FileCategory.ALL
                            }
                            HitListPage(
                                page = page,
                                hits = repoState.hits,
                                query = repoState.query,
                                sort = settings.searchSort,
                                filter = filter,
                                bottomPadding = barPadding + filterPadding,
                                realTotal = when (page) {
                                    0 -> repoState.totalFiles
                                    1 -> repoState.totalContent
                                    else -> repoState.totalDirs
                                },
                                selected = selected,
                                onItemClick = { hit ->
                                    if (inSelectMode) {
                                        selected = toggleSelect(selected, hit.path)
                                    } else detailHit = hit
                                },
                                onItemLongClick = { hit ->
                                    selected = toggleSelect(selected, hit.path)
                                },
                            )
                        }
                        if (showResultControls) {
                            FilterPanel(
                                page = pagerState.currentPage,
                                current = if (pagerState.currentPage == 0) nameFilter else officeFilter,
                                expanded = filterExpanded,
                                onToggleExpand = { filterExpanded = !filterExpanded },
                                onSelect = { c ->
                                    if (pagerState.currentPage == 0) nameFilter = c else officeFilter = c
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = barPadding)
                                    .onSizeChanged { filterHeightPx = it.height },
                                labelSeconds = settings.filterLabelSeconds,
                                sort = settings.searchSort,
                                onSortSelect = { sort ->
                                    viewModel.updateSettings { it.copy(searchSort = sort) }
                                },
                            )
                        }
                    }
                }

                // 首次建索引全屏遮罩（原版 CreateIndexWidget 文案）
                AnimatedVisibility(
                    visible = repoState.phase == ScanPhase.FIRST_BUILD,
                    enter = fadeIn(tween(250)),
                    exit = fadeOut(tween(250)),
                ) {
                    FirstBuildOverlay(
                        scanned = repoState.scanned,
                        parsedDocs = repoState.docsIndexed,
                    )
                }
            }
        }

    // 详情面板
    detailHit?.let { hit ->
        DetailSheet(
            hit = hit,
            onOpen = {
                if (hit.isFolder) viewModel.openFolder(hit.path) else viewModel.openFile(hit.path)
                detailHit = null
            },
            onShare = {
                viewModel.shareFile(hit.path)
                detailHit = null
            },
            onDelete = {
                viewModel.deleteItems(listOf(hit.path))
                detailHit = null
            },
            onDismiss = { detailHit = null },
        )
    }

    if (confirmDelete) {
        SearchDeleteDialog(
            count = selected.size,
            onDismiss = { confirmDelete = false },
            onDelete = {
                viewModel.deleteItems(selected.toList())
                selected = emptySet()
                confirmDelete = false
            },
        )
    }
}

private fun toggleSelect(current: Set<String>, path: String): Set<String> =
    if (path in current) current - path else current + path

/** 单页结果列表。page: 0=文件名 1=office 2=目录。 */
@Composable
private fun HitListPage(
    page: Int,
    hits: List<UiHit>,
    query: String,
    sort: SearchSort,
    filter: FileCategory,
    bottomPadding: Dp,
    /** 该页签的真实命中总数（引擎全量统计，不受返回上限影响）。 */
    realTotal: Long,
    selected: Set<String>,
    onItemClick: (UiHit) -> Unit,
    onItemLongClick: (UiHit) -> Unit,
) {
    val visible = remember(hits, sort, page, filter) {
        val filtered = when (page) {
            0 -> hits.filter {
                it.matched == "name" && !it.isFolder &&
                    matchesCategory(it.path, filter)
            }
            1 -> hits.filter {
                it.matched == "content" && matchesCategory(it.path, filter)
            }
            else -> hits.filter { it.isFolder }
        }
        sort.sort(filtered)
    }

    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val inset = if (mochi) 16.dp else 0.dp
    when {
        query.isBlank() -> EmptyHint(
            if (page == 1) "请输入查找关键字" else "请在上方搜索栏中输入搜索内容",
            Modifier.padding(bottom = bottomPadding),
        )
        visible.isEmpty() -> EmptyHint("未找到匹配结果", Modifier.padding(bottom = bottomPadding))
        else -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = inset, end = inset, bottom = bottomPadding, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (LocalUiMode.current == DesignStyle.MIUIX) 8.dp else 0.dp),
        ) {
            item(key = "header-$page") {
                val displayQuery = if (query.length > 48) query.take(48) + "…" else query
                val header = when (page) {
                    0 -> "文件名匹配「$displayQuery」"
                    1 -> "正文匹配「$displayQuery」"
                    else -> "目录名匹配「$displayQuery」"
                }
                // 无类别筛选时展示引擎统计的真实命中总数（而非被截断后的返回条数）；
                // 有筛选时列表只含筛选后的条目，计数与之一致
                ResultHeader(header, if (filter.isAll) realTotal else visible.size.toLong())
            }
            val result: @Composable (UiHit) -> Unit = { hit ->
                HitItem(
                    hit = hit,
                    selected = hit.path in selected,
                    onClick = { onItemClick(hit) },
                    onLongClick = { onItemLongClick(hit) },
                )
            }
            if (mochi) {
                mochiListSection(key = "hits-$page") {
                    rows(visible, key = { it.path }) { result(it) }
                }
            } else {
                items(visible, key = { it.path }) { result(it) }
            }
            item(key = "footer-$page") {
                val truncated = filter.isAll && realTotal > visible.size
                AppText(
                    if (truncated) "共命中 ${realTotal} 项，仅展示前 ${visible.size} 条，可输入更长关键词缩小范围"
                    else "没有更多了",
                    style = searchCaptionStyle(),
                    color = uiPalette().onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 展开类别并即时筛选；标签的 0/常驻/计时行为沿用现有设置。 */
@Composable
private fun FilterPanel(
    page: Int,
    current: FileCategory,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelect: (FileCategory) -> Unit,
    modifier: Modifier = Modifier,
    labelSeconds: Int,
    sort: SearchSort,
    onSortSelect: (SearchSort) -> Unit,
) {
    val options = when (page) {
        0 -> listOf(FileCategory.VIDEO, FileCategory.AUDIO, FileCategory.IMAGE, FileCategory.DOC)
        // 顺序还原原版 office 页：Excel / PPT / Word
        1 -> listOf(FileCategory.EXCEL, FileCategory.PPT, FileCategory.WORD)
        else -> emptyList()
    }

    // 标签自动显隐：展开即显示（常驻除外）→ 超时消失；labelTick 变化=点击重显+重置计时
    var labelsShown by remember { mutableStateOf(false) }
    var labelTick by remember { mutableStateOf(0) }
    LaunchedEffect(expanded, labelSeconds, labelTick) {
        if (!expanded) {
            labelsShown = false
            return@LaunchedEffect
        }
        when {
            labelSeconds == -1 -> labelsShown = true
            labelSeconds > 0 -> {
                labelsShown = true
                delay(labelSeconds * 1000L)
                labelsShown = false
            }
            // 0 = 不自动显示
            else -> labelsShown = false
        }
    }

    SearchFilterBar(
        modifier = modifier,
        current = current,
        options = options,
        expanded = expanded,
        labelsShown = labelsShown,
        sort = sort,
        onToggleExpand = {
            if (!current.isAll) onSelect(FileCategory.ALL)
            onToggleExpand()
        },
        onSelect = { option ->
            labelTick++
            onSelect(if (current == option) FileCategory.ALL else option)
        },
        onSortSelect = onSortSelect,
    )
}

/** 首次建索引时拦截点击，完成后恢复正常操作。 */
@Composable
private fun FirstBuildOverlay(scanned: Long, parsedDocs: Long) {
    Box(
        Modifier
            .fillMaxSize()
            .background(uiPalette().surface.copy(alpha = 0.96f))
            .clickable(interactionSource = null, indication = null, onClick = {}),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            SearchProgress(Modifier.fillMaxWidth(), 6.dp)
            Spacer(Modifier.height(28.dp))
            AppText(
                "首次使用，正在为您建立文件索引",
                style = searchTitleStyle(),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            AppText(
                "正在为您建立 office 文档全文索引\n已扫描 $scanned 个文件 · 已解析 $parsedDocs 篇文档",
                style = searchBodyStyle(),
                color = uiPalette().onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            AppText(
                "所需时间由您设备上的文档个数决定，该过程可能需要持续数分钟\n仅首次启动需要创建索引，请您耐心等候\n请不要切换程序",
                style = searchCaptionStyle(),
                color = uiPalette().onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
