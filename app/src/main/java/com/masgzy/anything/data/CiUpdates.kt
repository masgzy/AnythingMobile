package com.masgzy.anything.data

internal object CiUpdates {
    const val RUNS_PAGE_SIZE = 10
    const val WORKFLOW_PATH = ".github/workflows/ci.yml"

    data class Run(
        val id: Long,
        val number: Int,
        val branch: String,
        val conclusion: String,
        val path: String,
        val event: String,
        val headRepository: String,
    )
    data class Artifact(val name: String, val expired: Boolean, val size: Long)
    data class Update(val run: Run, val version: String)

    private const val BASE = "[0-9]+(?:\\.[0-9]+){2}(?:-(?:alpha|beta|rc)[0-9]+)?"
    private val ciVersion = Regex("$BASE-ci\\.([1-9][0-9]*)")
    // ZIP artifact names omit the extension; the raw .apk alone is not downloadable
    // through nightly.link. Only advertise builds with an anonymous download copy.
    private val installable = Regex("AnythingMobile-($BASE-ci\\.([1-9][0-9]*))-standard-universal")

    fun downloadUrl(runId: Long): String {
        require(runId > 0) { "Invalid CI run ID" }
        return "https://nightly.link/masgzy/AnythingMobile/actions/runs/$runId"
    }

    fun currentRun(version: String): Int? = when {
        // Prerelease CI packages and local builds used an unnumbered suffix, with or without +sig.
        Regex("$BASE(?:\\+sig)?-ci").matches(version) -> 0
        else -> ciVersion.matchEntire(version)?.groupValues?.get(1)?.toIntOrNull()
    }

    suspend fun latestInstallable(
        // null 表示从正式版选择 CI：不同包之间没有可比较的 run 基线。
        current: Int?,
        runs: List<Run>,
        artifactsFor: suspend (Long) -> List<Artifact>,
    ): Update? {
        for (run in runs.sortedByDescending { it.number }) {
            if (run.number <= 0 || (current != null && run.number <= current) || run.id <= 0 || run.branch != "main" ||
                run.conclusion != "success" || run.path != WORKFLOW_PATH ||
                (run.event != "push" && run.event != "workflow_dispatch") ||
                !run.headRepository.equals("masgzy/AnythingMobile", ignoreCase = true)) continue
            for (artifact in artifactsFor(run.id)) {
                if (artifact.expired || artifact.size <= 0) continue
                val match = installable.matchEntire(artifact.name) ?: continue
                if (match.groupValues[2].toIntOrNull() == run.number) return Update(run, match.groupValues[1])
            }
        }
        return null
    }
}
