package com.masgzy.anything.ui

import com.masgzy.anything.R
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem as MiuixNavigationBarItem
import top.yukonga.miuix.kmp.blur.Backdrop

/**
 * 分页底栏（搜索 / 目录 / 设置三页切换）。
 *
 * 常规导航（浮动或贴底）用对应设计体系的原生控件。
 * 只有显式启用液态玻璃时才采用 NPatch 风格的可拖拽胶囊。
 *
 * 悬浮时页面内容延伸到底栏之下（玻璃取样需要），各页滚动列表
 * 用 [FLOATING_BAR_CONTENT_PADDING] 预留尾部空隙。
 */

/** 底栏三个入口（图标 + 标签）。 */
data class BottomBarItem(val label: String, val iconRes: Int)

val BOTTOM_BAR_ITEMS = listOf(
    BottomBarItem("搜索", R.drawable.ic_search),
    BottomBarItem("目录", R.drawable.ic_folder),
    BottomBarItem("设置", R.drawable.ic_settings),
)

/**
 * 悬浮底栏的实时占位高度（含底部导航栏 inset 与呼吸空隙）。
 * 照 NPatch MainScreen 的 LocalFloatingBottomBarPadding 机制：
 * MainShell 实测底栏高度后 provide，各页面滚动内容的尾部
 * contentPadding 消费它 —— 内容延伸到栏下（玻璃取样需要），
 * 但滚动到底时最后几项不被遮挡。
 */
val LocalFloatingBarPadding = staticCompositionLocalOf { 88.dp }

/** 兼容旧引用（无 CompositionLocal 环境时的保底值）。 */
internal val FLOATING_BAR_CONTENT_PADDING = 88.dp

/**
 * @param selected 当前选中 tab（0 搜索 / 1 目录 / 2 设置）
 * @param onSelect 切换回调
 * @param floating true=悬浮胶囊（NPatch 底栏）；false=通栏贴底
 * @param glass 液态玻璃（悬浮形态 + API 33+ 时生效；null backdrop 自动降级 None）
 * @param backdrop miuix-blur 页面层录制（glass=true 时由调用方提供）
 * @param onBarHeight 实测总占位高度回调（含 inset 与呼吸空隙，供 LocalFloatingBarPadding）
 */
@Composable
fun FloatingBottomBar(
    selected: Int,
    onSelect: (Int) -> Unit,
    floating: Boolean,
    glass: Boolean,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    onBarHeight: (androidx.compose.ui.unit.Dp) -> Unit = {},
) {
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val density = LocalDensity.current
    // 底栏配色随设计风格：MD3 = material-kolor 色板；Miuix = HyperOS 色板
    val p = uiPalette()

    if (floating && glass && backdrop != null) {
        Box(
            modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp + navInset),
            contentAlignment = Alignment.BottomCenter,
        ) {
            FloatingGlassBottomBar(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    // NPatch 公式：栏高 + 12dp 下边距 + 8dp 呼吸 + 导航栏 inset
                    .onSizeChanged {
                        onBarHeight(
                            with(density) { it.height.toDp() } + 12.dp + 8.dp + navInset,
                        )
                    },
                items = BOTTOM_BAR_ITEMS,
                selectedIndex = { selected },
                onSelected = onSelect,
                backdrop = backdrop,
                mode = FloatingBottomBarMode.LiquidGlass,
                colors = FloatingBottomBarColors(
                    containerColor = p.surfaceContainer,
                    indicatorColor = p.primary,
                    contentColor = p.onSurface,
                    activeContentColor = p.primary,
                ),
                iconContent = { item, index, previewSelected ->
                    FloatingGlassBottomBarIcon(
                        selected = previewSelected || index == selected,
                        selectedIcon = painterResource(item.iconRes),
                        unselectedIcon = painterResource(item.iconRes),
                    )
                },
                labelContent = { item, index ->
                    FloatingGlassBottomBarLabel(
                        label = item.label,
                        selected = index == selected,
                    )
                },
            )
        }
    } else {
        val miuix = LocalUiMode.current == DesignStyle.MIUIX
        val shape = RoundedCornerShape(if (miuix) 22.dp else 28.dp)
        val barModifier = modifier.fillMaxWidth().onSizeChanged {
            onBarHeight(with(density) { it.height.toDp() } + 8.dp)
        }.then(
            if (floating) Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp + navInset)
                .shadow(6.dp, shape).clip(shape) else Modifier,
        )
        if (miuix) {
            MiuixNavigationBar(
                modifier = barModifier,
                showDivider = !floating,
                defaultWindowInsetsPadding = !floating,
            ) {
                BOTTOM_BAR_ITEMS.forEachIndexed { i, item ->
                    MiuixNavigationBarItem(i == selected, { onSelect(i) }, ImageVector.vectorResource(item.iconRes), item.label)
                }
            }
        } else {
            NavigationBar(
                modifier = barModifier,
                windowInsets = if (floating) WindowInsets(0, 0, 0, 0) else WindowInsets.navigationBars,
            ) {
                BOTTOM_BAR_ITEMS.forEachIndexed { i, item ->
                    NavigationBarItem(
                        selected = i == selected,
                        onClick = { onSelect(i) },
                        icon = { Icon(painterResource(item.iconRes), contentDescription = null) },
                        label = { Text(item.label) },
                    )
                }
            }
        }
    }
}
