package com.masgzy.anything.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/** 每次物理扫描前重新采样；不把暂时的内存或温控限制写回进程级引擎。 */
internal object ScanBudget {
    private const val MIB = 1024L * 1024L

    fun current(context: Context): Int {
        val manager = runCatching { context.getSystemService(ActivityManager::class.java) }.getOrNull()
        val info = runCatching {
            manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
        }.getOrNull()
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull()
        } else null
        return workerLimit(
            cores = Runtime.getRuntime().availableProcessors(),
            headroomBytes = info?.let { it.availMem - it.threshold },
            lowMemory = info?.lowMemory == true,
            lowRam = runCatching { manager?.isLowRamDevice == true }.getOrDefault(false),
            thermalStatus = thermal,
        )
    }

    fun workerLimit(
        cores: Int, headroomBytes: Long?, lowMemory: Boolean, lowRam: Boolean, thermalStatus: Int?,
    ): Int {
        // 给系统低内存水位留出余量；遍历线程每两条对应一条文档解析线程。
        val memoryLimit = when {
            lowMemory || (headroomBytes != null && headroomBytes < 128 * MIB) -> 1
            lowRam || (headroomBytes != null && headroomBytes < 512 * MIB) -> 2
            headroomBytes == null || headroomBytes < 1024 * MIB -> 4
            else -> 8
        }
        val thermalLimit = when {
            thermalStatus == null -> 8
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> 1
            thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> 2
            thermalStatus >= PowerManager.THERMAL_STATUS_LIGHT -> 4
            else -> 8
        }
        return minOf(cores.coerceAtLeast(1), memoryLimit, thermalLimit)
    }
}
