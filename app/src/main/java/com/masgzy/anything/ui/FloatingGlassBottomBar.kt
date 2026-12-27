// Vendored from NPatch (https://github.com/7723mod/NPatch), GPL-3.0 — see README 致谢。
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 NPatch contributors
// 原文件：manager/src/main/java/top/nkbe/npatch/ui/component/FloatingGlassBottomBar.kt
// 本地适配：MiuixTheme.colorScheme.* → MaterialTheme.colorScheme.*（M3 色板），
// miuix basic Icon/Text → material3 Icon/Text；另有独立的无 AGSL 兼容路径。
//
// Ported from WeKit ui/content/FloatingBottomBar.kt; see docs/UI_SOURCES.md.
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
//
// Adapted from compose-miuix-ui example (IosLiquidGlassNavigationBar)
package com.masgzy.anything.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.masgzy.anything.data.AppSettings
import com.masgzy.anything.ui.liquid.CompatGlassSource
import com.masgzy.anything.ui.liquid.glassRim
import com.masgzy.anything.ui.liquid.InnerShadow
import com.masgzy.anything.ui.liquid.innerShadow
import com.masgzy.anything.ui.liquid.lens
import com.masgzy.anything.ui.liquid.rememberCombinedBackdrop
import com.masgzy.anything.ui.liquid.vibrancy
import com.masgzy.anything.ui.animation.DampedDragAnimation
import com.masgzy.anything.ui.animation.InteractiveHighlight
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.sensor.DeviceTilt
import top.yukonga.miuix.kmp.blur.sensor.rememberDeviceTilt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

val LocalFloatingBottomBarContentColor = staticCompositionLocalOf { Color.Unspecified }
val LocalFloatingBottomBarTabScale = staticCompositionLocalOf { { 1f } }

@Immutable
class FloatingBottomBarColors(
    val containerColor: Color,
    val indicatorColor: Color,
    val contentColor: Color,
    val activeContentColor: Color
)

object FloatingBottomBarDefaults {
    @Composable
    fun colors(
        containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
        indicatorColor: Color = MaterialTheme.colorScheme.primary,
        contentColor: Color = MaterialTheme.colorScheme.onSurface,
        activeContentColor: Color = indicatorColor
    ): FloatingBottomBarColors = FloatingBottomBarColors(
        containerColor = containerColor,
        indicatorColor = indicatorColor,
        contentColor = contentColor,
        activeContentColor = activeContentColor
    )
}

internal enum class FloatingBottomBarMode(val usesAgsl: Boolean) {
    LiquidGlass(true),
    Blur(true),
    CompatGlass(false),
    None(false);

    companion object {
        fun resolve(settings: AppSettings, sdk: Int): FloatingBottomBarMode = when {
            !settings.showPaginator -> None
            settings.liquidGlass && (settings.disableAgsl || sdk < Build.VERSION_CODES.TIRAMISU) -> CompatGlass
            settings.liquidGlass -> LiquidGlass
            sdk >= Build.VERSION_CODES.TIRAMISU -> Blur
            else -> None
        }
    }
}

private fun indicatorSpecular(): Highlight = Highlight(
    width = 1.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.12f),
        innerBlurRadius = 2.0.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 1f,
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.4f,
        ),
        dualPeak = true,
    ),
)

private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f

@Composable
private fun rememberGravityRotatedHighlight(
    base: Highlight,
    tilt: State<DeviceTilt>?,
    extraDegrees: Float,
): State<Highlight> = remember(base, tilt, extraDegrees) {
    val radians = extraDegrees * PI / 180.0
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    derivedStateOf {
        val baseStyle = base.style as BloomStroke
        val currentTilt = tilt?.value ?: DeviceTilt.Zero
        val gx = currentTilt.gravityX
        val gy = currentTilt.gravityY
        val gMagSq = gx * gx + gy * gy
        val invMag = if (gMagSq > GRAVITY_DIR_THRESHOLD_SQ) 1f / sqrt(gMagSq) else 0f
        val lx = gx * invMag
        val ly = if (invMag > 0f) gy * invMag else -1f
        base.copy(
            style = baseStyle.copy(
                primaryLight = baseStyle.primaryLight.copy(
                    position = LightPosition(
                        x = LIGHT_REF_X + c * lx - s * ly,
                        y = LIGHT_REF_Y + s * lx + c * ly,
                        z = baseStyle.primaryLight.position.z,
                    ),
                ),
            ),
        )
    }
}

