package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.IndexStats
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixProgressIndicator
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiTaskProgressCard

@Composable
internal fun DirectoryIndexStatus(stats: IndexStats?, scanning: Boolean) {
    val title = when {
        scanning -> "正在更新索引"
        stats == null || stats.indexed <= 0L -> "尚未建立索引"
        else -> "索引就绪"
    }
    val summary = when {
        scanning -> "完成后会显示最新的收录数量。"
        stats == null || stats.indexed <= 0L -> "添加并同步目录，或在搜索页授权后自动建立。"
        else -> "已收录 ${stats.indexed} 项 · 文档全文 ${stats.docsIndexed} 篇"
    }
    val details = if (!scanning && stats != null) {
        listOfNotNull(
            "扩展收录 ${stats.external} 项".takeIf { stats.external > 0L },
            stats.finishedAt.takeIf { it.isNotBlank() }?.let { finishedAt ->
                finishedAt.substringAfter('T', "").takeIf { it.length >= 5 }
                    ?.let { "最近更新 ${it.take(5)}" } ?: "索引已完成"
            },
        ).joinToString(" · ")
    } else {
        ""
    }
    DirectoryCard {
        DirectoryInfoRow(
            title = title,
            summary = if (details.isEmpty()) summary else "$summary\n$details",
            icon = if (scanning) R.drawable.ic_swap_horiz else R.drawable.ic_travel_explore,
        )
    }
}

@Composable
internal fun DirectoryScanProgress(statusText: String, scanned: Long, firstBuild: Boolean, onCancel: () -> Unit) {
    val title = if (firstBuild) "正在建立索引" else "正在更新索引"
    val count = "已处理 $scanned 个文件"
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiTaskProgressCard(title = title, progress = null, status = statusText, rate = count) {
            AppTextButton(onClick = onCancel) { AppText("取消") }
        }
        return
    }
    val summary = if (statusText.isBlank()) count else "$statusText · $count"
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    DirectoryCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (miuix) {
                MiuixText(title, style = MiuixTheme.textStyles.headline1)
                MiuixProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                AppText(title, style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (miuix) {
                    MiuixText(summary, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body2,
                        color = uiPalette().onSurfaceVariantSummary)
                    MiuixTextButton(text = "取消", onClick = onCancel)
                } else {
                    AppText(summary, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AppTextButton(onClick = onCancel) { AppText("取消") }
                }
            }
        }
    }
}
