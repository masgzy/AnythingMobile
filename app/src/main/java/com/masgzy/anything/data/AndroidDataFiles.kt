package com.masgzy.anything.data

import java.io.InputStream

/** 路径分类和删除许可是两件事：前者宁可拦截，后者只接受无歧义的原始路径。 */
internal object AndroidDataFiles {
    // Android 的 uid = userId * PER_USER_RANGE + appId；UserHandle.getUserId 非公开 API。
    const val UIDS_PER_USER = 100_000
    private const val PATH_MAX = 4096
    private val dataRoot = Regex("^/+(?:storage/+emulated/+[0-9]+|sdcard)/+Android/+data(?:/|$)", RegexOption.IGNORE_CASE)
    private val packageName = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")

    fun isUnderData(path: String): Boolean = dataRoot.containsMatchIn(path)

    fun root(userId: Int): String = "/storage/emulated/$userId/Android/data"

    /** 不规范化、去空白或跟随别名；类型及父目录链必须由服务端另行检查。 */
    fun validFile(path: String, userId: Int): Boolean {
        if (userId < 0 || path.length >= PATH_MAX) return false
        val prefix = "${root(userId)}/"
        if (!path.startsWith(prefix) || !isUnambiguous(path)) return false
        val bytes = path.toByteArray(Charsets.UTF_8)
        if (bytes.size >= PATH_MAX || bytes.toString(Charsets.UTF_8) != path) return false
        val parts = path.substring(prefix.length).split('/')
        if (parts.size < 2 || parts.any { it.toByteArray(Charsets.UTF_8).size > 255 }) return false
        return parts[0] == "android" || packageName.matches(parts[0])
    }

    private fun isUnambiguous(path: String): Boolean =
        path.none {
            it.isISOControl() || it == '\\' || it == '\uFFFD' || it in '\u2028'..'\u202E' || it in '\u2066'..'\u2069'
        } && !path.endsWith('/') && "//" !in path && "/./" !in path && "/../" !in path &&
            !path.endsWith("/.") && !path.endsWith("/..")

    /** 只按 NUL 分帧。含换行等歧义字符的完整记录跳过，不把其任意一段当成另一文件。 */
    fun readListing(input: InputStream, root: String): List<String> {
        val result = ArrayList<String>()
        val prefix = "$root/"
        val record = ByteArray(PATH_MAX)
        var length = 0
        val chunk = ByteArray(1 shl 16)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            for (i in 0 until count) {
                if (chunk[i] != 0.toByte()) {
                    require(length < PATH_MAX - 1) { "find 路径过长或缺少 NUL" }
                    record[length++] = chunk[i]
                } else {
                    val path = record.decodeToString(0, length, throwOnInvalidSequence = true)
                    require(path == root || path.startsWith(prefix)) { "find 返回了范围外的路径" }
                    if (isUnambiguous(path)) result.add(path)
                    length = 0
                }
            }
        }
        require(length == 0) { "find 输出截断" }
        return result
    }
}
