package com.masgzy.anything.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.window.WindowDialog
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.navigation.MochiTitleBar

/**
 * 共用页面槽位。Mochi 与 MD3 共享 Scaffold 的安全区计算，顶栏由各自的组件绘制。
 */

/** 页面骨架：M3 Scaffold 与 Miuix Scaffold 派发（两者 content 语义一致）。 */
@Composable
fun AppScaffold(
    topBar: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    containerColor: Color = uiPalette().surface,
    bottomBar: @Composable () -> Unit = {},
    drawBehindBottomNavigation: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    // The main shell measures its navigation including the system inset, so don't reserve it twice.
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val contentInsets = if (drawBehindBottomNavigation) {
        safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    } else safeInsets
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Scaffold(
            modifier = modifier,
            topBar = topBar,
            bottomBar = bottomBar,
            containerColor = containerColor,
            contentWindowInsets = contentInsets,
            content = content,
        )
    } else {
        androidx.compose.material3.Scaffold(
            modifier = modifier,
            topBar = topBar,
            bottomBar = bottomBar,
            containerColor = containerColor,
            contentWindowInsets = contentInsets,
            content = content,
        )
    }
}

/** 单行顶栏，让标题、返回键和操作同排。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val p = uiPalette()
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiTitleBar(
            title = title,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = { actions() },
            background = p.surface,
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.SmallTopAppBar(
            title = title,
            modifier = modifier,
            color = p.surface,
            titleColor = p.onSurface,
            navigationIcon = navigationIcon ?: {},
            actions = { actions() },
        )
    } else {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = modifier,
            navigationIcon = { navigationIcon?.invoke() },
            actions = { actions() },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = p.surface,
                scrolledContainerColor = p.surface,
                titleContentColor = p.onSurface,
                navigationIconContentColor = p.onSurface,
                actionIconContentColor = p.onSurface,
            ),
        )
    }
}

/** 保留各设计库的拖动、弹簧和触觉反馈。 */
@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiSwitch(checked, onCheckedChange, modifier, enabled)
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
        )
    } else {
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
        )
    }
}

/** Miuix native window and radio controls for shared single-choice options. */
@Composable
fun <T> MiuixOptionsDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected == value, role = Role.RadioButton) {
                                onSelect(value)
                                onDismiss()
                            }
                            .padding(horizontal = 4.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == value, onClick = null)
                        Spacer(Modifier.width(14.dp))
                        AppText(label)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            top.yukonga.miuix.kmp.basic.TextButton(
                text = "取消", onClick = onDismiss, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
