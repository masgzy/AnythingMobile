package com.masgzy.anything.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DockedSearchBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.InputField as MiuixInputField
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiuixTopAppBar
import top.yukonga.miuix.kmp.basic.TabRow as MiuixTabRow
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiTabRow

/** Results are persistent pager pages, not a duplicate overlay inside the input. */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("DEPRECATION") // The String-based API retains the live results pager while editing.
@Composable
internal fun SearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenSyntaxHelp: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hint = stringResource(R.string.search_hint)
    val submit: (String) -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
    }
    val help: () -> Unit = {
        submit(query)
        onOpenSyntaxHelp()
    }
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        var editing by remember { mutableStateOf(false) }
        LaunchedEffect(focused) { if (!focused) editing = false }
        MiuixTopAppBar(
            title = "搜索",
            actions = { SearchIconAction(R.drawable.ic_help, "搜索语法教程", help) },
            bottomContent = {
                MiuixInputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = submit,
                    expanded = editing,
                    onExpandedChange = { editing = it },
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    label = hint,
                    interactionSource = interaction,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            SearchIconAction(R.drawable.ic_close, "清空") { onQueryChange("") }
                        }
                    },
                )
            },
        )
    } else {
        Column(Modifier.fillMaxWidth()) {
            AppTopBar(
                title = "搜索",
                actions = { SearchIconAction(R.drawable.ic_help, "搜索语法教程", help) },
            )
            val field = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            if (LocalUiMode.current == DesignStyle.MOCHI) {
                MochiSearchBar(
                    query = query,
                    onQueryChange = onQueryChange,
                    modifier = field,
                    placeholder = hint,
                    onSearch = submit,
                    onCancel = { submit("") },
                    height = MochiButtonDefaults.BarItemSize,
                )
            } else DockedSearchBar(
                modifier = field,
                inputField = {
                    SearchBarDefaults.InputField(
                        query = query,
                        onQueryChange = onQueryChange,
                        onSearch = submit,
                        expanded = false,
                        onExpandedChange = {},
                        placeholder = { Text(hint) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                SearchIconAction(R.drawable.ic_close, "清空") { onQueryChange("") }
                            }
                        },
                    )
                },
                expanded = false,
                onExpandedChange = {},
                content = {},
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchTabs(state: PagerState) {
    val tabs = remember { persistentListOf("文件名", "文档正文", "目录名") }
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiTabRow(state = state, tabs = tabs)
        return
    }
    val selected = state.currentPage
    val scope = rememberCoroutineScope()
    val onSelect: (Int) -> Unit = { index -> scope.launch { state.animateScrollToPage(index) } }
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixTabRow(
            tabs = tabs,
            selectedTabIndex = selected,
            onTabSelected = onSelect,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    } else {
        PrimaryTabRow(selectedTabIndex = selected) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selected == index,
                    onClick = { onSelect(index) },
                    text = { Text(title, maxLines = 1) },
                )
            }
        }
    }
}

@Composable
internal fun SearchIconAction(icon: Int, label: String, onClick: () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiIconButton(onClick = onClick, size = MochiButtonDefaults.BarItemSize) {
            MochiPageIcon(icon, label, Modifier.size(MochiButtonDefaults.IconGlyphMedium))
        }
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixIconButton(onClick = onClick) {
            MiuixIcon(painterResource(icon), label)
        }
    } else {
        IconButton(onClick = onClick) {
            Icon(painterResource(icon), label)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit, onDelete: () -> Unit) {
    val title = "已选择 $count 项"
    val close: @Composable () -> Unit = { SearchIconAction(R.drawable.ic_close, "取消选择", onClose) }
    val actions: @Composable () -> Unit = {
        SearchIconAction(R.drawable.ic_done_all, "全选本页", onSelectAll)
        SearchIconAction(R.drawable.ic_delete, "删除", onDelete)
    }
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        AppTopBar(title = title, navigationIcon = close, actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
        })
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixTopAppBar(title = title, navigationIcon = close, actions = { actions() })
    } else {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = close,
            actions = { actions() },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                titleContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                navigationIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                actionIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        )
    }
}

@Composable
internal fun SearchDeleteDialog(message: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiConfirmationDialog(
            visible = true,
            title = "删除",
            message = message,
            onDismissRequest = onDismiss,
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction("删除", MochiDialogActionRole.Destructive, onClick = onDelete),
            ),
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        WindowDialog(title = "删除", summary = message, show = true, onDismissRequest = onDismiss) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MiuixTextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                MiuixTextButton(
                    text = "删除",
                    onClick = onDelete,
                    modifier = Modifier.weight(1f),
                    colors = MiuixButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                )
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("删除") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
    }
}