@Composable
internal fun <T> FloatingGlassBottomBar(
    items: List<T>,
    selectedIndex: () -> Int,
    onSelected: (index: Int) -> Unit,
    backdrop: Backdrop?,
    compatSource: CompatGlassSource?,
    modifier: Modifier = Modifier,
    mode: FloatingBottomBarMode = FloatingBottomBarMode.LiquidGlass,
    colors: FloatingBottomBarColors = FloatingBottomBarDefaults.colors(),
    iconContent: @Composable (item: T, index: Int, previewSelected: Boolean) -> Unit,
    labelContent: @Composable (item: T, index: Int) -> Unit,
    onSelectedTabTap: ((index: Int) -> Unit)? = null,
    onTabLongPress: ((index: Int) -> Boolean)? = null,
    liquidGlassBlurRadius: Dp = 4.dp,
    dynamicGravityHighlight: Boolean = true,
) {
    if (items.isEmpty()) return

    val isInDark = colors.containerColor.luminance() < 0.5f
    val pillShape = CircleShape
    val canUseAgsl = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val isLiquidGlassMode = canUseAgsl && mode == FloatingBottomBarMode.LiquidGlass
    val isBlurMode = canUseAgsl && mode == FloatingBottomBarMode.Blur
    val compat = compatSource?.takeIf { mode == FloatingBottomBarMode.CompatGlass }
    val isGlassTransparent = isLiquidGlassMode && liquidGlassBlurRadius <= 0.dp
    val containerColor =
        if (isGlassTransparent) Color.Transparent
        else if (isLiquidGlassMode) colors.containerColor.copy(0.4f)
        else colors.containerColor

    // The blurred/fallback pill samples only the page; the optical indicator also samples the tabs.
    val tabsBackdrop = if (isLiquidGlassMode) rememberLayerBackdrop() else null
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val tabsCount = items.size

    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }

    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx) {
        derivedStateOf {
            if (totalWidthPx == 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    var currentIndex by remember { mutableIntStateOf(selectedIndex()) }
    val selectedIndexUpdated by rememberUpdatedState(selectedIndex)
    val onSelectedUpdated by rememberUpdatedState(onSelected)
    val onSelectedTabTapUpdated by rememberUpdatedState(onSelectedTabTap)
    val onTabLongPressUpdated by rememberUpdatedState(onTabLongPress)

    val gestureIndices = remember { IntArray(2) }
    var dragPosition by remember { mutableFloatStateOf(0f) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }

    fun indexAt(positionX: Float): Int {
        if (tabWidthPx == 0f) return currentIndex
        val horizontalPaddingPx = with(density) { 4.dp.roundToPx() }
        val logicalX = if (isLtr) positionX else totalWidthPx - positionX
        return ((logicalX - horizontalPaddingPx) / tabWidthPx)
            .toInt()
            .fastCoerceIn(0, tabsCount - 1)
    }

    val dampedDragAnimation = remember(animationScope, tabsCount, density, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = currentIndex.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 78f / 56f,
            canDrag = { position ->
                position.x in 0f..totalWidthPx
            },
            onDragStarted = { position ->
                gestureIndices[0] = currentIndex
                gestureIndices[1] = indexAt(position.x)
                dragPosition = gestureIndices[1].toFloat()
                dragOffsetPx = 0f
                updateValue(dragPosition)
            },
            onDragStopped = {
                val targetIndex = dragPosition.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                if (currentIndex != targetIndex) {
                    currentIndex = targetIndex
                    onSelectedUpdated(targetIndex)
                }
                updateValue(targetIndex.toFloat())
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDragCancelled = {
                updateValue(currentIndex.toFloat())
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0f && dragAmount.x != 0f) {
                    // Track the gesture independently of the spring's asynchronous target updates.
                    val delta = dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f
                    dragPosition = (dragPosition + delta).fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    updateValue(dragPosition)
                    dragOffsetPx += dragAmount.x
                    val newOffset = dragOffsetPx
                    animationScope.launch {
                        offsetAnimation.snapTo(newOffset)
                    }
                }
            },
            onTap = {
                if (gestureIndices[1] == gestureIndices[0]) {
                    onSelectedTabTapUpdated?.invoke(gestureIndices[1])
                }
            },
            onLongPress = {
                onTabLongPressUpdated?.invoke(gestureIndices[1]) == true
            }
        )
    }

    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { selectedIndexUpdated() }.collectLatest { index ->
            if (currentIndex != index) {
                currentIndex = index
                dampedDragAnimation.animateToValue(index.toFloat())
            }
        }
    }

    val activateTab = remember(dampedDragAnimation) {
        { index: Int ->
            if (currentIndex != index) {
                currentIndex = index
                onSelectedUpdated(index)
            }
            dampedDragAnimation.animateToValue(index.toFloat())
        }
    }

    val previewIndex by remember(dampedDragAnimation) {
        derivedStateOf {
            dampedDragAnimation.targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
        }
    }

    val tabsContent: @Composable RowScope.(interactive: Boolean) -> Unit = { interactive ->
        val scale = LocalFloatingBottomBarTabScale.current
        val contentColor = LocalFloatingBottomBarContentColor.current
        items.forEachIndexed { index, item ->
            // Copies drawn for the indicator are visual only: no focus or TalkBack targets.
            val tabInteraction = if (interactive) {
                Modifier
                    .semantics(mergeDescendants = true) {
                        selected = index == currentIndex
                        role = Role.Tab
                        onClick {
                            activateTab(index)
                            true
                        }
                    }
                    .onKeyEvent { event ->
                        val isActivationKey = event.key == Key.Enter ||
                            event.key == Key.NumPadEnter ||
                            event.key == Key.Spacebar
                        if (isActivationKey) {
                            if (event.type == KeyEventType.KeyUp) activateTab(index)
                            true
                        } else {
                            false
                        }
                    }
                    .focusable()
            } else {
                Modifier
            }
            Column(
                modifier = Modifier
                    .defaultMinSize(minWidth = 76.dp)
                    .then(tabInteraction)
                    .fillMaxHeight()
                    .weight(1f)
                    .graphicsLayer {
                        val itemScale = scale()
                        scaleX = itemScale
                        scaleY = itemScale
                    },
                verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides contentColor,
                ) {
                    iconContent(item, index, index == previewIndex)
                    labelContent(item, index)
                }
            }
        }
    }

    val interactiveHighlight =
        if (isLiquidGlassMode) {
            remember(animationScope, dampedDragAnimation, isLtr) {
                InteractiveHighlight(
                    animationScope = animationScope,
                    position = { size, _ ->
                        Offset(
                            if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset
                            else size.width - (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset,
                            size.height / 2f
                        )
                    }
                )
            }
        } else {
            null
        }

    // Resolve tilt in the draw phase instead of recomposing the tab tree on every sensor update.
    val tilt = if (isLiquidGlassMode && dynamicGravityHighlight) rememberDeviceTilt() else null
    val iosIndicatorSpecular = if (isLiquidGlassMode) remember { indicatorSpecular() } else null
    val baseHighlight = if (iosIndicatorSpecular != null) {
        rememberGravityRotatedHighlight(iosIndicatorSpecular, tilt, extraDegrees = -45f)
    } else null
    val pillHighlight = if (iosIndicatorSpecular != null) {
        rememberGravityRotatedHighlight(iosIndicatorSpecular, tilt, extraDegrees = 90f)
    } else null
    val combinedBackdrop = if (backdrop != null && tabsBackdrop != null) {
        rememberCombinedBackdrop(backdrop, tabsBackdrop)
    } else null

    Box(
        modifier = modifier.width(IntrinsicSize.Min),
        contentAlignment = Alignment.CenterStart
    ) {
        CompositionLocalProvider(LocalFloatingBottomBarContentColor provides colors.contentColor) {
            Row(
                Modifier
                    .onSizeChanged { size ->
                        totalWidthPx = size.width.toFloat()
                        val contentWidthPx = totalWidthPx - with(density) { 4.dp.roundToPx() * 2 }
                        tabWidthPx = (contentWidthPx / tabsCount).coerceAtLeast(0f)
                    }
                    .selectableGroup()
                    .graphicsLayer { translationX = panelOffset }
                    .dropShadow(
                        shape = pillShape,
                        shadow = Shadow(
                            radius = 10.dp,
                            color = Color.Black,
                            alpha = if (isInDark) 0.2f else 0.1f,
                        ),
                    )
                    .then(
                        if (compat != null) {
                            compat.glass(containerColor, isInDark)
                        } else if (isLiquidGlassMode) {
                            Modifier.drawBackdrop(
                                backdrop = backdrop,
                                shape = { pillShape },
                                effects = {
                                    if (!isGlassTransparent) {
                                        vibrancy()
                                        blur(liquidGlassBlurRadius.toPx(), liquidGlassBlurRadius.toPx())
                                        lens(
                                            refractionHeight = 24.dp.toPx(),
                                            refractionAmount = 24.dp.toPx(),
                                        )
                                    }
                                },
                                highlight = { baseHighlight?.value?.copy(alpha = 0.75f) },
                                layerBlock = {
                                    val width = size.width.coerceAtLeast(1f)
                                    val s = lerp(1f, 1f + 16.dp.toPx() / width, dampedDragAnimation.pressProgress)
                                    scaleX = s
                                    scaleY = s
                                },
                                onDrawSurface = { drawRect(containerColor) },
                            )
                        } else if (isBlurMode) {
                            Modifier.drawBackdrop(
                                backdrop = backdrop,
                                shape = { pillShape },
                                effects = {
                                    blur(25.dp.toPx(), 25.dp.toPx())
                                },
                                onDrawSurface = {
                                    drawRect(containerColor.copy(alpha = 0.65f))
                                },
                            )
                        } else {
                            Modifier.background(containerColor, pillShape)
                        }
                    )
                    .then(
                        if (isLiquidGlassMode && interactiveHighlight != null) {
                            interactiveHighlight.modifier.then(interactiveHighlight.gestureModifier)
                        } else {
                            Modifier
                        }
                    )
                    .then(dampedDragAnimation.modifier)
                    .height(64.dp)
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { tabsContent(true) }
        }

        if (backdrop != null && tabsBackdrop != null) {
            CompositionLocalProvider(
                LocalFloatingBottomBarTabScale provides {
                    lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
                },
                LocalFloatingBottomBarContentColor provides colors.activeContentColor
            ) {
                Row(
                    Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .graphicsLayer { translationX = panelOffset }
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                if (!isGlassTransparent) {
                                    vibrancy()
                                    blur(liquidGlassBlurRadius.toPx(), liquidGlassBlurRadius.toPx())
                                    lens(
                                        refractionHeight = 24.dp.toPx(),
                                        refractionAmount = 24.dp.toPx(),
                                    )
                                }
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                        .then(interactiveHighlight?.modifier ?: Modifier)
                        .height(56.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabsContent(false)
                }
            }
        }

        if (tabWidthPx > 0f) {
            val tabWidthDp = with(density) { tabWidthPx.toDp() }
            if (isLiquidGlassMode && combinedBackdrop != null) {
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                        }
                        .drawBackdrop(
                            backdrop = combinedBackdrop,
                            shape = { pillShape },
                            effects = {
                                if (!isGlassTransparent) {
                                    val progress = dampedDragAnimation.pressProgress
                                    lens(
                                        refractionHeight = 10.dp.toPx() * progress,
                                        refractionAmount = 14.dp.toPx() * progress,
                                        depthEffect = true,
                                        chromaticAberration = 0.5f,
                                    )
                                }
                            },
                            highlight = { pillHighlight?.value?.copy(alpha = dampedDragAnimation.pressProgress) },
                            layerBlock = {
                                scaleX = dampedDragAnimation.scaleX
                                scaleY = dampedDragAnimation.scaleY
                                val velocity = dampedDragAnimation.velocity / 10f
                                scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                            },
                            onDrawSurface = {
                                if (!isGlassTransparent) {
                                    val progress = dampedDragAnimation.pressProgress
                                    drawRect(
                                        color = if (!isInDark) Color.Black.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.1f),
                                        alpha = 1f - progress,
                                    )
                                    drawRect(Color.Black.copy(alpha = 0.03f * progress))
                                }
                            },
                        )
                        .innerShadow(shape = pillShape) {
                            InnerShadow(
                                radius = 8.dp * dampedDragAnimation.pressProgress,
                                color = Color.Black.copy(alpha = 0.15f),
                                alpha = dampedDragAnimation.pressProgress,
                            )
                        }
                        .height(56.dp)
                        .width(tabWidthDp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                            if (compat != null) {
                                scaleX = lerp(1f, 1.10f, dampedDragAnimation.pressProgress)
                                scaleY = lerp(1f, 1.12f, dampedDragAnimation.pressProgress)
                            }
                        }
                        .clip(pillShape)
                        .then(if (compat != null) Modifier.border(1.dp, glassRim(isInDark), pillShape) else Modifier)
                        .background(colors.indicatorColor.copy(alpha = 0.15f), pillShape)
                        .height(56.dp)
                        .width(tabWidthDp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    CompositionLocalProvider(LocalFloatingBottomBarContentColor provides colors.activeContentColor) {
                        Row(
                            Modifier
                                .clearAndSetSemantics {}
                                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                .requiredWidth(with(density) { (tabWidthPx * tabsCount).toDp() })
                                .height(56.dp)
                                .graphicsLayer {
                                    val progressOffset = dampedDragAnimation.value * tabWidthPx
                                    translationX = if (isLtr) -progressOffset else progressOffset
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) { tabsContent(false) }
                    }
                }
            }
        }
    }
}

// Compatibility item components
@Composable
fun RowScope.FloatingGlassBottomBarItem(
    onClick: () -> Unit,
    selected: Boolean = false,
    label: String = "",
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val scale = LocalFloatingBottomBarTabScale.current
    Column(
        modifier
            .defaultMinSize(minWidth = 76.dp)
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Tab,
                onClick = onClick
            )
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
            },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content
    )
}

