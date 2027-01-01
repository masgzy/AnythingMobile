package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.UpdateRepository
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixDivider
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListIconTile
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.MochiTheme

private const val LICENSE = "GPL-3.0 开源许可"
private const val TAGLINE = "Android 本地文件搜索"
private const val CREDITS = "致敬 SumStudio / SincereXIA 的原版 Anything\n文件夹选择器与液态玻璃底栏参考 NPatch（GPL-3.0）"

/** 设置页底部的关于分区。 */
@Composable
fun AboutContent(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val onOpenRepository = { uriHandler.openUri(UpdateRepository.REPO_URL) }
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        AboutMochi(modifier, onOpenRepository)
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        AboutMiuix(modifier, onOpenRepository)
    } else {
        AboutMaterial(modifier, onOpenRepository)
    }
}

@Composable
private fun AboutMochi(modifier: Modifier, onOpenRepository: () -> Unit) {
    val p = uiPalette()
    val type = MochiTheme.textStyles
    Column(
        modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MochiListIconTile(containerColor = p.primary, contentColor = p.onPrimary, size = 72.dp) {
            MochiPageIcon(R.drawable.ic_search, modifier = Modifier.size(40.dp))
        }
        MochiText("Anything", style = type.largeTitle, color = p.onSurface)
        MochiText(TAGLINE, style = type.subhead, color = p.onSurfaceVariant)
        AppText(stringResource(R.string.powered_by), style = type.footnote, color = p.onSurfaceVariant)
        MochiListSection(modifier = Modifier.padding(top = 8.dp), footer = CREDITS) {
            MochiListRow(title = "版本", subtitle = "v${BuildConfig.VERSION_NAME} · $LICENSE")
            MochiListRow(
                title = "GitHub 仓库", onClick = onOpenRepository,
                trailing = { MochiPageIcon(R.drawable.ic_open_in_new, tint = p.primary) },
            )
        }
    }
}

@Composable
private fun AboutMaterial(modifier: Modifier, onOpenRepository: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = MaterialTheme.shapes.large, color = colors.primary, contentColor = colors.onPrimary) {
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_search), null, Modifier.size(30.dp))
                    }
                }
                Text("Anything", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Text(TAGLINE, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.powered_by), style = MaterialTheme.typography.bodySmall)
                Text("v${BuildConfig.VERSION_NAME} · $LICENSE", style = MaterialTheme.typography.labelLarge)
            }
        }
        FilledTonalButton(onClick = onOpenRepository) { Text("GitHub 仓库") }
        Text(CREDITS, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun AboutMiuix(modifier: Modifier, onOpenRepository: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val type = MiuixTheme.textStyles
    Column(
        modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MiuixCard(cornerRadius = 22.dp) {
            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                MiuixIcon(painterResource(R.drawable.ic_search), null, Modifier.size(40.dp), tint = colors.primary)
            }
        }
        MiuixText("Anything", style = type.title2)
        MiuixText(TAGLINE, style = type.footnote1, color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center)
        MiuixText(stringResource(R.string.powered_by), style = type.footnote2, color = colors.onSurfaceVariantSummary)
        MiuixCard(modifier = Modifier.fillMaxWidth()) {
            BasicComponent(title = "版本", summary = "v${BuildConfig.VERSION_NAME} · $LICENSE")
            MiuixDivider(Modifier.padding(horizontal = 16.dp))
            BasicComponent(
                title = "GitHub 仓库",
                onClick = onOpenRepository,
                endActions = {
                    MiuixIcon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(18.dp))
                },
            )
        }
        MiuixText(CREDITS, style = type.footnote2, color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center)
    }
}
