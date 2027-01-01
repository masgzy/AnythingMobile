package com.masgzy.anything

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import com.masgzy.anything.ui.FloatingBottomBarMode
import com.masgzy.anything.ui.FloatingGlassBottomBar
import com.masgzy.anything.ui.FloatingGlassBottomBarLabel
import com.masgzy.anything.ui.liquid.rememberCompatGlassSource
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CompatGlassTest {
    @get:Rule val rule = createAndroidComposeRule<DiagActivity>()

    @Test
    fun longPressDragPreviewsUntilReleaseAndTapSwitchesBack() {
        val selected = mutableStateOf(0)
        val changes = mutableListOf<Int>()
        rule.setContent {
            val source = rememberCompatGlassSource()
            Box(Modifier.size(280.dp, 128.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().then(source.capture(Color.LightGray)))
                FloatingGlassBottomBar(
                    items = listOf("搜索", "目录", "设置"),
                    modifier = Modifier.testTag("bar"),
                    selectedIndex = { selected.value },
                    onSelected = { selected.value = it; changes.add(it) },
                    mode = FloatingBottomBarMode.CompatGlass,
                    backdrop = null,
                    compatSource = source,
                    iconContent = { _, _, _ -> },
                    labelContent = { item, _ -> FloatingGlassBottomBarLabel(item) },
                )
            }
        }
        val bar = rule.onNodeWithTag("bar")
        bar.performTouchInput { down(Offset(width * 0.18f, center.y)) }
        rule.mainClock.advanceTimeBy(800L)
        bar.performTouchInput { moveTo(Offset(width * 0.82f, center.y)) }
        rule.runOnIdle { assertTrue(changes.isEmpty()) }
        bar.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(2), changes) }
        bar.performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(listOf(2, 1), changes) }
    }

    @Test
    @SdkSuppress(minSdkVersion = 26) // captureToImage 使用 PixelCopy
    fun glassReplaysOnlyThePageAndFollowsItsDrawUpdates() {
        val ink = mutableStateOf(Color.Red)
        rule.setContent {
            val source = rememberCompatGlassSource()
            Box(Modifier.size(256.dp, 160.dp), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.matchParentSize().then(source.capture(Color.White))) {
                    Box(Modifier.align(Alignment.BottomCenter).size(200.dp, 64.dp).drawBehind { drawRect(ink.value) })
                }
                // 隔开物理背景，单纯半透明覆盖或错误的页面坐标都无法通过断言。
                Box(Modifier.matchParentSize().background(Color.Black))
                Box(Modifier.size(200.dp, 64.dp).testTag("glass").then(source.glass(Color.White, false)))
            }
        }
        assertGlassColor(Color.Red)
        rule.runOnIdle { ink.value = Color.Blue }
        assertGlassColor(Color.Blue)
    }

    @Test
    @SdkSuppress(minSdkVersion = 26)
    fun scrollingASeparatePageLayerRefreshesGlassWithoutDraggingTheBar() {
        rule.setContent {
            val source = rememberCompatGlassSource()
            Box(Modifier.size(256.dp, 160.dp), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.matchParentSize().then(source.capture(Color.White))) {
                    Column(Modifier.matchParentSize().testTag("scroll").graphicsLayer()
                        .verticalScroll(rememberScrollState())) {
                        Box(Modifier.fillMaxWidth().size(height = 160.dp, width = 256.dp).background(Color.Red))
                        Box(Modifier.fillMaxWidth().size(height = 160.dp, width = 256.dp).background(Color.Blue))
                    }
                }
                // Keep touches off the bar and measure only pixels replayed by the glass.
                Box(Modifier.matchParentSize().background(Color.Black))
                Box(Modifier.size(200.dp, 64.dp).testTag("glass").then(source.glass(Color.White, false)))
            }
        }
        assertGlassColor(Color.Red)
        rule.onNodeWithTag("scroll").performTouchInput { swipeUp() }
        assertGlassColor(Color.Blue)
    }

    @Test
    @SdkSuppress(minSdkVersion = 26)
    fun animatedPagerSwitchRefreshesGlassWithoutDraggingTheBar() {
        lateinit var switchPage: () -> Unit
        rule.setContent {
            val source = rememberCompatGlassSource()
            val pager = rememberPagerState { 2 }
            val scope = rememberCoroutineScope()
            SideEffect { switchPage = { scope.launch { pager.animateScrollToPage(1) } } }
            Box(Modifier.size(256.dp, 160.dp), contentAlignment = Alignment.BottomCenter) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.matchParentSize().then(source.capture(Color.White) {
                        pager.currentPage + pager.currentPageOffsetFraction
                    }),
                ) { index ->
                    Box(Modifier.size(256.dp, 160.dp).graphicsLayer().background(if (index == 0) Color.Red else Color.Blue))
                }
                Box(Modifier.matchParentSize().background(Color.Black))
                Box(Modifier.size(200.dp, 64.dp).testTag("glass").then(source.glass(Color.White, false)))
            }
        }
        assertGlassColor(Color.Red)
        rule.runOnIdle { switchPage() }
        assertGlassColor(Color.Blue)
    }

    private fun assertGlassColor(expected: Color) {
        val image = rule.onNodeWithTag("glass").captureToImage()
        val actual = image.toPixelMap()[image.width / 2, image.height / 2]
        val difference = if (expected == Color.Red) actual.red - actual.blue else actual.blue - actual.red
        assertTrue("Expected $expected behind glass: $actual", difference > 0.2f)
    }
}
