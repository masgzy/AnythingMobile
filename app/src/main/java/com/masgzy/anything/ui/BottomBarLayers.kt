package com.masgzy.anything.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.liquid.CompatGlassSource
import com.masgzy.anything.ui.liquid.rememberCompatGlassSource
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import ui.feice.mochi.theme.MochiGraphics

internal enum class FloatingBottomBarMode(val usesAgsl: Boolean) {
    LiquidGlass(true), Blur(true), MochiAgsl(true), MochiGlsl(false), CompatGlass(false), None(false);

    companion object {
        fun resolve(settings: AppSettings, sdk: Int, mochiShaders: Boolean = false): FloatingBottomBarMode {
            if (!settings.showPaginator) return None
            if (settings.designStyle == DesignStyle.MOCHI) {
                // 无材质时使用麻薯自己的弹性标签栏，不创建无用的背景层。
                if (!settings.liquidGlass) return None
                // forceGlsl 只影响麻薯主体，Kyant 的按压镜片在 33+ 仍会创建 RuntimeShader。
                if (!mochiShaders || sdk < 29) return CompatGlass
                if (sdk < 33) return MochiGlsl
                return if (settings.disableAgsl) CompatGlass else MochiAgsl
            }
            return when {
                settings.liquidGlass && (settings.disableAgsl || sdk < 33) -> CompatGlass
                settings.liquidGlass -> LiquidGlass
                sdk >= 33 -> Blur
                else -> None
            }
        }
    }
}

/** 每次只录制一份 Pager；不把底栏、子页面或弹窗录进自己的背景。 */
internal class BottomBarLayers(
    val mode: FloatingBottomBarMode,
    val pageModifier: Modifier = Modifier,
    val backdrop: Backdrop? = null,
    val compat: CompatGlassSource? = null,
    val mochi: MochiBackdrop? = null,
)

@Composable
internal fun rememberBottomBarLayers(
    settings: AppSettings,
    surface: Color,
    pagerPosition: (() -> Float)? = null,
): BottomBarLayers {
    val sdk = Build.VERSION.SDK_INT
    // 只在确实需要时查询 EGL 能力；旧系统的 shaders 包含 ES3 实际可用性检查。
    val canUseMochi = settings.designStyle == DesignStyle.MOCHI && settings.showPaginator &&
        settings.liquidGlass && sdk >= 29 && (sdk < 33 || !settings.disableAgsl) &&
        LocalView.current.isHardwareAccelerated && MochiGraphics.shaders
    val mode = FloatingBottomBarMode.resolve(settings, sdk, canUseMochi)
    return when (mode) {
        FloatingBottomBarMode.MochiAgsl, FloatingBottomBarMode.MochiGlsl -> {
            // 全局设备策略，仅影响 29–32 的玻璃材质。其他控件不启用玻璃材质，
            // 不随单个页面/窗口的进出反复改写进程级开关。
            if (mode == FloatingBottomBarMode.MochiGlsl && !MochiGraphics.legacyFullLiquidGlass) {
                SideEffect { MochiGraphics.legacyFullLiquidGlass = true }
            }
            val source = rememberMochiBackdrop(surface)
            BottomBarLayers(mode, Modifier.mochiBackdropSource(source), mochi = source)
        }
        FloatingBottomBarMode.CompatGlass -> {
            val source = rememberCompatGlassSource()
            BottomBarLayers(mode, source.capture(surface, pagerPosition), compat = source)
        }
        FloatingBottomBarMode.LiquidGlass, FloatingBottomBarMode.Blur -> {
            val source = rememberLayerBackdrop { drawRect(surface); drawContent() }
            BottomBarLayers(mode, Modifier.layerBackdrop(source), backdrop = source)
        }
        FloatingBottomBarMode.None -> BottomBarLayers(mode)
    }
}
