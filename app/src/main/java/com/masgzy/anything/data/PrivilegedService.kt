package com.masgzy.anything.data

import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView

/**
 * Shizuku / Stellar 用户服务实现 —— 运行在特权进程（shell uid 2000 或 root）
 * 内，代替应用进程执行 find / cat 等对 Android/data 的操作。
 *
 * 服务生命周期由 Shizuku 服务端管理：
 *  - 实例由服务端反射构造（无参或 Context 单参构造，v13 优先后者）；
 *  - [destroy] 是服务端约定事务（AIDL 显式码 16777114），必须 System.exit；
 *  - 本进程不是合法 Android 应用进程，除文件 IO/Runtime.exec 外不要调用
 *    系统 API（Context 注册器/内容解析器均不可用）。
 */
@Keep
class PrivilegedService : IPrivilegedService.Stub {

    /** 无参构造：Shizuku 服务端反射构造（v13 以下只走这条）。 */
    @Suppress("unused")
    constructor() : super()

    /** Context 单参构造：Shizuku API v13 服务端优先使用。 */
    @Suppress("unused")
    constructor(context: Context) : super()

    /**
     * 枚举目录树：find -print0 将每条完整路径连同 NUL 分隔符写入 fd。
     * find 为 toybox 内建命令，全 Android 设备可用。
     */
    override fun findFiles(path: String?, type: String?, fd: ParcelFileDescriptor?): Int {
        if (fd == null) return 22
        val uid = Binder.getCallingUid()
        if (!Process.isApplicationUid(uid) || path == null || type == null ||
            path != AndroidDataFiles.root(uid / AndroidDataFiles.UIDS_PER_USER) || (type != "f" && type != "d")
        ) {
            fd.close()
            return 22 // EINVAL
        }
        val proc = try {
            Runtime.getRuntime().exec(arrayOf("/system/bin/find", path, "-type", type, "-print0"))
        } catch (_: IOException) {
            fd.close()
            return 127 // 命令不可用
        }
        // stderr 不能拼到路径流中；先关闭读端，避免大量权限错误堵塞 stdout。
        runCatching { proc.errorStream.close() }
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { out ->
            proc.inputStream.use { it.copyTo(out, 1 shl 16) }
        }
        return runCatching { proc.waitFor() }.getOrDefault(-1)
    }

    /** cat 源文件内容写入 fd（调用方导出缓存副本用）。 */
    override fun catFile(path: String?, fd: ParcelFileDescriptor?): Int {
        if (path.isNullOrBlank() || fd == null) return 22 // EINVAL
        val proc = try {
            Runtime.getRuntime().exec(arrayOf("cat", path))
        } catch (_: IOException) {
            return 127
        }
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { out ->
            proc.inputStream.copyTo(out, 1 shl 16)
        }
        runCatching { proc.errorStream.close() }
        return runCatching { proc.waitFor() }.getOrDefault(-1)
    }

    override fun deleteDataFile(path: String?): Boolean {
        // 只信任本次 Binder 事务的调用者，不使用运行 UserService 的 shell/root 身份。
        val uid = Binder.getCallingUid()
        if (Build.VERSION.SDK_INT < 26 || !Process.isApplicationUid(uid) || path == null ||
            !AndroidDataFiles.validFile(path, uid / AndroidDataFiles.UIDS_PER_USER)
        ) return false
        return runCatching { unlinkRegularFile(path) }.getOrDefault(false)
    }

    /**
     * O_PATH 不打开设备或阻塞于 FIFO。与 O_NOFOLLOW 合用时可能取得链接本身的 fd，
     * 因而必须对已打开的 fd 检查类型；只有目录才能成为下一步的父级。
     */
    private fun openDirectory(path: String): ParcelFileDescriptor {
        val oPath = 0x200000 // Linux O_PATH，Android SDK 未导出该常量
        val fd = Os.open(path, oPath or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        try {
            require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            return ParcelFileDescriptor.dup(fd)
        } finally {
            Os.close(fd)
        }
    }

    @RequiresApi(26)
    private fun unlinkRegularFile(path: String): Boolean {
        var parent = openDirectory("/")
        try {
            val parts = path.substring(1).split('/')
            for (i in 0 until parts.lastIndex) {
                val previous = parent
                parent = openDirectory("/proc/self/fd/${previous.fd}/${parts[i]}")
                previous.close()
            }
            val anchor = "/proc/self/fd/${parent.fd}"
            val leaf = parts.last()
            // Android SDK 未公开 Os.unlink。deleteFile 在 libcore 走 unlinkat(..., 0)，
            // 即使检查后目标被换为目录也不会删除目录；不支持时绝不退回 Os.remove。
            Files.newDirectoryStream(Paths.get(anchor)).use { stream ->
                if (stream !is SecureDirectoryStream<Path>) return false
                if (Os.readlink(anchor) != path.substringBeforeLast('/')) return false
                return deleteRegularChild(stream, leaf)
            }
        } finally {
            parent.close()
        }
    }

    /** Shizuku 服务端销毁约定：清理并退出用户服务进程。 */
    override fun destroy() {
        System.exit(0)
    }
}

/** 仅允许相对于已经验证的目录句柄的单个文件名；不跟随链接。 */
@RequiresApi(26)
internal fun deleteRegularChild(parent: SecureDirectoryStream<Path>, leaf: String): Boolean {
    if (leaf.isEmpty() || '/' in leaf || leaf == "." || leaf == "..") return false
    val relative = Paths.get(leaf)
    val view = parent.getFileAttributeView(
        relative, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS,
    ) ?: return false
    if (!view.readAttributes().isRegularFile) return false
    parent.deleteFile(relative)
    return true
}
