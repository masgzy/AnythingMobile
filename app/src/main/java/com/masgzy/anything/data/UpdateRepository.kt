package com.masgzy.anything.data

import com.masgzy.anything.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 按用户选择检查 GitHub Releases 或 Android CI 构建产物，与当前安装包渠道独立。
 *
 * 设计要点：
 *  - 用 `releases?per_page=1` 而非 `releases/latest`：本项目所有发布均标记
 *    prerelease（--prerelease），而 latest 端点会跳过 prerelease 返回 404；
 *  - 零依赖：HttpsURLConnection + org.json（Android 自带），不引 HTTP/JSON 库；
 *  - 仅在协程里经 [Dispatchers.IO] 调用，8 秒连接/读取超时，异常由调用方兜底；
 *  - 版本比较用结构化元组而非 ImageToolbox 的"拍平成整数"法 —— 拍平法在
 *    alpha9→alpha10 进位时位数不同会误判（10019 padEnd 后 > 100110），
 *    元组逐段比较也适用于 beta、rc 和正式版。
 */
object UpdateRepository {

    const val REPO_URL = "https://github.com/masgzy/AnythingMobile"

    private const val API_REPO = "https://api.github.com/repos/masgzy/AnythingMobile"

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000

    val installedChannel: UpdateChannel get() = UpdateChannel.forBuildType(BuildConfig.BUILD_TYPE)

    data class ReleaseInfo(
        val tagName: String,
        val name: String,
        val body: String,
        val htmlUrl: String,
        val ciRunNumber: Int? = null,
        /** 不同 applicationId，不能覆盖安装，也不共享应用数据。 */
        val isChannelSwitch: Boolean = false,
    )

    /** 同渠道仅返回新版；跨渠道返回可下载版本，不比较两个包的版本号或 versionCode。 */
    suspend fun findUpdate(channel: UpdateChannel): ReleaseInfo? = withContext(Dispatchers.IO) {
        if (!BuildConfig.UPDATE_CHECK) return@withContext null
        if (channel == UpdateChannel.CI) return@withContext findCiUpdate()
        val arr = JSONArray(getJson("/releases?per_page=1"))
        if (arr.length() == 0) error("仓库暂无任何 Release")
        val o = arr.getJSONObject(0)
        val tag = o.getString("tag_name")
        val available = shouldOfferRelease(tag, BuildConfig.VERSION_NAME, installedChannel)
            ?: error("无法识别版本号，请到 GitHub 查看发布页")
        if (!available) return@withContext null
        ReleaseInfo(
            tagName = tag,
            name = o.optString("name"),
            body = o.optString("body"),
            htmlUrl = o.optString("html_url").takeIf { it.startsWith("$REPO_URL/releases/tag/") } ?: REPO_URL,
            isChannelSwitch = installedChannel != channel,
        )
    }

    private suspend fun findCiUpdate(): ReleaseInfo? {
        val current = if (installedChannel == UpdateChannel.CI) {
            CiUpdates.currentRun(BuildConfig.VERSION_NAME)
                ?: error("无法识别本机 CI 版本号，请到 GitHub Actions 查看构建")
        } else null
        val path = "/actions/workflows/ci.yml/runs?branch=main&status=success&per_page=${CiUpdates.RUNS_PAGE_SIZE}"
        val runs = JSONObject(getJson(path)).getJSONArray("workflow_runs").objects().map { o ->
            CiUpdates.Run(
                o.getLong("id"), o.getInt("run_number"), o.getString("head_branch"),
                o.getString("conclusion"), o.getString("path"), o.getString("event"),
                o.optJSONObject("head_repository")?.optString("full_name").orEmpty(),
            )
        }
        val update = CiUpdates.latestInstallable(current, runs) { id ->
            JSONObject(getJson("/actions/runs/$id/artifacts?per_page=30")).getJSONArray("artifacts").objects().map { o ->
                CiUpdates.Artifact(o.getString("name"), o.getBoolean("expired"), o.getLong("size_in_bytes"))
            }
        } ?: return null
        return ReleaseInfo(
            tagName = update.version,
            name = "Android CI #${update.run.number}",
            body = "main 分支的 Android CI 构建 #${update.run.number} 已通过。通过 nightly.link 下载本次构建的 ZIP，无需登录 GitHub；解压后安装其中的 APK。",
            htmlUrl = CiUpdates.downloadUrl(update.run.id),
            ciRunNumber = update.run.number,
            isChannelSwitch = installedChannel != UpdateChannel.CI,
        )
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun getJson(path: String): String {
        val conn = (URL("$API_REPO$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
            // GitHub API 要求 UA，缺失会 403
            setRequestProperty("User-Agent", "AnythingMobile/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                error("GitHub API HTTP $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // 正常版仍按正式发布版本规则比较；这里兼容历史的无编号 CI 后缀。
    private val versionPattern = Regex(
        """[vV]?([0-9]+)(?:\.([0-9]+))?(?:\.([0-9]+))?""" +
            """(?:-(alpha|beta|rc)([0-9]+))?(?:-ci)?(?:\+[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*+)?""",
    )

    /** null 为版本损坏；跨包只验证发布标签，不尝试解析/比较已安装 CI 的版本。 */
    internal fun shouldOfferRelease(remote: String, current: String, installed: UpdateChannel): Boolean? {
        if (parseVersion(remote) == null) return null
        if (installed != UpdateChannel.RELEASE) return true
        return compareVersions(remote, current)?.let { it > 0 }
    }

    /** 比较失败不能等同于「已是最新」。正数表示远端较新。 */
    internal fun compareVersions(remote: String, current: String = BuildConfig.VERSION_NAME): Int? {
        val r = parseVersion(remote) ?: return null
        val c = parseVersion(current) ?: return null
        for (i in r.indices) {
            if (r[i] != c[i]) return r[i].compareTo(c[i])
        }
        return 0
    }

    fun isNewer(remote: String, current: String = BuildConfig.VERSION_NAME): Boolean =
        (compareVersions(remote, current) ?: 0) > 0

    /** 保留原有的 1–3 段数字写法，缺失的次版本和补丁位补零，避免阶段号错位。 */
    private fun parseVersion(raw: String): List<Int>? {
        val (major, minor, patch, label, number) =
            versionPattern.matchEntire(raw.trim())?.destructured ?: return null
        val stage = when (label) {
            "alpha" -> 1
            "beta" -> 2
            "rc" -> 3
            "" -> 4
            else -> return null
        }
        return listOf(
            major.toIntOrNull() ?: return null,
            minor.ifEmpty { "0" }.toIntOrNull() ?: return null,
            patch.ifEmpty { "0" }.toIntOrNull() ?: return null,
            stage,
            number.ifEmpty { "0" }.toIntOrNull() ?: return null,
        )
    }
}
