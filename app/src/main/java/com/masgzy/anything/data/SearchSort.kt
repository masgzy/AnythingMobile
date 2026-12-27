package com.masgzy.anything.data

enum class SearchSort(val byName: Boolean, private val ascending: Boolean) {
    NAME_ASCENDING(byName = true, ascending = true),
    NAME_DESCENDING(byName = true, ascending = false),
    MODIFIED_ASCENDING(byName = false, ascending = true),
    MODIFIED_DESCENDING(byName = false, ascending = false);

    internal fun sort(hits: List<UiHit>): List<UiHit> {
        // 沿用长度优先、等长时按不区分大小写的名称排序。
        val comparator = if (byName) compareBy<UiHit>({ it.name.length }, { it.name.lowercase() })
        else compareBy { it.mtime }
        // 反转比较器而非结果列表，并列项保持引擎原有顺序。
        return hits.sortedWith(if (ascending) comparator else comparator.reversed())
    }

    companion object {
        internal fun fromPreference(value: String?, legacyByName: Boolean): SearchSort =
            entries.firstOrNull { it.name == value }
                ?: if (legacyByName) NAME_ASCENDING else MODIFIED_DESCENDING
    }
}
