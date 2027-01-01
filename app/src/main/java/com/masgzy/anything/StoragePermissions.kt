package com.masgzy.anything

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 存储权限工具。
 *
 * 依据 Android 官方文档（training/data-storage/manage-all-files）：
 *  - API 30+：MANAGE_EXTERNAL_STORAGE 属"特殊应用访问"，
 *    通过 ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION 引导用户到系统设置页开启；
 *    检测用 Environment.isExternalStorageManager()。
 *  - API 24~29：传统 READ/WRITE_EXTERNAL_STORAGE 运行时权限。
 */
object StoragePermissions {

    /** Android 10 还要确认系统确实允许此应用使用传统共享存储。 */
    internal fun usesLegacyAndroidDataAccess(): Boolean = usesLegacyAndroidDataAccess(Build.VERSION.SDK_INT) {
        Environment.isExternalStorageLegacy()
    }

    internal fun usesLegacyAndroidDataAccess(sdk: Int, isLegacyOnAndroid10: () -> Boolean): Boolean = when {
        sdk < Build.VERSION_CODES.Q -> true
        sdk == Build.VERSION_CODES.Q -> isLegacyOnAndroid10()
        else -> false
    }

    /** 引擎可用的扫描根目录（按系统版本决定）。 */
    // 共享存储不可用时不得回退到应用私有目录，否则索引快照会触发自身的监听。
    fun scanRoots(): List<String> = listOfNotNull(Environment.getExternalStorageDirectory()?.absolutePath)

    fun hasStorageAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    /** 引导用户跳转系统设置授予"所有文件访问"（API 30+）。 */
    fun requestAllFiles(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appUri = Uri.parse("package:${activity.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, appUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: Exception) {
                // 尝试下一个 action
            }
        }
    }
}
