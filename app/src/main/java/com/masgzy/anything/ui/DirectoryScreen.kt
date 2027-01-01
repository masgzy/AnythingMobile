package com.masgzy.anything.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.masgzy.anything.AppViewModel
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.IndexScope
import com.masgzy.anything.data.ScanPhase
import com.masgzy.anything.ui.theme.LocalUiMode
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixDivider
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSectionHeader

/** Shared directory state and actions; the rows, cards and controls use each selected design toolkit. */
@Composable
fun DirectoryScreen(viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val repoState by viewModel.repo.state.collectAsStateWithLifecycle()
    val indexStats by viewModel.indexStats.collectAsStateWithLifecycle()
    val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
    val externalCount by viewModel.externalCount.collectAsStateWithLifecycle()
    val scanning = repoState.phase != ScanPhase.IDLE
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    var showExclusions by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            pickerError = if (uri == null) {
                "未收到目录授权，请重新选择目录。"
            } else {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    viewModel.addSearchDir(uri.toString())
                }.exceptionOrNull()?.let { "无法保存目录授权，请尝试选择其他目录。" }
            }
        }
    }
    val launchPicker: () -> Unit = {
        pickerError = null
        runCatching { picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) }
            .onFailure { pickerError = "无法打开系统文件夹选择器。" }
    }

    Column(modifier.fillMaxSize()) {
        AppTopBar("目录")
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp,
                bottom = 24.dp + LocalFloatingBarPadding.current,
            ),
            verticalArrangement = Arrangement.spacedBy(if (miuix) 12.dp else 16.dp),
        ) {
            item(key = "status") { DirectoryIndexStatus(indexStats, externalCount, scanning) }
            if (!scanning) {
                repoState.lastSummary?.takeIf { !it.recovered }?.let { summary ->
                    summary.diagnostics?.let { diagnostics ->
                        item(key = "scan-diagnostics") {
                            DirectoryCard {
                                DirectoryInfoRow(
                                    if (summary.local) "最近一次局部同步耗时" else "最近一次引擎扫描耗时",
                                    "总计 ${summary.durationMs} ms${if (summary.cancelled) "（已取消）" else ""}\n${diagnostics.report()}",
                                    R.drawable.ic_travel_explore,
                                )
                            }
                        }
                    }
                }
            }
            if (scanning) {
                item(key = "progress") {
                    DirectoryScanProgress(
                        statusText = repoState.statusText,
                        scanned = repoState.scanned,
                        firstBuild = repoState.phase == ScanPhase.FIRST_BUILD,
                        onCancel = if (repoState.phase == ScanPhase.SAF_COMMIT) null else viewModel::cancelScan,
                    )
                }
            }
            item(key = "scope") {
                DirectorySection("索引范围", Modifier.selectableGroup()) {
                    DirectoryScopeRow(
                        "全盘 + 目录", "扫描共享存储，并补充收录已授权的虚拟目录。",
                        settings.indexScope == IndexScope.FULL_DISK_AND_DIRS,
                    ) { viewModel.setIndexScope(IndexScope.FULL_DISK_AND_DIRS) }
                    DirectoryDivider()
                    DirectoryScopeRow(
                        "仅目录", "主索引只收录已授权的目录。",
                        settings.indexScope == IndexScope.DIRS_ONLY,
                    ) { viewModel.setIndexScope(IndexScope.DIRS_ONLY) }
                    DirectoryDivider()
                    DirectoryScopeRow(
                        "仅全盘", "扫描共享存储；已授权目录仅作记录。",
                        settings.indexScope == IndexScope.FULL_DISK_ONLY,
                    ) { viewModel.setIndexScope(IndexScope.FULL_DISK_ONLY) }
                }
            }
            item(key = "exclusions") {
                DirectoryCard {
                    DirectoryExclusionRow(settings.excludedDirs.size) { showExclusions = true }
                }
            }
            item(key = "dirs") {
                DirectorySection(when (settings.indexScope) {
                    IndexScope.DIRS_ONLY -> "已授权目录（参与搜索）"
                    IndexScope.FULL_DISK_AND_DIRS -> "已授权目录（补充收录）"
                    IndexScope.FULL_DISK_ONLY -> "已授权目录（仅记录）"
                }) {
                    if (settings.searchDirs.isEmpty()) {
                        DirectoryInfoRow("尚未添加目录", "通过系统文件夹选择器添加授权。", R.drawable.ic_folder)
                    } else {
                        settings.searchDirs.forEachIndexed { index, uri ->
                            if (index > 0) DirectoryDivider()
                            key(uri) {
                                DirectoryPermissionRow(uri) { viewModel.removeSearchDir(uri) }
                            }
                        }
                    }
                }
            }
            item(key = "add") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(onClick = launchPicker, modifier = Modifier.fillMaxWidth()) { AppText("添加目录") }
                    pickerError?.let { DirectoryInfoRow("无法添加目录", it, R.drawable.ic_folder_off) }
                }
            }
            item(key = "external") {
                if (viewModel.usesLegacyAndroidDataAccess) {
                    DirectorySection("应用数据目录") {
                        DirectoryInfoRow(
                            "Android/data", "使用存储空间权限，按当前索引范围收录系统允许读取的文件，无需额外授权。",
                            R.drawable.ic_folder_special,
                        )
                    }
                } else {
                    DirectorySection("扩展收录") {
                        AndroidDataPermissionRow(
                            enabled = settings.scanAndroidData,
                            shizukuStatus = shizukuState.status,
                            externalCount = externalCount,
                            onToggle = { viewModel.setAndroidDataEnabled(it) },
                            onRequestPermission = { viewModel.requestShizukuPermission() },
                            onOpenDownload = { viewModel.openShizukuDownload() },
                        )
                    }
                }
            }
            item(key = "sync") {
                val rebuildLabel = when (settings.indexScope) {
                    IndexScope.DIRS_ONLY -> "同步选定目录"
                    IndexScope.FULL_DISK_AND_DIRS -> "重建全盘并同步目录"
                    IndexScope.FULL_DISK_ONLY -> "重建全盘索引"
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DirectoryHeading("索引操作")
                    val canScan = !scanning && repoState.ready
                    AppButton(onClick = { viewModel.syncDirIndex() }, enabled = canScan, modifier = Modifier.fillMaxWidth()) {
                        AppText(rebuildLabel)
                    }
                    val incrementalScan: () -> Unit = { viewModel.startScan(incremental = true) }
                    if (miuix) {
                        MiuixTextButton(
                            text = "增量扫描", onClick = incrementalScan, enabled = canScan,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (mochi) {
                        AppTextButton(onClick = incrementalScan, enabled = canScan, modifier = Modifier.fillMaxWidth()) {
                            AppText("增量扫描")
                        }
                    } else {
                        OutlinedButton(onClick = incrementalScan, enabled = canScan, modifier = Modifier.fillMaxWidth()) {
                            AppText("增量扫描")
                        }
                    }
                }
            }
            item(key = "guide") {
                DirectorySection("使用说明") {
                    DirectoryInfoRow(
                        "从目录搜索", "添加目录后，选择「仅目录」或「全盘 + 目录」并同步索引。可搜文件名、目录名及支持的 Office、WPS 和 PDF 正文。",
                        R.drawable.ic_search,
                    )
                    DirectoryDivider()
                    DirectoryInfoRow(
                        "关于目录授权", "授权保存在本机，卸载后失效。手动增量扫描会检查虚拟目录，尽量复用未改动的文档正文。自动更新只扫描本地路径。",
                        R.drawable.ic_help_outline,
                    )
                }
            }
        }
    }
    if (showExclusions) {
        ExcludedDirsSheet(
            paths = settings.excludedDirs,
            scanning = scanning,
            onDismiss = { showExclusions = false },
            onSave = { paths ->
                if (viewModel.repo.state.value.phase == ScanPhase.IDLE) {
                    viewModel.setExcludedDirs(paths)
                    showExclusions = false
                }
            },
        )
    }
}

@Composable
private fun DirectorySection(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        // Keep rows as direct children so Mochi can align separators with the text.
        MochiListSection(modifier = modifier, header = title, content = content)
    } else {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DirectoryHeading(title)
            DirectoryCard(content = content)
        }
    }
}

@Composable
private fun DirectoryHeading(title: String) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixSmallTitle(text = title)
    } else if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListSectionHeader(title)
    } else {
        AppText(title, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun DirectoryCard(content: @Composable () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) { content() }
    } else if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListCard(content = content)
    } else {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) { content() }
    }
}

@Composable
internal fun DirectoryDivider() {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixDivider(modifier = Modifier.padding(horizontal = 16.dp))
    }
}
