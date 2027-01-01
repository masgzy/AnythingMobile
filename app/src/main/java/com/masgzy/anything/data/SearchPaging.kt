package com.masgzy.anything.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean

internal const val SEARCH_PAGE_SIZE = 200

internal enum class SearchTab(val wireName: String) {
    NAME("name"), CONTENT("content"), DIR("dir"),
}

internal data class SearchCriteria(
    val query: String,
    val tab: SearchTab,
    val sort: SearchSort,
    val extensions: Set<String>,
)

internal data class SearchPage(
    val hits: List<UiHit>,
    val total: Long,
    val totalExact: Boolean,
    val hasMore: Boolean,
    val elapsedMs: Long,
) {
    val paths by lazy { hits.map { it.path }.toSet() }
}

/** 每次发布都是独立快照。即使 A → B → A 或同页刷新，旧按钮也不能操作新结果。 */
internal class SearchPageState(
    val criteria: SearchCriteria,
    val offset: Long,
    val page: SearchPage? = null,
    val failed: Boolean = false,
)

/** 取消处理器不依赖被同步 JNI 占用的搜索线程；排队中就取消的不再进 JNI。 */
internal suspend fun <T> withSearchCancellation(
    dispatcher: CoroutineDispatcher,
    work: (AtomicBoolean) -> T,
): T = suspendCancellableCoroutine { continuation ->
    val cancelled = AtomicBoolean()
    continuation.invokeOnCancellation { cancelled.set(true) }
    dispatcher.dispatch(continuation.context, Runnable {
        if (continuation.isActive) continuation.resumeWith(runCatching { work(cancelled) })
    })
}

/** 由 ViewModel 主线程驱动；仅保留当前页，替换请求立即取消旧 JNI 查询。 */
internal class SearchPager(
    private val scope: CoroutineScope,
    private val load: suspend (SearchCriteria, Long) -> SearchPage?,
) {
    private val _state = MutableStateFlow<SearchPageState?>(null)
    val state: StateFlow<SearchPageState?> = _state
    private var job: Job? = null
    private var debouncing = false
    private var paused = false
    private var checkAgain = false

    fun submit(criteria: SearchCriteria) {
        val current = _state.value
        val resuming = paused
        paused = false
        if (current?.criteria == criteria) {
            if (resuming && current.page == null && !current.failed) request(criteria, current.offset)
            return
        }
        request(criteria, 0, debounce = current?.criteria?.query != criteria.query)
    }

    fun refresh(local: Boolean = false) {
        if (debouncing) return // 防抖期尚未读索引，排定的查询自然会读到最新结果。
        val current = _state.value ?: return
        if (paused) {
            // 将重查延迟到回到页签，不能在滑动或离开页面后因扫描回调启动查询。
            _state.value = SearchPageState(current.criteria, current.offset)
            return
        }
        // 连续的写入事件不能反复取消耗时的正文查询，或清掉不相关页面的选择。
        if (local && job?.isActive == true) {
            checkAgain = true
            return
        }
        request(current.criteria, current.offset, quiet = local)
    }

    /** 页签滑动或界面退出时只停在途请求；保持已发布的页面和页码。 */
    fun pause() {
        paused = true
        if (job?.isActive == true) {
            // 静默刷新期间旧页面仍可见；中途离开时标记待重新查询。
            _state.value?.takeIf { it.page != null }?.let { _state.value = SearchPageState(it.criteria, it.offset) }
        }
        job?.cancel()
        job = null
        debouncing = false
    }

    fun canDelete(from: SearchPageState?, paths: Collection<String>): Boolean {
        val visible = from?.page?.paths ?: return false
        return !paused && _state.value === from && paths.isNotEmpty() && visible.containsAll(paths)
    }

    fun move(from: SearchPageState, forward: Boolean) {
        if (paused || _state.value !== from) return
        val page = from.page ?: return
        val offset = if (forward) {
            if (!page.hasMore) return
            from.offset + SEARCH_PAGE_SIZE
        } else {
            if (from.offset == 0L) return
            from.offset - SEARCH_PAGE_SIZE
        }
        request(from.criteria, offset)
    }

    private fun request(criteria: SearchCriteria, offset: Long, debounce: Boolean = false, quiet: Boolean = false) {
        job?.cancel()
        checkAgain = false
        if (!quiet) _state.value = SearchPageState(criteria, offset)
        debouncing = debounce && criteria.query.isNotBlank()
        if (criteria.query.isBlank()) return
        job = scope.launch {
            if (debounce) {
                delay(150)
                debouncing = false
            }
            var start = offset
            do {
                checkAgain = false
                var page = load(criteria, start)
                if (!isActive) return@launch
                // 删除或索引重建后，末页可能已不存在。精确总数可直达新末页，下界不能推算页数。
                if (start > 0 && page != null && page.hits.isEmpty()) {
                    start = if (page.totalExact && page.total in 1L..start) {
                        (page.total - 1) / SEARCH_PAGE_SIZE * SEARCH_PAGE_SIZE
                    } else 0
                    page = load(criteria, start)
                }
                if (!isActive) return@launch
                val previous = _state.value
                if (page == null || previous?.offset != start || previous.page?.copy(elapsedMs = page.elapsedMs) != page) {
                    _state.value = SearchPageState(criteria, start, page, failed = page == null)
                }
            } while (checkAgain)
        }
    }
}
