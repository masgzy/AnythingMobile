package com.masgzy.anything.ui.liquid

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.masgzy.anything.ui.animation.DampedDragAnimation
import kotlin.math.ceil
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import top.yukonga.miuix.kmp.blur.sensor.DeviceTilt

/** 两套玻璃只在绘制阶段读取同一条弹簧曲线，包括快速切页的横向拉伸和纵向收缩。 */
internal class GlassMotion(
    private val drag: DampedDragAnimation,
    private val tilt: State<DeviceTilt>?,
    private val ltr: Boolean,
    private val tabWidth: () -> Float,
) {
    val press get() = drag.pressProgress
    val scaleX get() = drag.scaleX / (1f - (drag.velocity / 10f * 0.75f).coerceIn(-0.2f, 0.2f))
    val scaleY get() = drag.scaleY * (1f - (drag.velocity / 10f * 0.25f).coerceIn(-0.2f, 0.2f))
    fun baseScale(width: Float, density: Float) = 1f + 16f * density / width.coerceAtLeast(1f) * press

    fun centerX(width: Float): Float {
        val x = width / 2f + (drag.value - drag.valueRange.endInclusive / 2f) * tabWidth()
        return if (ltr) x else width - x
    }

    // 传感器会持续回调；仅当重力方向跨过 3° 时才让绘制层失效。
    private val light by derivedStateOf(structuralEqualityPolicy()) {
        val sample = tilt?.value
        val g = Offset(sample?.gravityX ?: 0f, sample?.gravityY ?: 0f)
        if (g.getDistanceSquared() > 0.01f) {
            val step = (Math.PI / 60).toFloat()
            val angle = round(atan2(g.y, g.x) / step) * step
            Offset(cos(angle), sin(angle))
        } else Offset(0f, -1f)
    }

    fun lightDirection(indicator: Boolean): Offset = if (indicator) Offset(-light.y, light.x)
        else Offset(light.x + light.y, light.y - light.x) * 0.707107f
}

@Composable
internal fun rememberCompatGlassSource(): CompatGlassSource {
    val page = rememberGraphicsLayer()
    val surface = rememberGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    return remember(page, surface) { CompatGlassSource(page, surface) }
}

/** 只共享页面和玻璃底片的绘制指令；底片不含普通标签，选中镜片内不会叠出两套文字。 */
internal class CompatGlassSource(private val page: GraphicsLayer, private val surface: GraphicsLayer) {
    private var pageOrigin by mutableStateOf(Offset.Zero)
    private var barOrigin by mutableStateOf(Offset.Zero)

    fun capture(surface: Color): Modifier = Modifier
        .onGloballyPositioned { pageOrigin = it.positionInRoot() }
        .drawWithContent {
            page.record {
                drawRect(surface)
                this@drawWithContent.drawContent()
            }
            drawLayer(page)
        }

