package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateChannelTest {
    @Test
    fun missingOrUnknownPreferencePreservesInstalledChannel() {
        for (preference in listOf(null, "", "nightly", "ci")) {
            assertEquals(UpdateChannel.CI, UpdateChannel.fromPreference(preference, "ci"))
            assertEquals(UpdateChannel.RELEASE, UpdateChannel.fromPreference(preference, "release"))
            assertEquals(UpdateChannel.RELEASE, UpdateChannel.fromPreference(preference, "debug"))
        }
    }

    @Test
    fun explicitChoiceRoundTripsAndOverridesBuildTypeInBothDirections() {
        for (channel in UpdateChannel.entries) {
            for (buildType in listOf("ci", "release", "debug")) {
                assertEquals(channel, UpdateChannel.fromPreference(channel.name, buildType))
            }
        }
    }
}
