package com.masgzy.anything.data

import com.masgzy.anything.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 更新检查 —— GitHub Releases API（alpha24）。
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

    private const val API_RELEASES =
        "https://api.github.com/repos/masgzy/AnythingMobile/releases?per_page=1"

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000

    /** 远端最新一条 Release（本项目的发布均为 prerelease，取列表第一条即最新）。 */
    data class ReleaseInfo(
        val tagName: String,
        val name: String,
        val body: String,
        val htmlUrl: String,
    )

    /**
     * 拉取远端最新 Release。
     * @return 成功返回 [ReleaseInfo]；网络/解析失败抛出异常（调用方兜底为「检查失败」）。
     */
    suspend fun fetchLatestRelease(): ReleaseInfo = withContext(Dispatchers.IO) {
        val conn = (URL(API_RELEASES).openConnection() as HttpURLConnection).apply {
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
            val json = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = org.json.JSONArray(json)
            if (arr.length() == 0) error("仓库暂无任何 Release")
            val o = arr.getJSONObject(0) as JSONObject
            ReleaseInfo(
                tagName = o.optString("tag_name").ifBlank { "unknown" },
                name = o.optString("name"),
                body = o.optString("body"),
                // 审计 V-6 加固：htmlUrl 白名单 —— 只放行本仓库 URL，
                // API 返回被篡改时退回仓库主页，杜绝诱导跳转恶意页
                htmlUrl = o.optString("html_url")
                    .takeIf { it.startsWith(REPO_URL) } ?: REPO_URL,
            )
        } finally {
            conn.disconnect()
        }
    }

    // Gradle 会把 -ci 追加在版本名末尾：既可能是 alpha31-ci，也可能是 alpha31+sig-ci。
    // 构建元数据和 CI 标记只校验格式，不参与排序。
    private val versionPattern = Regex(
        """[vV]?([0-9]+)(?:\.([0-9]+))?(?:\.([0-9]+))?""" +
            """(?:-(alpha|beta|rc)([0-9]+))?(?:-ci)?(?:\+[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*+)?""",
    )

    /** 依次比较主、次、补丁、阶段、阶段编号；任一版本不合法时不提示更新。 */
    fun isNewer(remote: String, current: String = BuildConfig.VERSION_NAME): Boolean {
        val r = parseVersion(remote) ?: return false
        val c = parseVersion(current) ?: return false
        for (i in r.indices) {
            if (r[i] != c[i]) return r[i] > c[i]
        }
        return false
    }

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