    fun glass(
        tint: Color,
        dark: Boolean,
        motion: GlassMotion? = null,
        transform: GraphicsLayerScope.() -> Unit = {},
    ): Modifier = Modifier
        .onGloballyPositioned { barOrigin = it.positionInRoot() }
        .graphicsLayer(transform)
        .clip(CircleShape)
        .drawWithCache {
            // 更细的取样间距保留背景轮廓。离屏层只覆盖胶囊，避免读取整张屏幕。
            val w = ceil(size.width / 2.dp.toPx()).toInt().coerceAtLeast(1)
            val h = ceil(size.height / 2.dp.toPx()).toInt().coerceAtLeast(1)
            val sample = obtainGraphicsLayer().apply {
                compositingStrategy = CompositingStrategy.Offscreen
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f) })
                clip = true
            }
            val soft = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
            val bounds = size
            val bands = lensBands(bounds, 24.dp.toPx(), 24.dp.toPx(), 12)
            val mask = capsule(bounds)
            onDrawBehind {
                val origin = barOrigin - pageOrigin
                val scale = motion?.baseScale(bounds.width, density) ?: 1f
                sample.record(size = IntSize(2 * w, 2 * h)) {
                    scale(size.width / bounds.width, size.height / bounds.height, Offset.Zero) {
                        // 抵消按压放大，背景始终锚定在页面上。
                        scale(1f / scale, pivot = bounds.center) {
                            translate(-origin.x, -origin.y) { drawLayer(page) }
                        }
                    }
                }
                soft.record(size = IntSize(w, h)) {
                    scale(0.5f, pivot = Offset.Zero) { drawLayer(sample) }
                }
                surface.record {
                    clipPath(mask) {
                        drawLens(soft, bands, 1f)
                        drawRect(tint.copy(alpha = if (dark) 0.36f else 0.32f))
                        if (motion != null && motion.press > 0f) {
                            val spot = Offset(motion.centerX(size.width), center.y)
                            drawRect(Color.White.copy(alpha = 0.06f * motion.press))
                            drawRect(Brush.radialGradient(
                                0f to Color.White.copy(alpha = 0.12f * motion.press),
                                0.5f to Color.White.copy(alpha = 0.12f * motion.press),
                                1f to Color.Transparent, center = spot, radius = size.height * 1.2f,
                            ))
                        }
                    }
                }
                drawLayer(surface)
                drawGlint(motion?.lightDirection(false) ?: Offset(-0.707f, -0.707f), 0.75f)
            }
        }

    /** 先合成页面、底片和高亮标签，再折射。镜片变大并不等于整体放大标签。 */
    fun indicator(motion: GlassMotion, dark: Boolean): Modifier = Modifier.clip(CircleShape).drawWithCache {
        val combined = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        val bands = lensBands(size, 10.dp.toPx(), 14.dp.toPx(), 7)
        val shade = Brush.verticalGradient(listOf(Color.Black.copy(0.15f), Color.Transparent), endY = 8.dp.toPx())
        onDrawWithContent {
            val width = surface.size.width.toFloat()
            val height = surface.size.height.toFloat()
            val position = Offset(motion.centerX(width), height / 2f)
            val origin = barOrigin - pageOrigin
            val baseScale = motion.baseScale(width, density)
            val progress = motion.press
            combined.record {
                scale(1f / motion.scaleX, 1f / motion.scaleY) {
                    // 放大后的镜片会超出底栏，上下露出的区域直接取页面，而不是透明填充。
                    translate(center.x - position.x, center.y - position.y) {
                        translate(-origin.x, -origin.y) { drawLayer(page) }
                        scale(baseScale, pivot = Offset(width / 2f, height / 2f)) { drawLayer(surface) }
                    }
                    this@onDrawWithContent.drawContent()
                }
            }
            drawLens(combined, bands, progress)
            drawRect(if (dark) Color.White else Color.Black, alpha = 0.1f * (1f - progress))
            if (progress > 0f) {
                drawRect(Color.Black, alpha = 0.03f * progress)
                drawRect(shade, alpha = progress)
                drawGlint(motion.lightDirection(true), progress)
            }
        }
    }
}

private fun capsule(size: Size, inset: Float = 0f) = Path().apply {
    val rect = Rect(Offset.Zero, size).deflate(inset)
    addRoundRect(RoundRect(rect, CornerRadius(rect.height / 2f)))
}

private data class Band(val mask: Path, val bend: Float)

// 与 Lens.kt 的 circleMap 相同：靠近边缘时位移陡增，中心不变形。
private fun lensBands(size: Size, depth: Float, amount: Float, count: Int) = List(count + 1) { i ->
    val t = i.toFloat() / count
    val inset = t * t
    val x = 1f - inset
    Band(capsule(size, depth * inset), amount * (1f - sqrt(1f - x * x)))
}

private fun DrawScope.drawLens(source: GraphicsLayer, bands: List<Band>, progress: Float) {
    if (progress == 0f) {
        drawLayer(source)
        return
    }
    for ((mask, bend) in bands) {
        val displacement = bend * progress
        clipPath(mask) {
            translate(-displacement, -displacement) {
                scale((size.width + 2 * displacement) / source.size.width,
                    (size.height + 2 * displacement) / source.size.height, Offset.Zero) { drawLayer(source) }
            }
        }
    }
}

private fun DrawScope.drawGlint(direction: Offset, alpha: Float) {
    val reach = (kotlin.math.abs(direction.x) * (size.width - size.height) + size.height) / 2f
    val brush = Brush.linearGradient(
        0f to Color.White.copy(0.93f), 0.24f to Color.White.copy(0.12f),
        0.76f to Color.White.copy(0.08f), 1f to Color.White.copy(0.64f),
        start = center + direction * reach, end = center - direction * reach,
    )
    drawRoundRect(brush, cornerRadius = CornerRadius(size.height / 2f), alpha = alpha, style = Stroke(2.dp.toPx()))
}
