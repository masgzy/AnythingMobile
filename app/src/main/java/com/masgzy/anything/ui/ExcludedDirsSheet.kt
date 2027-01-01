package com.masgzy.anything.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.ExcludedDirs
import com.masgzy.anything.data.ExcludedDirs.Selection
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 选择、移除只改草稿，保存时统一更新一次索引。与添加搜索目录的授权流程完全分开。 */
@Composable
internal fun ExcludedDirsSheet(
    paths: List<String>,
    scanning: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf<List<String>>(ArrayList(paths)) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { pending = it }
    LaunchedEffect(pending) {
        val uri = pending ?: return@LaunchedEffect
        val selected = withContext(Dispatchers.IO) { ExcludedDirs.resolve(context, uri) }
        error = when (selected) {
            Selection.Root -> "不能排除整个主存储，请选择子目录。"
            Selection.Unsupported -> "仅支持主存储中的本地目录，不支持 SD 卡或虚拟目录。"
            Selection.Inaccessible -> "无法读取该目录，请检查文件访问权限或选择其他目录。"
            is Selection.Directory -> if (selected.path in draft) {
                "该目录已在排除列表中。"
            } else {
                draft = listOf(selected.path) + draft
                null
            }
        }
        pending = null
    }
    val editable = !scanning && pending == null
    AppSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.75f).dp),
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppText("排除目录", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    AppTextButton(onClick = onDismiss) { AppText("取消") }
                    AppButton(onClick = { onSave(draft) }, enabled = editable && draft != paths) { AppText("保存") }
                }
            }
            item {
                AppText(
                    "本地扫描将跳过所选主存储目录及其子目录，不删除文件，也不更改已有授权。" +
                        "通过 content:// 收录的目录和 Shizuku 扩展不受影响。",
                    style = MaterialTheme.typography.bodyMedium, color = uiPalette().onSurfaceVariant,
                )
            }
            item {
                AppTextButton(
                    onClick = {
                        error = null
                        runCatching { picker.launch(null) }.onFailure { error = "无法打开系统文件夹选择器。" }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = editable,
                ) {
                    AppText(when {
                        scanning -> "扫描结束后可修改"
                        pending != null -> "正在检查目录…"
                        else -> "添加排除目录"
                    })
                }
            }
            error?.let { message -> item { AppText(message, color = uiPalette().error) } }
            items(draft, key = { it }) { path ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppText(path, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    AppTextButton(enabled = editable, onClick = {
                        draft = draft - path
                        error = null
                    }) { AppText("移除") }
                }
            }
        }
    }
}
