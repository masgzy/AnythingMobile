package com.masgzy.anything.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CiUpdatesTest {
    @Test
    fun downloadLinksPinTheSelectedRunWithoutLatestAlias() {
        assertEquals(
            "https://nightly.link/masgzy/AnythingMobile/actions/runs/52154169173",
            CiUpdates.downloadUrl(52154169173L),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun downloadLinksRejectInvalidRunIds() {
        CiUpdates.downloadUrl(0)
    }

    @Test
    fun parsesNumericCiSuffixAndRecognizesOldUnnumberedBuilds() {
        assertEquals(123, CiUpdates.currentRun("1.0.0-alpha32-ci.123"))
        assertEquals(124, CiUpdates.currentRun("1.0.0-ci.124"))
        assertEquals(0, CiUpdates.currentRun("1.0.0-alpha32+sig-ci"))
        assertEquals(0, CiUpdates.currentRun("1.0.0-alpha32-ci"))
        for (bad in listOf("1.0.0-alpha32+sig", "1.0.0-ci.0", "1.0.0-ci.023", "1.0.0-ci.2147483648", "1.0.0-ci.23.g123")) {
            assertNull(bad, CiUpdates.currentRun(bad))
        }
    }

    @Test
    fun ignoresExcludedRunsAndSkipsExpiredOrMismatchedArtifacts() = runBlocking {
        val runs = listOf(
            run(124), run(126), run(125), run(127, "failure"), run(128).copy(branch = "dev"),
            run(129).copy(path = ".github/workflows/emulator.yml"), run(130).copy(event = "pull_request"),
            run(131).copy(headRepository = "fork/AnythingMobile"),
        )
        val visited = mutableListOf<Long>()
        val found = CiUpdates.latestInstallable(123, runs) { id ->
            visited.add(id)
            when (id) {
                126L -> listOf(artifact(126, expired = true), artifact(126, flavor = "offline"))
                125L -> listOf(artifact(124), artifact(125, abi = "arm64-v8a"), artifact(125, size = 0))
                124L -> listOf(artifact(124))
                else -> error("Should not inspect artifacts of ineligible run $id")
            }
        }
        assertEquals(listOf(126L, 125L, 124L), visited)
        assertEquals(CiUpdates.Update(run(124), "1.0.0-alpha32-ci.124"), found)
    }

    @Test
    fun rerunIsNotAnUpdateAndRunNumberTakesPrecedenceOverBaseVersion() = runBlocking {
        val sameOrOlder = listOf(run(123).copy(id = 999), run(122))
        assertNull(CiUpdates.latestInstallable(123, sameOrOlder) { error("No artifact requests needed") })
        val installable = CiUpdates.latestInstallable(123, listOf(run(124).copy(event = "workflow_dispatch"))) {
            listOf(artifact(124).copy(name = "AnythingMobile-1.0.0-alpha31-ci.124-standard-universal"))
        }
        assertEquals("1.0.0-alpha31-ci.124", installable?.version)
    }

    @Test
    fun rawApkAloneOrExpiredZipDoesNotAdvertiseAnAnonymousDownload() = runBlocking {
        val raw = artifact(124).copy(name = artifact(124).name + ".apk")
        assertNull(CiUpdates.latestInstallable(123, listOf(run(124))) { listOf(raw) })
        assertNull(CiUpdates.latestInstallable(123, listOf(run(124))) {
            listOf(raw, artifact(124, expired = true))
        })
        assertEquals("1.0.0-alpha32-ci.124", CiUpdates.latestInstallable(123, listOf(run(124))) {
            listOf(raw, artifact(124))
        }?.version)
    }

    @Test
    fun releaseToCiHasNoInstalledRunBaselineButStillRequiresAValidZip() = runBlocking {
        val visited = mutableListOf<Long>()
        val found = CiUpdates.latestInstallable(null, listOf(run(0), run(5), run(6), run(7))) { id ->
            visited.add(id)
            when (id) {
                7L -> listOf(artifact(7, expired = true))
                6L -> listOf(artifact(6).copy(name = artifact(6).name + ".apk"))
                5L -> listOf(artifact(5))
                else -> error("Invalid run must not be inspected")
            }
        }
        assertEquals(listOf(7L, 6L, 5L), visited)
        assertEquals(CiUpdates.Update(run(5), "1.0.0-alpha32-ci.5"), found)
        assertNull(CiUpdates.latestInstallable(null, listOf(run(0), run(-1))) { error("Invalid run") })
    }

    private fun run(number: Int, conclusion: String = "success") =
        CiUpdates.Run(number.toLong(), number, "main", conclusion, CiUpdates.WORKFLOW_PATH, "push", "masgzy/AnythingMobile")

    private fun artifact(number: Int, expired: Boolean = false, flavor: String = "standard", abi: String = "universal", size: Long = 1) =
        CiUpdates.Artifact("AnythingMobile-1.0.0-alpha32-ci.$number-$flavor-$abi", expired, size)
}
