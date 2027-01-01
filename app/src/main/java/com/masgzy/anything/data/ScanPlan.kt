package com.masgzy.anything.data

internal enum class ScanRequest { AUTO, UPDATE, REBUILD }

/** 只在主线程操作。自动请求不排队；用户请求至多保留一个，重建优先。 */
internal class ScanQueue {
    private var running: ScanRequest? = null
    private var pending: ScanRequest? = null

    fun offer(request: ScanRequest): Boolean {
        val active = running
        if (active == null) {
            running = request
            return true
        }
        if (request > (pending ?: active)) pending = request
        return false
    }

    fun cancelPending() { pending = null }

    fun finish(): ScanRequest? {
        running = pending
        pending = null
        return running
    }
}

/** 自动扫描只访问本地路径。用户手动更新时还要刷新 SAF，不能把它当成空操作。 */
internal data class ScanPlan(
    val roots: List<String>, val saf: List<String>, val mergeSaf: Boolean,
    val excludedDirs: List<String> = emptyList(),
) {
    fun refreshSaf(automatic: Boolean): Boolean = !automatic && saf.isNotEmpty()

    /** 撤回排除规则时，只读原排除树与当前物理范围的交集。 */
    fun restoredPaths(previous: List<String>): List<String> = (previous - excludedDirs.toSet()).flatMap { path ->
        roots.mapNotNull { root ->
            when {
                path == root || path.startsWith("$root/") -> path
                root.startsWith("$path/") -> root
                else -> null
            }
        }
    }.distinct().filterNot { path -> excludedDirs.any { path == it || path.startsWith("$it/") } }

    /** 仅紧接成功自动扫描的同范围排队更新可复用该轮遍历，普通手动更新始终检查磁盘。 */
    fun scanPhysical(request: ScanRequest, justScanned: ScanPlan?): Boolean =
        roots.isNotEmpty() && !(request == ScanRequest.UPDATE && this == justScanned)

    companion object {
        fun resolve(
            scope: IndexScope,
            directories: List<String>,
            storageRoots: List<String>,
            resolvePath: (String) -> String?,
        ): ScanPlan {
            val dirs = if (scope == IndexScope.FULL_DISK_ONLY) emptyList() else directories
            if (storageRoots.isEmpty()) {
                // 混合模式下全盘授权被撤回时，不要用一个 SAF 数组覆盖原有物理索引。
                return ScanPlan(emptyList(), dirs, scope == IndexScope.FULL_DISK_AND_DIRS)
            }
            if (scope != IndexScope.DIRS_ONLY) {
                return ScanPlan(storageRoots, dirs.filter { resolvePath(it) == null }, true)
            }
            val paths = dirs.mapNotNull(resolvePath)
            return if (paths.size == dirs.size) ScanPlan(paths.distinct(), emptyList(), false)
            else ScanPlan(emptyList(), dirs, false)
        }
    }
}

/** 用单调时钟从成功收尾开始计时；只抑制相同范围的自动请求。 */
internal class AutoScanGate {
    private var last: ScanPlan? = null
    private var completedAt = 0L
    private var interval = 0L

    fun shouldRun(plan: ScanPlan, now: Long): Boolean =
        plan.roots.isNotEmpty() && (plan != last || now - completedAt !in 0L until interval)

    fun started() { last = null }

    fun completed(plan: ScanPlan, now: Long, durationMs: Long) {
        last = plan
        completedAt = now
        interval = durationMs.coerceIn(6_000L, 30_000L) * 10
    }
}
