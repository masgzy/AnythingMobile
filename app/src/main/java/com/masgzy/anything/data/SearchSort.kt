package com.masgzy.anything.data

enum class SearchSortKey {
    NATURAL_NAME, NAME_LENGTH, MODIFIED, SIZE, TYPE, EXTENSION, PATH, ORIGINAL,
}

enum class SortDirection { ASCENDING, DESCENDING }

data class SearchSort(
    val key: SearchSortKey = SearchSortKey.NAME_LENGTH,
    val direction: SortDirection = SortDirection.ASCENDING,
) {
    // 原始顺序不应用方向，但切回其他依据时保留上次选择。旧四档沿用原存储名。
    internal val preferenceValue: String
        get() {
            val field = if (key == SearchSortKey.NAME_LENGTH) "NAME" else key.name
            return "${field}_${direction.name}"
        }

    internal fun sort(hits: List<UiHit>): List<UiHit> {
        val comparator: Comparator<UiHit> = when (key) {
            SearchSortKey.NATURAL_NAME -> Comparator { a, b -> compareNatural(a.name, b.name) }
            SearchSortKey.NAME_LENGTH -> compareBy({ it.name.length }, { it.name.lowercase() })
            SearchSortKey.MODIFIED -> compareBy { it.mtime }
            SearchSortKey.SIZE -> compareBy { it.size }
            SearchSortKey.TYPE -> compareBy { if (it.isFolder) FileType.FOLDER else FileType.of(it.extension) }
            SearchSortKey.EXTENSION -> compareBy { it.extension }
            SearchSortKey.PATH -> Comparator { a, b -> compareNatural(a.path, b.path) }
            SearchSortKey.ORIGINAL -> return hits
        }
        // 反转比较器而非结果列表，并列项保持引擎原有顺序。
        return hits.sortedWith(if (direction == SortDirection.ASCENDING) comparator else comparator.reversed())
    }

    companion object {
        internal fun fromPreference(value: String?, legacyByName: Boolean): SearchSort {
            val field = value?.substringBeforeLast('_')
            val key = if (field == "NAME") SearchSortKey.NAME_LENGTH
            else SearchSortKey.entries.firstOrNull { it.name == field }
            val order = value?.substringAfterLast('_')
            val direction = SortDirection.entries.firstOrNull { it.name == order }
            if (key != null && direction != null) return SearchSort(key, direction)
            return if (legacyByName) SearchSort() else SearchSort(SearchSortKey.MODIFIED, SortDirection.DESCENDING)
        }
    }
}

private val UiHit.extension: String
    get() {
        val dot = name.lastIndexOf('.')
        return if (isFolder || dot <= 0) "" else name.substring(dot + 1).lowercase()
    }

/** 数字段按有效位数、再按各位比较，不转整数；前导零及大小写差异视为并列。 */
private fun compareNatural(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            while (i < a.length && a[i] == '0') i++
            while (j < b.length && b[j] == '0') j++
            val startA = i
            val startB = j
            while (i < a.length && a[i] in '0'..'9') i++
            while (j < b.length && b[j] in '0'..'9') j++
            val lengthOrder = (i - startA).compareTo(j - startB)
            if (lengthOrder != 0) return lengthOrder
            for (offset in 0 until i - startA) {
                val digitOrder = a[startA + offset].compareTo(b[startB + offset])
                if (digitOrder != 0) return digitOrder
            }
        } else {
            val charOrder = a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
            if (charOrder != 0) return charOrder
        }
    }
    return (a.length - i).compareTo(b.length - j)
}
