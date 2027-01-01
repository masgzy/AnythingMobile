package com.masgzy.anything

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoragePermissionsTest {
    @Test
    fun androidDataAccessUsesLegacyStorageOnlyWhenThePlatformAllowsIt() {
        for (sdk in 24..28) {
            assertTrue(StoragePermissions.usesLegacyAndroidDataAccess(sdk) { error("Android 10 only") })
        }
        assertTrue(StoragePermissions.usesLegacyAndroidDataAccess(29) { true })
        assertFalse(StoragePermissions.usesLegacyAndroidDataAccess(29) { false })
        for (sdk in listOf(30, 31, 36)) {
            assertFalse(StoragePermissions.usesLegacyAndroidDataAccess(sdk) { error("Android 10 only") })
        }
    }
}
