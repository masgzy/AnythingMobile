package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPlanTest {
    @Test fun automaticScanDoesNotSwallowManualUpdate() {
        val queue = ScanQueue()
        assertTrue(queue.offer(ScanRequest.AUTO))
        assertFalse(queue.offer(ScanRequest.AUTO))
        assertFalse(queue.offer(ScanRequest.UPDATE))
        assertFalse(queue.offer(ScanRequest.UPDATE))
        assertEquals(ScanRequest.UPDATE, queue.finish())
        assertFalse(queue.offer(ScanRequest.AUTO))
        assertNull(queue.finish())
    }

    @Test fun rebuildWinsAndCancelClearsWaitingRequest() {
        val queue = ScanQueue()
        assertTrue(queue.offer(ScanRequest.AUTO))
        queue.offer(ScanRequest.UPDATE)
        queue.offer(ScanRequest.REBUILD)
        queue.offer(ScanRequest.UPDATE)
        assertEquals(ScanRequest.REBUILD, queue.finish())
        assertFalse(queue.offer(ScanRequest.UPDATE))
        assertNull(queue.finish())
        assertTrue(queue.offer(ScanRequest.UPDATE))
        queue.offer(ScanRequest.REBUILD)
        queue.cancelPending()
        assertNull(queue.finish())
        assertTrue(queue.offer(ScanRequest.AUTO))
    }

    private val disk = listOf("/shared")
    private val trees = listOf("local", "virtual")

    @Test fun removingExclusionsOnlyRestoresTheCurrentPhysicalIntersection() {
        val plan = ScanPlan(listOf("/disk/A/photos", "/disk/AB"), emptyList(), false, listOf("/disk/AB/private"))
        val old = listOf("/disk/A", "/disk/AB/temp", "/disk/AB/private/sub", "/disk/ABC")
        assertEquals(listOf("/disk/A/photos", "/disk/AB/temp"), plan.restoredPaths(old))
        assertTrue(plan.copy(roots = emptyList()).restoredPaths(old).isEmpty())
    }
    private fun plan(scope: IndexScope, access: Boolean = true, dirs: List<String> = trees) =
        ScanPlan.resolve(scope, dirs, if (access) disk else emptyList()) { if (it == "local") "/shared/A" else null }

    @Test fun onlyImmediatelyQueuedSameScopeUpdateCanShareThePhysicalWalk() {
        val mixed = plan(IndexScope.FULL_DISK_AND_DIRS)
        assertFalse(mixed.scanPhysical(ScanRequest.UPDATE, mixed.copy()))
        assertTrue(mixed.scanPhysical(ScanRequest.UPDATE, mixed.copy(excludedDirs = listOf("/shared/A"))))
        assertTrue(mixed.refreshSaf(automatic = false))
        assertTrue(mixed.scanPhysical(ScanRequest.REBUILD, mixed))
        assertTrue(mixed.scanPhysical(ScanRequest.UPDATE, null))
        assertTrue(mixed.scanPhysical(ScanRequest.UPDATE, plan(IndexScope.FULL_DISK_ONLY)))
        assertFalse(plan(IndexScope.DIRS_ONLY).scanPhysical(ScanRequest.REBUILD, null))
    }

    @Test fun manualUpdatesRefreshSafWithoutLosingPhysicalEntries() {
        val mixed = plan(IndexScope.FULL_DISK_AND_DIRS)
        assertEquals(disk, mixed.roots)
        assertEquals(listOf("virtual"), mixed.saf)
        assertTrue(mixed.mergeSaf)
        assertTrue(mixed.refreshSaf(automatic = false))
        assertFalse(mixed.refreshSaf(automatic = true))
        val noAccess = plan(IndexScope.FULL_DISK_AND_DIRS, access = false)
        assertTrue(noAccess.roots.isEmpty())
        assertEquals(trees, noAccess.saf)
        assertTrue(noAccess.mergeSaf)
        assertFalse(plan(IndexScope.FULL_DISK_ONLY).refreshSaf(automatic = false))
    }

    @Test fun virtualOnlyOrMissingStoragePermissionStillAllowsManualRefresh() {
        for (access in listOf(true, false)) {
            val dirs = plan(IndexScope.DIRS_ONLY, access)
            assertTrue(dirs.roots.isEmpty())
            assertEquals(trees, dirs.saf)
            assertFalse(dirs.mergeSaf)
            assertTrue(dirs.refreshSaf(automatic = false))
            assertFalse(AutoScanGate().shouldRun(dirs, 100L))
        }
        val local = plan(IndexScope.DIRS_ONLY, dirs = listOf("local"))
        assertEquals(listOf("/shared/A"), local.roots)
        assertTrue(local.saf.isEmpty())
    }

    @Test fun cooldownStartsAtCompletionAndOnlyAppliesToSameScope() {
        val gate = AutoScanGate()
        val all = plan(IndexScope.FULL_DISK_ONLY)
        assertTrue(gate.shouldRun(all, 0L))
        gate.completed(all, 1_000L, 120L)
        assertTrue(gate.shouldRun(all.copy(excludedDirs = listOf("/shared/A")), 1_001L))
        assertFalse(gate.shouldRun(all, 60_999L))
        assertTrue(gate.shouldRun(all, 61_000L))
        assertTrue(gate.shouldRun(plan(IndexScope.FULL_DISK_AND_DIRS), 2_000L))
        gate.completed(all, 100_000L, 12_000L)
        assertFalse(gate.shouldRun(all, 219_999L))
        assertTrue(gate.shouldRun(all, 220_000L))
        gate.completed(all, 500_000L, 90_000L)
        assertTrue(gate.shouldRun(all, 800_000L))
        gate.started() // 取消或失败后未收到成功收尾，允许立即重试。
        assertTrue(gate.shouldRun(all, 500_001L))
    }
}
