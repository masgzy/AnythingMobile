package com.masgzy.anything.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * 共用页面槽位，分别交给 Material 3 和 Miuix 的原生骨架与控件。
 */

/** 页面骨架：M3 Scaffold 与 miuix Scaffold 派发（两者 content 语义一致）。
 *
 * [scrollBehavior] 仅 MATERIAL 分支消费：把顶栏的 nestedScroll 接进
 * Scaffold（大标题随内容滚动折叠）；MIUIX 顶栏无折叠概念，传了也忽略。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(
    topBar: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    containerColor: Color = uiPalette().surface,
    bottomBar: @Composable () -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Scaffold(
            modifier = modifier,
            topBar = topBar,
            bottomBar = bottomBar,
            containerColor = containerColor,
            content = content,
        )
    } else {
        androidx.compose.material3.Scaffold(
            modifier = modifier.then(
                scrollBehavior?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier
            ),
            topBar = topBar,
            bottomBar = bottomBar,
            containerColor = containerColor,
            content = content,
        )
    }
}

/**
 * MD3 大标题顶栏的滚动行为。Miuix 风格无折叠顶栏概念返回 null，
 * 屏幕侧拿到的可空值直接透传 [AppScaffold]/[AppTopBar] 即可。
 * （KSU Material 同款：TopAppBarDefaults.exitUntilCollapsedScrollBehavior）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberAppTopBarScrollBehavior(): TopAppBarScrollBehavior? {
    if (LocalUiMode.current == DesignStyle.MIUIX) return null
    return TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
}

/**
 * 页面顶栏：普通标题页（设置/目录/日志/教程）双风格派发。
 * MIUIX 走 miuix SmallTopAppBar（HyperOS 顶栏几何与配色，小标题）；
 * MATERIAL 走 M3 LargeTopAppBar（大标题 + 随滚动折叠到小标题，
 * KSU Material / ImageToolbox 的 MD3 观感标志）。
 * 搜索页的自定义搜索框顶栏不在此列。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    val p = uiPalette()
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.SmallTopAppBar(
            title = title,
            modifier = modifier,
            color = p.surface,
            titleColor = p.onSurface,
            navigationIcon = navigationIcon ?: {},
            actions = { actions() },
        )
    } else {
        LargeTopAppBar(
            title = { Text(title) },
            modifier = modifier,
            navigationIcon = { navigationIcon?.invoke() },
            actions = { actions() },
            colors = TopAppBarDefaults.largeTopAppBarColors(
                containerColor = p.surface,
                scrolledContainerColor = p.surface,
                titleContentColor = p.onSurface,
                navigationIconContentColor = p.onSurface,
                actionIconContentColor = p.onSurface,
            ),
            scrollBehavior = scrollBehavior,
        )
    }
}

/** 开关：M3 Switch 与 miuix Switch（自带 HyperOS 触感反馈）派发。 */
@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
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
