package com.masgzy.anything.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.masgzy.anything.data.DesignStyle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.theme.MochiDefaults

/**
 * 当前生效的设计风格（参照 KernelSU 的 LocalUiMode 同款机制）：
 * AnythingTheme 按 AppSettings.designStyle provide，组件层读取后
 * 在 Material Design 3、Miuix 和 Mochi 之间派发。
 */
val LocalUiMode = staticCompositionLocalOf { DesignStyle.MATERIAL }

/**
 * 三种风格共用的色角色集合（M3 色角色命名）。
 *
 * 共享绘制内容的色源：MD3 和 Mochi 模式从 MaterialTheme.colorScheme
 * （material-kolor 调色引擎）取色；Miuix 模式从 MiuixTheme.colorScheme
 * （miuix ThemeController 生成的 HyperOS 色板）取色。两者主色种子
 * （用户自定义主色 / 动态取色）与调色板风格共享同一套设置，
 * 因此图标、玻璃效果、文件类型徽章等应用专属内容在各风格下
 * 都保持一致的强调色语义。原生控件直接读取各自的主题。
 */
@Immutable
data class UiPalette(
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    /** 次级文字/未选中态图标（M3 onSurfaceVariant 语义）。 */
    val onSurfaceVariant: Color,
    /** 分组项副标题的更弱一级文字（Miuix onSurfaceVariantSummary 语义）。 */
    val onSurfaceVariantSummary: Color,
    val outline: Color,
    /** 细分割线（Miuix dividerLine 语义）。 */
    val outlineVariant: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
)

/** MD3 与 Mochi 使用相同角色色；Miuix 使用 HyperOS 色板。 */
@Composable
fun uiPalette(): UiPalette = if (LocalUiMode.current == DesignStyle.MIUIX) {
    MiuixTheme.colorScheme.let { m ->
        UiPalette(
            background = m.background,
            onBackground = m.onBackground,
            surface = m.surface,
            onSurface = m.onSurface,
            surfaceContainer = m.surfaceContainer,
            surfaceContainerHigh = m.surfaceContainerHigh,
            surfaceContainerHighest = m.surfaceContainerHighest,
            primary = m.primary,
            onPrimary = m.onPrimary,
            primaryContainer = m.primaryContainer,
            onPrimaryContainer = m.onPrimaryContainer,
            secondary = m.secondary,
            onSecondary = m.onSecondary,
            secondaryContainer = m.secondaryContainer,
            onSecondaryContainer = m.onSecondaryContainer,
            onSurfaceVariant = m.onSurfaceSecondary,
            onSurfaceVariantSummary = m.onSurfaceVariantSummary,
            outline = m.outline,
            outlineVariant = m.dividerLine,
            error = m.error,
            onError = m.onError,
            errorContainer = m.errorContainer,
            onErrorContainer = m.onErrorContainer,
        )
    }
} else {
    MaterialTheme.colorScheme.let { c ->
        // 浅色下麻薯原生分组使用白卡片，画布要与之拉开层次；深色沿用背景（含 AMOLED）。
        val mochi = LocalUiMode.current == DesignStyle.MOCHI
        val canvas = if (mochi) MochiDefaults.groupedBackground() else c.surface
        UiPalette(
            background = if (mochi) canvas else c.background,
            onBackground = c.onBackground,
            surface = canvas,
            onSurface = c.onSurface,
            surfaceContainer = c.surfaceContainer,
            surfaceContainerHigh = c.surfaceContainerHigh,
            surfaceContainerHighest = c.surfaceContainerHighest,
            primary = c.primary,
            onPrimary = c.onPrimary,
            primaryContainer = c.primaryContainer,
            onPrimaryContainer = c.onPrimaryContainer,
            secondary = c.secondary,
            onSecondary = c.onSecondary,
            secondaryContainer = c.secondaryContainer,
            onSecondaryContainer = c.onSecondaryContainer,
            onSurfaceVariant = c.onSurfaceVariant,
            onSurfaceVariantSummary = c.onSurfaceVariant,
            outline = c.outline,
            outlineVariant = c.outlineVariant,
            error = c.error,
            onError = c.onError,
            errorContainer = c.errorContainer,
            onErrorContainer = c.onErrorContainer,
        )
    }
}
