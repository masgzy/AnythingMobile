package com.masgzy.anything.data

import com.masgzy.anything.data.SortDirection.ASCENDING
import com.masgzy.anything.data.SortDirection.DESCENDING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SearchSortTest {
    @Test
    fun readsLegacyBooleanAndAllFourSavedChoices() {
        assertEquals(SearchSort(SearchSortKey.NAME_LENGTH, ASCENDING), SearchSort())
        assertEquals(SearchSort(), SearchSort.fromPreference(null, legacyByName = true))
        val newest = SearchSort(SearchSortKey.MODIFIED, DESCENDING)
        assertEquals(newest, SearchSort.fromPreference(null, legacyByName = false))
        assertEquals(SearchSort(), SearchSort.fromPreference("UNKNOWN", legacyByName = true))
        assertEquals(newest, SearchSort.fromPreference("SIZE_BAD", legacyByName = false))
        assertEquals(SearchSort(), SearchSort.fromPreference("NAME_ASCENDING", false))
        assertEquals(SearchSort(SearchSortKey.NAME_LENGTH, DESCENDING), SearchSort.fromPreference("NAME_DESCENDING", false))
        assertEquals(SearchSort(SearchSortKey.MODIFIED, ASCENDING), SearchSort.fromPreference("MODIFIED_ASCENDING", true))
        assertEquals(newest, SearchSort.fromPreference("MODIFIED_DESCENDING", true))
    }

    @Test
    fun everyChoiceRoundTripsAndSwitchingKeysKeepsDirection() {
        for (key in SearchSortKey.entries) {
            for (direction in SortDirection.entries) {
                val sort = SearchSort(direction = direction).copy(key = key)
                assertEquals(direction, sort.direction)
                assertEquals(sort, SearchSort.fromPreference(sort.preferenceValue, false))
            }
        }
    }

    @Test
    fun namesUseLengthThenCaseInsensitiveNameAndKeepTiesStable() {
        val hits = names("B", "aa", "a", "A", "c")
        checkBoth(SearchSortKey.NAME_LENGTH, hits, listOf("a", "A", "B", "c", "aa"), listOf("aa", "c", "B", "a", "A"))
    }

    @Test
    fun modificationTimeSortsBothWaysAndKeepsTiesStable() {
        val hits = listOf(hit("old", 1), hit("new", 3), hit("same", 3), hit("middle", 2))
        checkBoth(SearchSortKey.MODIFIED, hits, listOf("old", "middle", "new", "same"), listOf("new", "same", "middle", "old"))
    }

    @Test
    fun naturalNamesCompareAllNumberRunsWithoutOverflow() {
        val huge = "卷2-" + "9".repeat(64)
        val larger = "卷2-1" + "0".repeat(64)
        val hits = names("卷10-1", larger, "卷2-10", "卷2-2", huge, "卷2-00", "卷2-02")
        checkBoth(
            SearchSortKey.NATURAL_NAME, hits,
            listOf("卷2-00", "卷2-2", "卷2-02", "卷2-10", huge, larger, "卷10-1"),
            listOf("卷10-1", larger, huge, "卷2-10", "卷2-2", "卷2-02", "卷2-00"),
        )
        checkBoth(SearchSortKey.NATURAL_NAME, names("B", "aa", "AA"), listOf("aa", "AA", "B"), listOf("B", "aa", "AA"))
    }

    @Test
    fun sizeUsesLongValuesAndKeepsTiesStable() {
        val hits = listOf(hit("a", size = 8), hit("b", size = Long.MAX_VALUE), hit("c"), hit("d", size = 8))
        checkBoth(SearchSortKey.SIZE, hits, listOf("c", "a", "d", "b"), listOf("b", "a", "d", "c"))
    }

    @Test
    fun extensionUsesFinalSuffixAndIgnoresCaseDotFilesAndFolders() {
        val hits = names("a.TXT", ".env", "b.tar.gz", "c.txt", "README") + hit("dir.jpg").copy(kind = "folder")
        checkBoth(
            SearchSortKey.EXTENSION, hits,
            listOf(".env", "README", "dir.jpg", "b.tar.gz", "a.TXT", "c.txt"),
            listOf("a.TXT", "c.txt", "b.tar.gz", ".env", "README", "dir.jpg"),
        )
    }

    @Test
    fun typeGroupsDifferentExtensionsAndSeparatesOfficeFormats() {
        val hits = names("a.PNG", "b.xlsx", "c.zip", "d.jpg", "e.docx", "f.mp4")
        checkBoth(
            SearchSortKey.TYPE, hits,
            listOf("f.mp4", "a.PNG", "d.jpg", "e.docx", "b.xlsx", "c.zip"),
            listOf("c.zip", "b.xlsx", "e.docx", "a.PNG", "d.jpg", "f.mp4"),
        )
    }

    @Test
    fun pathsSortNaturallyAndOriginalNeverReordersHits() {
        val hits = listOf(hit("a").copy(path = "/d10/a"), hit("z").copy(path = "/d2/z"))
        checkBoth(SearchSortKey.PATH, hits, listOf("z", "a"), listOf("a", "z"))
        for (direction in SortDirection.entries) assertSame(hits, SearchSort(SearchSortKey.ORIGINAL, direction).sort(hits))
    }

    private fun checkBoth(key: SearchSortKey, hits: List<UiHit>, ascending: List<String>, descending: List<String>) {
        assertEquals(ascending, SearchSort(key, ASCENDING).sort(hits).map { it.name })
        assertEquals(descending, SearchSort(key, DESCENDING).sort(hits).map { it.name })
    }

    private fun names(vararg names: String) = names.map { hit(it) }

    private fun hit(name: String, mtime: Long = 0, size: Long = 0) =
        UiHit(path = "/$name", name = name, size = size, mtime = mtime, matched = "name", kind = "file", snippet = "")
}
