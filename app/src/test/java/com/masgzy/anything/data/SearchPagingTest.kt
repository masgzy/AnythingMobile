package com.masgzy.anything.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SearchPagingTest {
    private val names = SearchCriteria(" type:doc dir:Download 报告 ", SearchTab.NAME, SearchSort(), emptySet())

    private fun page(path: String, more: Boolean = false) = SearchPage(
        hits = listOf(UiHit(path, path, 0, 0, "name", "file", "")),
        total = 1, totalExact = !more, hasMore = more, elapsedMs = 0,
    )

    private suspend fun SearchPager.loaded(): SearchPageState = withTimeout(3000) {
        state.first { it?.page != null }!!
    }

    @Test
    fun debouncesRawInputAndResetsOffsetForEveryCriteriaChange() = runBlocking {
        val calls = mutableListOf<Pair<SearchCriteria, Long>>()
        val pager = SearchPager(this) { criteria, offset ->
            calls.add(criteria to offset)
            page("/$offset", more = true)
        }
        pager.submit(names.copy(query = "t"))
        pager.refresh()
        pager.submit(names)
        pager.loaded()
        assertEquals(listOf(names to 0L), calls)
        val sorted = names.copy(sort = SearchSort(SearchSortKey.SIZE, SortDirection.DESCENDING))
        val filtered = sorted.copy(extensions = setOf("pdf"))
        val content = filtered.copy(tab = SearchTab.CONTENT)
        for (criteria in listOf(sorted, filtered, content, content.copy(query = "new"))) {
            pager.move(pager.loaded(), forward = true)
            assertEquals(200L, pager.loaded().offset)
            pager.submit(criteria)
            assertEquals(0L, pager.loaded().offset)
            assertEquals(criteria to 0L, calls.last())
        }
        val count = calls.size
        pager.submit(names.copy(query = "   "))
        pager.refresh()
        yield()
        assertNull(pager.state.value?.page)
        assertEquals(count, calls.size)
    }

    @Test
    fun pagingUsesHasMoreNotTotalAndRestrictsDeletionToDisplayedSnapshot() = runBlocking {
        val pager = SearchPager(this) { _, offset -> page("/$offset", more = offset == 0L) }
        pager.submit(names)
        val first = pager.loaded()
        pager.move(first, forward = false)
        assertSame(first, pager.state.value)
        assertTrue(pager.canDelete(first, setOf("/0")))
        assertFalse(pager.canDelete(first, setOf("/0", "/200")))
        pager.move(first, forward = true)
        pager.move(first, forward = true)
        val second = pager.loaded()
        assertEquals(setOf("/200"), second.page!!.paths)
        assertFalse(pager.canDelete(first, setOf("/0")))
        pager.move(second, forward = true)
        assertSame(second, pager.state.value)
        pager.move(second, forward = false)
        assertEquals(0L, pager.loaded().offset)
        assertFalse(pager.canDelete(first, setOf("/0")))
    }

    @Test
    fun fileEventsDoNotStarveSlowReadsOrResetAnUnchangedPage() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val pager = SearchPager(this) { _, _ ->
            if (++calls == 1) {
                started.complete(Unit)
                release.await()
            }
            page(if (calls <= 3) "/same" else "/different").copy(elapsedMs = calls.toLong())
        }
        pager.submit(names)
        withTimeout(3000) { started.await() }
        repeat(10) { pager.refresh(local = true) }
        release.complete(Unit)
        val initial = pager.loaded()
        assertEquals(2, calls)
        pager.refresh(local = true)
        yield()
        assertSame(initial, pager.state.value)
        pager.refresh(local = true)
        yield()
        assertEquals(setOf("/different"), pager.state.value?.page?.paths)
        assertFalse(pager.canDelete(initial, setOf("/same")))
    }

    @Test
    fun refreshAfterDeletionClampsMissingLastPage() = runBlocking {
        var removed = false
        val pager = SearchPager(this) { _, offset ->
            if (removed && offset >= 400) SearchPage(emptyList(), 321, true, false, 0)
            else page("/$offset", more = !removed)
        }
        pager.submit(names)
        repeat(2) { pager.move(pager.loaded(), forward = true) }
        assertEquals(400L, pager.loaded().offset)
        removed = true
        pager.refresh()
        assertEquals(200L, pager.loaded().offset)
    }

    @Test
    fun nonCancellableOldContentResultCannotOverwriteNewTab() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val pager = SearchPager(this) { criteria, _ ->
            if (criteria.tab == SearchTab.CONTENT) {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
                page("/old")
            } else page("/new")
        }
        try {
            pager.submit(names.copy(tab = SearchTab.CONTENT))
            withTimeout(3000) { started.await() }
            pager.submit(names)
            val visible = pager.loaded()
            assertEquals(setOf("/new"), visible.page!!.paths)
            finish.complete(Unit)
            yield()
            assertSame(visible, pager.state.value)
        } finally {
            finish.complete(Unit)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun switchingTabImmediatelySignalsRunningSearchAndSkipsObsoleteQueuedSearch() = runBlocking {
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val nativeEntered = CompletableDeferred<AtomicBoolean>()
        val secondQueued = CompletableDeferred<Unit>()
        val releaseNative = CountDownLatch(1)
        val skipped = AtomicBoolean(true)
        val content = names.copy(tab = SearchTab.CONTENT)
        val pager = SearchPager(this) { criteria, _ ->
            if (criteria.tab != SearchTab.CONTENT) page("/new") else {
                if (criteria != content) secondQueued.complete(Unit)
                withSearchCancellation(dispatcher) { cancelled ->
                    if (criteria == content) {
                        nativeEntered.complete(cancelled)
                        check(releaseNative.await(3, TimeUnit.SECONDS))
                    } else skipped.set(false)
                    page("/old")
                }
            }
        }
        try {
            pager.submit(content)
            val running = withTimeout(3000) { nativeEntered.await() }
            val nextInput = content.copy(query = "changed")
            pager.submit(nextInput)
            assertTrue(running.get()) // JNI 线程仍被闩锁占用，信号不必等它归还
            withTimeout(3000) { secondQueued.await() }
            pager.submit(names.copy(query = nextInput.query))
            val visible = pager.loaded()
            assertEquals(setOf("/new"), visible.page!!.paths)
            releaseNative.countDown()
            withSearchCancellation(dispatcher) { Unit }
            assertTrue(skipped.get())
            assertSame(visible, pager.state.value)
        } finally {
            releaseNative.countDown()
        }
    }

    @Test
    fun tabSwipeCancelsAndResumesAnUnfinishedPageOnlyOnSettle() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var calls = 0
        val pager = SearchPager(this) { _, offset ->
            calls++
            if (offset == 200L && calls == 2) {
                started.complete(Unit)
                never.await()
            }
            page("/$offset", more = true)
        }
        pager.submit(names)
        pager.move(pager.loaded(), forward = true)
        withTimeout(3000) { started.await() }
        pager.pause()
        pager.refresh()
        yield()
        assertEquals(2, calls)
        pager.submit(names)
        assertEquals(200L, pager.loaded().offset)
        assertEquals(3, calls)
    }
}
