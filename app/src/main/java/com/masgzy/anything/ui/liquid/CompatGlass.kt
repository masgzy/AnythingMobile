package com.masgzy.anything.ui.liquid

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.masgzy.anything.ui.animation.DampedDragAnimation
import kotlin.math.atan2
import kotlin.math.ceil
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
    private var pageRevision by mutableIntStateOf(0)
    private var captureNode: CaptureNode? = null

    private val scrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // Lazily placed/search results can scroll inside their own layers. Invalidate only
            // the capture layer; the connection observes scrolling without consuming it.
            if (consumed != Offset.Zero) captureNode?.invalidateDraw()
            return Offset.Zero
        }
    }

    fun capture(tint: Color, pagerPosition: (() -> Float)? = null): Modifier = Modifier
        .onGloballyPositioned { pageOrigin = it.positionInRoot() }
        .nestedScroll(scrollConnection)
        // Separate producer from both consumers so a glass redraw can't recapture the Pager.
        .graphicsLayer()
        .then(CaptureElement(this, tint, pagerPosition))

    private data class CaptureElement(
        val source: CompatGlassSource,
        val tint: Color,
        val pagerPosition: (() -> Float)?,
    ) : ModifierNodeElement<CaptureNode>() {
        override fun create() = CaptureNode(source, tint, pagerPosition)

        override fun update(node: CaptureNode) = node.update(source, tint, pagerPosition)
    }

    private class CaptureNode(
        private var source: CompatGlassSource,
        private var tint: Color,
        private var pagerPosition: (() -> Float)?,
    ) : Modifier.Node(), DrawModifierNode {
        override fun onAttach() { source.captureNode = this }

        override fun onDetach() {
            if (source.captureNode === this) source.captureNode = null
        }

        fun update(source: CompatGlassSource, tint: Color, pagerPosition: (() -> Float)?) {
            if (this.source !== source) {
                onDetach()
                this.source = source
                if (isAttached) onAttach()
            }
            this.tint = tint
            this.pagerPosition = pagerPosition
        }

        override fun ContentDrawScope.draw() {
            // Programmatic Pager animations don't necessarily send nested scroll callbacks.
            pagerPosition?.invoke()
            val captured = source.page
            captured.record {
                drawRect(tint)
                this@draw.drawContent()
            }
            drawLayer(captured)
            // The nested RenderNode updating does not by itself invalidate the sibling's
            // offscreen result on some old HWUI drivers. Explicitly invalidate its draw.
            Snapshot.withoutReadObservation { source.pageRevision++ }
        }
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
            // Keep the final 2 dp sampling step, but filter straight into that layer instead
            // of taking a second, four-times-larger offscreen pass first.
            val w = ceil(size.width / 2.dp.toPx()).toInt().coerceAtLeast(1)
            val h = ceil(size.height / 2.dp.toPx()).toInt().coerceAtLeast(1)
            val sample = obtainGraphicsLayer().apply {
                compositingStrategy = CompositingStrategy.Offscreen
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f) })
                clip = true
            }
            val bounds = size
            val bands = lensBands(bounds, 24.dp.toPx(), 24.dp.toPx(), 12)
            val mask = capsule(bounds)
            val glint = Glint(bounds, 2.dp.toPx())
            val spotRadius = bounds.height * 1.2f
            val spotlight = Brush.radialGradient(
                0f to Color.White.copy(alpha = 0.12f),
                0.5f to Color.White.copy(alpha = 0.12f),
                1f to Color.Transparent, center = Offset.Zero, radius = spotRadius,
            )
            var sampledRevision = Int.MIN_VALUE
            var sampledOrigin = Offset.Unspecified
            var sampledScale = Float.NaN
            var recordedPress = Float.NaN
            var recordedSpotX = Float.NaN
            onDrawBehind {
                val origin = barOrigin - pageOrigin
                val scale = motion?.baseScale(bounds.width, density) ?: 1f
                val revision = pageRevision
                val refreshSample = revision != sampledRevision || origin != sampledOrigin || scale != sampledScale
                if (refreshSample) {
                    sample.record(size = IntSize(w, h)) {
                        scale(size.width / bounds.width, size.height / bounds.height, Offset.Zero) {
                            // 抵消按压放大，背景始终锚定在页面上。
                            scale(1f / scale, pivot = bounds.center) {
                                translate(-origin.x, -origin.y) { drawLayer(page) }
                            }
                        }
                    }
                    sampledRevision = revision
                    sampledOrigin = origin
                    sampledScale = scale
                }
                val press = motion?.press ?: 0f
                val spotX = if (motion != null && press > 0f) motion.centerX(bounds.width) else 0f
                // A change in gravity only redraws the edge glint, not the page or lens.
                if (refreshSample || press != recordedPress || spotX != recordedSpotX) {
                    surface.record {
                        clipPath(mask) {
                            drawLens(sample, bands, 1f)
                            drawRect(tint.copy(alpha = if (dark) 0.36f else 0.32f))
                            if (press > 0f) {
                                drawRect(Color.White.copy(alpha = 0.06f * press))
                                translate(spotX, bounds.center.y) {
                                    drawCircle(spotlight, radius = spotRadius, center = Offset.Zero, alpha = press)
                                }
                            }
                        }
                    }
                    recordedPress = press
                    recordedSpotX = spotX
                }
                drawLayer(surface)
                glint.draw(this, motion?.lightDirection(false) ?: Offset(-0.707f, -0.707f), 0.75f)
            }
        }

    /** 先合成页面、底片和高亮标签，再折射。镜片变大并不等于整体放大标签。 */
    fun indicator(motion: GlassMotion, dark: Boolean): Modifier = Modifier.clip(CircleShape).drawWithCache {
        val combined = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        val bands = lensBands(size, 10.dp.toPx(), 14.dp.toPx(), 7)
        val shade = Brush.verticalGradient(listOf(Color.Black.copy(0.15f), Color.Transparent), endY = 8.dp.toPx())
        val glint = Glint(size, 2.dp.toPx())
        onDrawWithContent {
            // The indicator occupies another retained layer; refresh it on page changes too.
            val revision = pageRevision
            if (revision == 0 || surface.size.width == 0) {
                drawContent()
                return@onDrawWithContent
            }
            val width = surface.size.width.toFloat()
            val height = surface.size.height.toFloat()
            val position = Offset(motion.centerX(width), height / 2f)
            val origin = barOrigin - pageOrigin
            val baseScale = motion.baseScale(width, density)
            val progress = motion.press
            fun DrawScope.drawIndicatorLayers() {
                // 放大后的镜片会超出底栏，上下露出的区域直接取页面，而不是透明填充。
                translate(center.x - position.x, center.y - position.y) {
                    translate(-origin.x, -origin.y) { drawLayer(page) }
                    scale(baseScale, pivot = Offset(width / 2f, height / 2f)) { drawLayer(surface) }
                }
                this@onDrawWithContent.drawContent()
            }
            val scaleX = motion.scaleX
            val scaleY = motion.scaleY
            if (progress == 0f && scaleX == 1f && scaleY == 1f) {
                // No refraction at rest. Replay directly under the capsule clip.
                drawIndicatorLayers()
            } else {
                combined.record {
                    scale(1f / scaleX, 1f / scaleY) { drawIndicatorLayers() }
                }
                drawLens(combined, bands, progress)
            }
            drawRect(if (dark) Color.White else Color.Black, alpha = 0.1f * (1f - progress))
            if (progress > 0f) {
                drawRect(Color.Black, alpha = 0.03f * progress)
                drawRect(shade, alpha = progress)
                glint.draw(this, motion.lightDirection(true), progress)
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

private class Glint(private val size: Size, strokeWidth: Float) {
    private val stroke = Stroke(strokeWidth)
    private val radius = CornerRadius(size.height / 2f)
    private var lastDirection = Offset.Unspecified
    private var brush: Brush? = null

    fun draw(scope: DrawScope, direction: Offset, alpha: Float) = with(scope) {
        if (direction != lastDirection) {
            val reach = (kotlin.math.abs(direction.x) * (size.width - size.height) + size.height) / 2f
            brush = Brush.linearGradient(
                0f to Color.White.copy(0.93f), 0.24f to Color.White.copy(0.12f),
                0.76f to Color.White.copy(0.08f), 1f to Color.White.copy(0.64f),
                start = size.center + direction * reach, end = size.center - direction * reach,
            )
            lastDirection = direction
        }
        brush?.let { drawRoundRect(it, cornerRadius = radius, alpha = alpha, style = stroke) }
    }
}
