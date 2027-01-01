package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixProgress
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiPageControl
import ui.feice.mochi.list.MochiListIconTile
import ui.feice.mochi.theme.MochiTheme

private data class WelcomeStep(val icon: Int, val title: String, val summary: String? = null)

private val welcomeSteps = listOf(
    WelcomeStep(R.drawable.ic_search, "本地文件搜索", "按文件名或目录名搜索设备上的内容。"),
    WelcomeStep(R.drawable.ic_description, "文档正文搜索", "还可以搜索支持的 Office、WPS（.wps）和 PDF 文档正文。"),
    WelcomeStep(R.drawable.ic_check_circle, "欢迎使用 Anything"),
)

@Composable
fun WelcomeScreen(onFinish: () -> Unit) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { welcomeSteps.size })
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val palette = uiPalette()

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
            WelcomePage(welcomeSteps[page], miuix)
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val progress = (pagerState.currentPage + 1f) / welcomeSteps.size
            if (mochi) {
                MochiPageControl(state = pagerState, modifier = Modifier.align(Alignment.CenterHorizontally))
            } else if (miuix) {
                MiuixProgress(modifier = Modifier.fillMaxWidth(), progress = progress)
            } else {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            AppText(
                "第 ${pagerState.currentPage + 1} 步，共 ${welcomeSteps.size} 步",
                color = palette.onSurfaceVariant,
                modifier = if (mochi) Modifier.align(Alignment.CenterHorizontally) else Modifier,
                style = when {
                    mochi -> MochiTheme.textStyles.footnote
                    miuix -> MiuixTheme.textStyles.footnote1
                    else -> MaterialTheme.typography.labelMedium
                },
            )
            if (pagerState.currentPage == welcomeSteps.lastIndex) {
                AppButton(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { AppText("开始使用") }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppTextButton(onClick = onFinish) { AppText("跳过") }
                    Spacer(Modifier.weight(1f))
                    AppButton(onClick = {
                        val next = (pagerState.currentPage + 1).coerceAtMost(welcomeSteps.lastIndex)
                        scope.launch { pagerState.animateScrollToPage(next) }
                    }) { AppText("下一页") }
                }
            }
        }
    }
}

@Composable
private fun WelcomePage(step: WelcomeStep, miuix: Boolean) {
    val palette = uiPalette()
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pageHeight = maxHeight
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = pageHeight)
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, BiasAlignment.Vertical(-0.36f)),
        ) {
            if (mochi) {
                MochiListIconTile(containerColor = palette.primary, contentColor = palette.onPrimary, size = 104.dp) {
                    MochiPageIcon(step.icon, modifier = Modifier.size(54.dp))
                }
            } else if (miuix) {
                MiuixCard(
                    cornerRadius = 30.dp,
                    colors = MiuixCardDefaults.defaultColors(color = palette.primaryContainer),
                ) {
                    Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
                        MiuixIcon(painterResource(step.icon), null, Modifier.size(54.dp), tint = palette.onPrimaryContainer)
                    }
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(step.icon), null, Modifier.size(48.dp))
                    }
                }
            }
            AppText(
                step.title,
                modifier = Modifier.semantics { heading() },
                style = when {
                    mochi -> MochiTheme.textStyles.largeTitle
                    miuix -> MiuixTheme.textStyles.title1
                    else -> MaterialTheme.typography.headlineLarge
                },
                textAlign = TextAlign.Center,
            )
            AppText(
                step.summary ?: stringResource(R.string.powered_by),
                style = when {
                    mochi -> MochiTheme.textStyles.body
                    miuix -> MiuixTheme.textStyles.body1
                    else -> MaterialTheme.typography.bodyLarge
                },
                color = palette.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
