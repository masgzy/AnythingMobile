package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFileWatcherTest {
    private val plan = ScanPlan(listOf("/disk"), listOf("content://provider"), true, listOf("/disk/A"))

    @Test fun repeatedEventsAndMovedChildrenCollapseOnlyWithinTheirOwnTree() {
        val changes = PendingChanges()
        listOf("/disk/A/x", "/disk/AB", "/disk/A", "/disk/A/y", "/disk/AB").forEach(changes::add)
        assertEquals(setOf("/disk/A", "/disk/AB"), changes.take()!!.toSet())
        assertEquals(emptyList<String>(), changes.take())
    }

    @Test fun overflowRequestsOnePhysicalReconciliationThenResets() {
        val changes = PendingChanges(2)
        repeat(1000) { changes.add("/disk/file-$it") }
        assertNull(changes.take())
        changes.add("/disk/new")
        assertEquals(listOf("/disk/new"), changes.take())
    }

    @Test fun watcherRespectsPhysicalRootsHiddenDirectoriesLegacyAndExclusions() {
        val scope = WatchScope(plan, legacyData = false)
        listOf("/disk/A", "/disk/A/item", "/disk2/A", "/disk/../other", "/disk/.cloud/item",
            "/disk/Android/data/app", "/disk/Android/obb/app", "content://provider", "/disk/LOST.DIR"
        ).forEach { assertFalse(it, scope.accepts(it)) }
        assertTrue(scope.accepts("/disk/AB/item"))
        assertTrue(scope.accepts("/disk/data/item"))
        assertTrue(WatchScope(plan, true).accepts("/disk/Android/data/app"))
        assertFalse(WatchScope(plan, true).accepts("/disk/Android/obb/app"))
    }

    @Test fun rootsComeFirstAndWatchCountIsBounded() {
        val dirs = WatchScope(plan, false).directories(listOf("/disk/A", "/disk/A/x", "/disk") + List(600) { "/disk/$it" })
        assertEquals(512, dirs.size)
        assertEquals("/disk", dirs.first())
        assertTrue("/disk/510" in dirs)
        assertFalse("/disk/511" in dirs)
    }
}
