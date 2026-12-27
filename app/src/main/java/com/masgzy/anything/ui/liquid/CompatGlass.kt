package com.masgzy.anything.ui.liquid

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

@Composable
internal fun rememberCompatGlassSource(): CompatGlassSource {
    val page = rememberGraphicsLayer()
    return remember(page) { CompatGlassSource(page) }
}

/** API 24+：只共享页面的绘制指令，不截屏、不回读像素，也不把底栏自身录进去。 */
internal class CompatGlassSource(private val page: GraphicsLayer) {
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

    fun glass(tint: Color, dark: Boolean): Modifier = Modifier
        .onGloballyPositioned { barOrigin = it.positionInRoot() }
        .clip(CircleShape)
        .border(1.dp, glassRim(dark), CircleShape)
        .drawWithCache {
            val origin = barOrigin - pageOrigin
            val bounds = Rect(Offset.Zero, size)
            // 只为胶囊区域分配离屏层。逐级减半再放大，利用双线性过滤近似低通模糊。
            // Offscreen 阻止渲染器合并缩放，避免直接重放出锐利的背景文字。
            val w = ceil(size.width / 4.dp.toPx()).toInt().coerceAtLeast(1)
            val h = ceil(size.height / 4.dp.toPx()).toInt().coerceAtLeast(1)
            val levels = listOf(4, 2, 1).map { factor ->
                obtainGraphicsLayer().apply {
                    compositingStrategy = CompositingStrategy.Offscreen
                    clip = true
                } to IntSize(w * factor, h * factor)
            }
            // 从边缘向内逐渐减小折射位移。各圈使用同一份模糊纹理，中心保持原比例。
            val bands = List(7) { index ->
                val t = index / 6f
                val inset = bounds.height * 0.21f * t
                val area = bounds.deflate(inset)
                val mask = Path().apply { addRoundRect(RoundRect(area, CornerRadius(area.height / 2))) }
                val bend = bounds.height * 0.14f * (1f - t) * (1f - t)
                mask to bend
            }
            val sheen = Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (dark) 0.14f else 0.32f),
                0.36f to Color.Transparent,
                0.88f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.08f),
            )
            onDrawBehind {
                levels.forEachIndexed { index, (layer, pixels) ->
                    // 各层可能在之后重放绘制指令，不能捕获循环中的可变引用。
                    val source = if (index == 0) page else levels[index - 1].first
                    layer.record(size = pixels) {
                        withTransform({
                            if (source === page) {
                                scale(pixels.width / bounds.width, pixels.height / bounds.height, Offset.Zero)
                                translate(-origin.x, -origin.y)
                            } else {
                                scale(0.5f, 0.5f, Offset.Zero)
                            }
                        }) { drawLayer(source) }
                    }
                }
                for ((mask, bend) in bands) {
                    clipPath(mask) {
                        withTransform({
                            translate(-bend, -bend)
                            scale((size.width + 2 * bend) / w, (size.height + 2 * bend) / h, Offset.Zero)
                        }) { drawLayer(levels.last().first) }
                    }
                }
                drawRect(tint.copy(alpha = if (dark) 0.52f else 0.46f))
                drawRect(sheen)
            }
        }
}

internal fun glassRim(dark: Boolean): Brush = Brush.linearGradient(
    0f to Color.White.copy(alpha = if (dark) 0.44f else 0.88f),
    0.4f to Color.White.copy(alpha = 0.12f),
    0.65f to Color.Black.copy(alpha = 0.06f),
    1f to Color.White.copy(alpha = if (dark) 0.28f else 0.68f),
)
