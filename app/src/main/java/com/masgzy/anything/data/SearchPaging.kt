package com.masgzy.anything.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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

/** 由 ViewModel 主线程驱动；仅保留当前页，不等不可中断的旧 JNI 查询结束。 */
internal class SearchPager(
    private val scope: CoroutineScope,
    private val load: suspend (SearchCriteria, Long) -> SearchPage?,
) {
    private val _state = MutableStateFlow<SearchPageState?>(null)
    val state: StateFlow<SearchPageState?> = _state
    private var job: Job? = null
    private var debouncing = false

    fun submit(criteria: SearchCriteria) {
        val previous = _state.value?.criteria
        if (previous == criteria) return
        request(criteria, 0, debounce = previous?.query != criteria.query)
    }

    fun refresh() {
        if (debouncing) return // 防抖期尚未读索引，排定的查询自然会读到最新结果。
        val current = _state.value ?: return
        request(current.criteria, current.offset)
    }

    fun canDelete(from: SearchPageState?, paths: Collection<String>): Boolean {
        val visible = from?.page?.paths ?: return false
        return _state.value === from && paths.isNotEmpty() && visible.containsAll(paths)
    }

    fun move(from: SearchPageState, forward: Boolean) {
        if (_state.value !== from) return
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

    private fun request(criteria: SearchCriteria, offset: Long, debounce: Boolean = false) {
        job?.cancel()
        _state.value = SearchPageState(criteria, offset)
        debouncing = debounce && criteria.query.isNotBlank()
        if (criteria.query.isBlank()) return
        job = scope.launch {
            if (debounce) {
                delay(150)
                debouncing = false
            }
            var start = offset
            var page = load(criteria, start)
            if (!isActive) return@launch
            // 删除或索引重建后，末页可能已不存在。精确总数可直达新末页，下界不能推算页数。
            if (start > 0 && page != null && page.hits.isEmpty()) {
                start = if (page.totalExact && page.total in 1L..start) {
                    (page.total - 1) / SEARCH_PAGE_SIZE * SEARCH_PAGE_SIZE
                } else 0
                page = load(criteria, start)
            }
            if (isActive) _state.value = SearchPageState(criteria, start, page, failed = page == null)
        }
    }
}
