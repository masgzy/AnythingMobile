package com.masgzy.anything.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.SafDirs
import com.masgzy.anything.data.ShizukuAccess
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.theme.MochiTheme

/** All styles share the same persisted-permission check and removal action. */
@Composable
internal fun DirectoryPermissionRow(uriStr: String, onRemove: () -> Unit) {
    val context = LocalContext.current
    var valid by remember(uriStr) { mutableStateOf(true) }
    val subtitle = if (valid) {
        SafDirs.treeToPath(context, uriStr) ?: SafDirs.subPath(uriStr)
    } else {
        "授权已失效，请移除记录后重新添加（不删除原文件）"
    }
    val icon = if (valid) R.drawable.ic_folder else R.drawable.ic_folder_off
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListRow(
            title = SafDirs.displayName(uriStr),
            subtitle = subtitle,
            leading = { MochiPageIcon(icon, tint = if (valid) uiPalette().primary else uiPalette().error) },
            trailing = {
                AppIconButton(onClick = onRemove) { MochiPageIcon(R.drawable.ic_close, "移除目录") }
            },
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        BasicComponent(
            title = SafDirs.displayName(uriStr),
            summary = subtitle,
            startAction = {
                MiuixIcon(
                    painter = painterResource(icon), contentDescription = null,
                    modifier = Modifier.size(24.dp), tint = if (valid) uiPalette().primary else uiPalette().error,
                )
            },
            endActions = {
                MiuixIconButton(onClick = onRemove) {
                    MiuixIcon(painterResource(R.drawable.ic_close), "移除目录")
                }
            },
        )
    } else {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Icon(
                    painterResource(icon), null,
                    tint = if (valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            },
            headlineContent = { AppText(SafDirs.displayName(uriStr)) },
            supportingContent = { AppText(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                IconButton(onClick = onRemove) { Icon(painterResource(R.drawable.ic_close), "移除目录") }
            },
        )
    }
    LaunchedEffect(context, uriStr) {
        valid = withContext(Dispatchers.IO) { SafDirs.isValid(context, uriStr) }
    }
}

@Composable
internal fun DirectoryScopeRow(title: String, desc: String, selected: Boolean, onClick: () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListRow(
            title = title, subtitle = desc, checked = selected, selected = selected,
            role = Role.RadioButton, onClick = onClick,
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        RadioButtonPreference(
            title = title, summary = desc, selected = selected, onClick = onClick,
            modifier = Modifier.semantics { this.selected = selected },
        )
    } else {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { RadioButton(selected = selected, onClick = null) },
            headlineContent = { AppText(title) },
            supportingContent = { AppText(desc) },
            modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        )
    }
}

@Composable
internal fun DirectoryExclusionRow(count: Int, onClick: () -> Unit) {
    val title = "排除目录"
    val summary = if (count == 0) "选择本地扫描时要跳过的目录" else "本地扫描跳过 $count 个目录及其子目录"
    val icon = R.drawable.ic_folder_off
    when (LocalUiMode.current) {
        DesignStyle.MOCHI -> MochiListRow(
            title = title, subtitle = summary, chevron = true, onClick = onClick,
            leading = { MochiPageIcon(icon) },
        )
        DesignStyle.MIUIX -> ArrowPreference(
            title = title, summary = summary, onClick = onClick,
            startAction = { MiuixIcon(painterResource(icon), null, Modifier.size(24.dp)) },
        )
        DesignStyle.MATERIAL -> ListItem(
            modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(painterResource(icon), null) },
            headlineContent = { AppText(title) },
            supportingContent = { AppText(summary) },
            trailingContent = { AppText("管理", color = uiPalette().primary) },
        )
    }
}

@Composable
internal fun AndroidDataPermissionRow(
    enabled: Boolean,
    shizukuStatus: ShizukuAccess.Status,
    externalCount: Int,
    onToggle: (Boolean) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenDownload: () -> Unit,
) {
    val summary = when {
        enabled && shizukuStatus == ShizukuAccess.Status.GRANTED -> "已收录 $externalCount 项 · 可搜文件名和目录名，不含正文"
        enabled && shizukuStatus == ShizukuAccess.Status.NEED_PERMISSION -> "已开启 · 等待 Shizuku / Stellar 授权"
        enabled -> "已开启 · 但 Shizuku / Stellar 未运行"
        else -> "通过 Shizuku / Stellar 单独收录，不受上方索引范围影响"
    }
    val change: (Boolean) -> Unit = { on ->
        when {
            !on -> onToggle(false)
            shizukuStatus == ShizukuAccess.Status.GRANTED -> onToggle(true)
            else -> {
                onToggle(true)
                if (shizukuStatus == ShizukuAccess.Status.NOT_RUNNING) onOpenDownload() else onRequestPermission()
            }
        }
    }
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListRow(
            title = "Android/data", subtitle = "应用数据目录",
            onClick = { change(!enabled) }, toggleableState = ToggleableState(enabled), role = Role.Switch,
            leading = { MochiPageIcon(R.drawable.ic_folder_special) },
            trailing = { MochiSwitch(checked = enabled, onCheckedChange = null) },
        )
        MochiText(
            summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MochiTheme.textStyles.footnote, color = uiPalette().onSurfaceVariant,
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        SwitchPreference(
            checked = enabled, onCheckedChange = change, title = "Android/data（应用数据目录）", summary = summary,
            startAction = { MiuixIcon(painterResource(R.drawable.ic_folder_special), null, Modifier.size(24.dp)) },
        )
    } else {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(painterResource(R.drawable.ic_folder_special), null) },
            headlineContent = { AppText("Android/data（应用数据目录）") },
            supportingContent = { AppText(summary) },
            trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            modifier = Modifier.toggleable(value = enabled, role = Role.Switch, onValueChange = change),
        )
    }

    if (enabled && shizukuStatus != ShizukuAccess.Status.GRANTED) {
        DirectoryDivider()
        val needsDownload = shizukuStatus == ShizukuAccess.Status.NOT_RUNNING
        val label = if (needsDownload) "下载 Shizuku" else "请求授权"
        val action = if (needsDownload) onOpenDownload else onRequestPermission
        if (LocalUiMode.current == DesignStyle.MIUIX) {
            ArrowPreference(title = label, onClick = action)
        } else if (LocalUiMode.current == DesignStyle.MOCHI) {
            MochiListButton(text = label, onClick = action)
        } else {
            AppTextButton(onClick = action) { AppText(label) }
        }
    }
}

@Composable
internal fun DirectoryInfoRow(title: String, summary: String, icon: Int) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiPageInfo(title, summary, icon)
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        BasicComponent(
            title = title,
            summary = summary,
            startAction = { MiuixIcon(painterResource(icon), null, Modifier.size(24.dp)) },
        )
    } else {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(painterResource(icon), null) },
            headlineContent = { AppText(title) },
            supportingContent = { AppText(summary) },
        )
    }
}
