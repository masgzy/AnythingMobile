package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSortTest {
    @Test
    fun retainsLegacyDefaultsAndReadsNewChoices() {
        assertEquals(SearchSort.NAME_ASCENDING, SearchSort.fromPreference(null, legacyByName = true))
        assertEquals(SearchSort.MODIFIED_DESCENDING, SearchSort.fromPreference(null, legacyByName = false))
        assertEquals(SearchSort.NAME_ASCENDING, SearchSort.fromPreference("UNKNOWN", legacyByName = true))
        for (sort in SearchSort.entries) {
            assertEquals(sort, SearchSort.fromPreference(sort.name, legacyByName = !sort.byName))
        }
    }

    @Test
    fun namesUseLengthThenCaseInsensitiveNameAndKeepTiesStable() {
        val hits = listOf(hit("B", 1), hit("aa", 2), hit("a", 3), hit("A", 4), hit("c", 5))

        assertEquals(listOf("a", "A", "B", "c", "aa"), SearchSort.NAME_ASCENDING.sort(hits).map { it.name })
        assertEquals(listOf("aa", "c", "B", "a", "A"), SearchSort.NAME_DESCENDING.sort(hits).map { it.name })
    }

    @Test
    fun modificationTimeSortsBothWaysAndKeepsTiesStable() {
        val hits = listOf(hit("old", 1), hit("new", 3), hit("same", 3), hit("middle", 2))

        assertEquals(listOf("old", "middle", "new", "same"), SearchSort.MODIFIED_ASCENDING.sort(hits).map { it.name })
        assertEquals(listOf("new", "same", "middle", "old"), SearchSort.MODIFIED_DESCENDING.sort(hits).map { it.name })
    }

    private fun hit(name: String, mtime: Long) =
        UiHit(path = "/$name", name = name, size = 0, mtime = mtime, matched = "name", kind = "file", snippet = "")
}
