package com.masgzy.anything.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.masgzy.anything.StoragePermissions
import java.io.File

/** 排除项只对应物理扫描根下的真实目录。选择器仅提供路径线索，不获取或释放持久授权。 */
internal object ExcludedDirs {
    sealed interface Selection {
        data class Directory(val path: String) : Selection
        data object Unsupported : Selection
        data object Root : Selection
        data object Inaccessible : Selection
    }

    /** 读设置不探测文件系统：暂时无权限、目录被移走时仍应保留原规则供用户移除。 */
    fun sanitize(paths: List<String>, primary: File? = Environment.getExternalStorageDirectory()): List<String> {
        if (primary == null) return emptyList()
        val prefix = primary.absolutePath + "/"
        return paths.filter { it.startsWith(prefix) && validRelative(it.removePrefix(prefix)) }.distinct()
    }

    /** 在 IO 调度器调用。pathSegments 已解码一次，不能再次解码目录名里的 %xx。 */
    fun resolve(context: Context, uri: Uri): Selection = runCatching {
        val parts = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
            parts.size != 2 || parts[0] != "tree"
        ) return Selection.Unsupported
        resolveTree(parts[1], Environment.getExternalStorageDirectory(), StoragePermissions.hasStorageAccess(context))
    }.getOrDefault(Selection.Inaccessible)

    internal fun resolveTree(id: String, primary: File?, hasAccess: Boolean): Selection {
        if (!id.startsWith("primary:")) return Selection.Unsupported
        val relative = id.removePrefix("primary:")
        if (relative.isEmpty()) return Selection.Root
        if (!validRelative(relative)) return Selection.Unsupported
        if (!hasAccess || primary == null) return Selection.Inaccessible
        val dir = File(primary, relative)
        // 拒绝经符号链接指向卷根、卷外或其他别名的路径，返回值与扫描器的根拼法一致。
        if (dir.canonicalFile != File(primary.canonicalFile, relative)) return Selection.Unsupported
        if (!dir.isDirectory || !dir.canRead() || !dir.canExecute()) return Selection.Inaccessible
        return Selection.Directory(dir.absolutePath)
    }

    private fun validRelative(path: String) = '\u0000' !in path &&
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
}
