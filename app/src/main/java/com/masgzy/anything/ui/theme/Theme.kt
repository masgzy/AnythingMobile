package com.masgzy.anything.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.RoleColors
import com.masgzy.anything.data.ThemeMode
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import ui.feice.mochi.material3.toMochiColorScheme
import ui.feice.mochi.theme.MochiTheme

/** RoleColors（六角色存储模型）-> ColorTuple（调色引擎种子模型）。 */
fun RoleColors.toColorTuple() = ColorTuple(
    primary = Color(primary),
    secondary = Color(secondary),
    tertiary = Color(tertiary),
    surface = Color(surface),
    neutralVariant = Color(surfaceVariant),
    error = Color(error),
)

/**
 * 应用主题 —— 1:1 采用 ImageToolbox（T8RIN/ImageToolbox）的调色引擎：
 *
 *  - 主题模式：跟随系统 / 浅色 / 深色（AppSettings.themeMode）；
 *  - 动态取色（Monet）：Android 12+ 开启时直接用平台方案（跟随壁纸）；
 *  - 静态配色：ColorTuple 六角色种子 -> material-kolor HCT DynamicScheme
 *    （调色板风格 PaletteStyle 9 种 + 对比度 contrastLevel -1..1），
 *    再经动态错误色/表现力文字色/浅色表面重推/AMOLED/反转颜色后处理；
 *  - 所有颜色变更带 tween(400) 过渡动画（ImageToolbox 同款）；
 *  - 设计风格：
 *      MATERIAL（默认）= 上面的 M3 方案；
 *      MOCHI = 使用完整的角色颜色，但保留麻薯原生字阶、圆角与按压动效；
 *      MIUIX = 内层 MiuixTheme（从壁纸或用户主色生成 HyperOS 色板；静态调色板
 *      风格与 M3 共享）。原生控件各读各自的主题；共享的自绘内容经 [uiPalette] 取色。
 */
@Composable
fun AnythingTheme(
    settings: AppSettings,
    content: @Composable () -> Unit,
) {
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val useMonet = settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    // 方案计算不参与重组密集路径（remember 缓存），
    // animateAllColors 是 @Composable 扩展，必须在 remember 之外调用
    val base = remember(settings, dark) {
        context.getColorScheme(
            isDarkTheme = dark,
            amoledMode = settings.amoled,
            colorTuple = settings.roleColors.toColorTuple(),
            style = settings.paletteStyle,
            contrastLevel = settings.themeContrast.toDouble(),
            dynamicColor = useMonet,
            isInvertColors = settings.invertColors,
        )
    }
    val colorScheme = base.animateAllColors()
    if (settings.designStyle == DesignStyle.MIUIX) {
        // Miuix 0.9.4 仅在 Monet* 模式读取 keyColor 和 paletteStyle。
        // 非空 keyColor 直接生成静态方案（也适用于 Android 12 以下），只有 null 才取壁纸色。
        val miuixMode = when (settings.themeMode) {
            ThemeMode.SYSTEM -> ColorSchemeMode.MonetSystem
            ThemeMode.LIGHT -> ColorSchemeMode.MonetLight
            ThemeMode.DARK -> ColorSchemeMode.MonetDark
        }
        val keyColor = if (useMonet) null else Color(settings.roleColors.primary)
        val miuixStyle = remember(settings.paletteStyle) {
            runCatching {
                ThemePaletteStyle.valueOf(settings.paletteStyle.name)
            }.getOrDefault(ThemePaletteStyle.TonalSpot)
        }
        val controller = remember(miuixMode, keyColor, miuixStyle, dark) {
            ThemeController(
                miuixMode,
                keyColor = keyColor,
                isDark = dark,
                paletteStyle = miuixStyle,
                // Spec2025 = miuix/HyperOS 2 最新取色规格：让 Miuix 风格呈现
                // 真正的 HyperOS 色感（alpha28 曾用 Spec2021 与 MD3 规格对齐，
                // 结果两风格色板几乎无差别，alpha29 按用户反馈改回 HyperOS
                // 原生规格 —— 设计风格切换要有可感知的观感差异）
                colorSpec = ThemeColorSpec.Spec2025,
            )
        }
        MiuixTheme(controller = controller) {
            CompositionLocalProvider(LocalUiMode provides DesignStyle.MIUIX) {
                MaterialTheme(colorScheme = colorScheme, content = content)
            }
        }
    } else {
        CompositionLocalProvider(LocalUiMode provides settings.designStyle) {
            MaterialTheme(colorScheme = colorScheme) {
                if (settings.designStyle == DesignStyle.MOCHI) {
                    // 直接传入已插值的角色色，避免再次生成色板或启动第二套过渡。
                    val colors = remember(colorScheme) { colorScheme.toMochiColorScheme() }
                    MochiTheme(colors = colors, systemBarAppearance = false, content = content)
                } else {
                    content()
                }
            }
        }
    }
}