@Composable
fun FloatingGlassBottomBarIcon(
    painter: androidx.compose.ui.graphics.painter.Painter,
    contentDescription: String?,
    selected: Boolean = false,
) {
    val localColor = LocalFloatingBottomBarContentColor.current
    val tint = if (localColor != Color.Unspecified) {
        localColor
    } else if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(
        painter = painter,
        contentDescription = contentDescription,
        tint = tint
    )
}

@Composable
fun FloatingGlassBottomBarIcon(
    selected: Boolean = false,
    selectedIcon: androidx.compose.ui.graphics.painter.Painter,
    unselectedIcon: androidx.compose.ui.graphics.painter.Painter,
) {
    val localColor = LocalFloatingBottomBarContentColor.current
    val tint = if (localColor != Color.Unspecified) {
        localColor
    } else if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(
        painter = if (selected) selectedIcon else unselectedIcon,
        contentDescription = null,
        tint = tint
    )
}

@Composable
fun FloatingGlassBottomBarLabel(
    label: String,
    selected: Boolean = false,
) {
    val localColor = LocalFloatingBottomBarContentColor.current
    val textColor = if (localColor != Color.Unspecified) {
        localColor
    } else if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = label,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = textColor,
        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
        maxLines = 1,
        softWrap = false,
        overflow = androidx.compose.ui.text.style.TextOverflow.Visible
    )
}
