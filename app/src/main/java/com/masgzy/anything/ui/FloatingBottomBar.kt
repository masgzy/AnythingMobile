package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.liquid.CompatGlassSource
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem as MiuixNavigationBarItem
import top.yukonga.miuix.kmp.blur.Backdrop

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

/**
 * 分页底栏（搜索 / 目录 / 设置三页切换）。
 * 悬浮时共用可拖拽胶囊：普通模式用高斯模糊，液态玻璃另加折射与高光。
 * 无法取样时仍保留同款实色胶囊；只有贴底形态使用设计体系的原生导航栏。
 *
 * @param selected 当前选中 tab（0 搜索 / 1 目录 / 2 设置）
 * @param onSelect 切换回调
 * @param floating true=悬浮胶囊（NPatch 底栏）；false=通栏贴底
 * @param mode 当前系统和设置对应的渲染模式。
 * @param backdrop AGSL 的页面录制层（API 33+）。
 * @param compatSource 无 AGSL 时独立的页面录制层。
 * @param onBarHeight 实测总占位高度回调（含 inset 与呼吸空隙，供 LocalFloatingBarPadding）
 */
@Composable
internal fun FloatingBottomBar(
    selected: Int,
    onSelect: (Int) -> Unit,
    floating: Boolean,
    mode: FloatingBottomBarMode,
    backdrop: Backdrop?,
    compatSource: CompatGlassSource?,
    modifier: Modifier = Modifier,
    onBarHeight: (Dp) -> Unit = {},
) {
    val density = LocalDensity.current
    val reportBarHeight = Modifier.onSizeChanged {
        onBarHeight(with(density) { it.height.toDp() } + 8.dp)
    }

    if (floating) {
        val p = uiPalette()
        val controlsInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        Box(
            modifier
                .fillMaxWidth()
                // 实测外层高度：系统栏 inset 变化而胶囊大小不变时也能更新占位。
                .then(reportBarHeight)
                .windowInsetsPadding(controlsInsets)
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            FloatingGlassBottomBar(
                items = BOTTOM_BAR_ITEMS,
                selectedIndex = { selected },
                onSelected = onSelect,
                backdrop = backdrop,
                mode = mode,
                compatSource = compatSource,
                colors = FloatingBottomBarColors(
                    containerColor = p.surfaceContainer,
                    indicatorColor = p.primary,
                    contentColor = p.onSurface,
                    activeContentColor = p.primary,
                ),
                iconContent = { item, _, _ ->
                    FloatingGlassBottomBarIcon(
                        painter = painterResource(item.iconRes),
                        contentDescription = null,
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
        val barModifier = modifier.fillMaxWidth().then(reportBarHeight)
        if (miuix) {
            MiuixNavigationBar(modifier = barModifier) {
                BOTTOM_BAR_ITEMS.forEachIndexed { i, item ->
                    MiuixNavigationBarItem(i == selected, { onSelect(i) }, ImageVector.vectorResource(item.iconRes), item.label)
                }
            }
        } else {
            NavigationBar(
                modifier = barModifier,
                windowInsets = WindowInsets.navigationBars,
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
