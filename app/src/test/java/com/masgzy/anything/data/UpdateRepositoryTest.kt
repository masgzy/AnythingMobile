package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRepositoryTest {
    @Test
    fun ciToReleaseOffersSelectedPackageWithoutComparingInstalledVersion() {
        // CI run/base versions are from a different package and cannot order release versions.
        for (current in listOf("99.0.0-ci.100000", "1.0.0-alpha32-ci.123", "local-ci")) {
            assertEquals(true, UpdateRepository.shouldOfferRelease("v1.0.0-alpha1", current, UpdateChannel.CI))
        }
        assertNull(UpdateRepository.shouldOfferRelease("invalid-tag", "1.0.0-ci.123", UpdateChannel.CI))
    }

    @Test
    fun releaseToReleaseStillRequiresANewerValidVersion() {
        assertEquals(true, UpdateRepository.shouldOfferRelease("v1.0.0-alpha33", "1.0.0-alpha32+sig", UpdateChannel.RELEASE))
        assertEquals(false, UpdateRepository.shouldOfferRelease("v1.0.0-alpha32", "1.0.0-alpha32+sig", UpdateChannel.RELEASE))
        assertEquals(false, UpdateRepository.shouldOfferRelease("v1.0.0-alpha31", "1.0.0-alpha32+sig", UpdateChannel.RELEASE))
        assertNull(UpdateRepository.shouldOfferRelease("v1.0.0", "unknown", UpdateChannel.RELEASE))
    }

    @Test
    fun signedTagsCompareByAlphaNumber() {
        assertTrue(UpdateRepository.isNewer("v1.0.0-alpha32+sig", "1.0.0-alpha30"))
        assertTrue(UpdateRepository.isNewer("v1.0.0-alpha32+sig", "1.0.0-alpha31+sig"))
        assertTrue(UpdateRepository.isNewer("v1.0.0-alpha31+sig", "1.0.0-alpha30"))
        assertFalse(UpdateRepository.isNewer("v1.0.0-alpha30", "1.0.0-alpha31+sig"))
        assertFalse(UpdateRepository.isNewer("v1.0.0-alpha31+sig", "1.0.0-alpha32"))
    }

    @Test
    fun plainReleaseTagReachesLegacyClientsWithoutChangingApkSignatureMetadata() {
        // 旧客户端会把整个 alpha 后缀当成一个十进制数。
        fun legacyNumber(tag: String) = tag.substringAfter("-alpha").toIntOrNull() ?: 0
        val next = "v1.0.0-alpha33"
        assertEquals(0, legacyNumber("v1.0.0-alpha32+sig"))
        for (current in listOf("1.0.0-alpha30", "1.0.0-alpha31+sig")) {
            assertTrue(legacyNumber(next) > legacyNumber(current))
        }
        assertTrue(UpdateRepository.isNewer(next, "1.0.0-alpha32+sig"))
        assertEquals(0, UpdateRepository.compareVersions(next, "1.0.0-alpha33+sig"))
    }

    @Test
    fun changingOnlyBuildMetadataOrCiSuffixNeverPrompts() {
        val variants = listOf(
            "1.0.0-alpha31", "v1.0.0-alpha31+sig", "1.0.0-alpha31-ci",
            "1.0.0-alpha31+sig-ci", " V1.0.0-alpha31+build.42-arm64 ",
        )
        for (current in variants) {
            for (remote in variants) {
                assertFalse("$remote vs $current", UpdateRepository.isNewer(remote, current))
            }
            assertTrue(UpdateRepository.isNewer("v1.0.0-alpha32+sig", current))
        }
        assertFalse(UpdateRepository.isNewer("1.0.0", "1.0.0-ci"))
        assertTrue(UpdateRepository.isNewer("1.0.1+build.1", "1.0.0-ci"))
    }

    @Test
    fun comparesNumericComponentsBeforeReleaseStageAndStageNumber() {
        val versions = listOf(
            "1.0.0-alpha9", "1.0.0-alpha10", "1.0.0-beta1", "1.0.0-beta2+sig",
            "1.0.0-rc1", "1.0.0-rc10-ci", "1.0.0", "1.0.1-alpha1", "1.0.9",
            "1.0.10", "1.1.0-alpha1", "1.10.0", "2.0.0-alpha1",
        )
        for ((older, newer) in versions.zipWithNext()) {
            assertTrue("$newer > $older", UpdateRepository.isNewer(newer, older))
            assertFalse("$older < $newer", UpdateRepository.isNewer(older, newer))
        }
        assertFalse(UpdateRepository.isNewer("1.0", "1.0.0"))
        assertTrue(UpdateRepository.isNewer("1.0.1-alpha1", "1"))
    }

    @Test
    fun invalidVersionOnEitherSideDoesNotPrompt() {
        for (invalid in listOf(
            "", " ", "unknown", "vV1.0.0", "1..0", "1.0.0.1", "1.0.0-", "1.0.0-preview1",
            "1.0.0-alpha", "1.0.0-alpha-1", "1.0.0-alpha31oops", "1.0.0-beta2-test",
            "1.0.0-rc1-ci-ci", "1.0.0+", "1.0.0-alpha31+sig..1", "1.0.0+sig+extra",
            "1.0.0+bad metadata", "2147483648.0.0", "1.0.0-alpha2147483648",
        )) {
            assertNull(UpdateRepository.compareVersions(invalid, "1.0.0-alpha32+sig"))
            assertNull(UpdateRepository.compareVersions("v1.0.0-alpha33", invalid))
            assertFalse("remote: $invalid", UpdateRepository.isNewer(invalid, "0.0.0"))
            assertFalse("current: $invalid", UpdateRepository.isNewer("9.0.0", invalid))
        }
    }
}
