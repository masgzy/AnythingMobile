package com.masgzy.anything.ui.log

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.log.AppLogger
import com.masgzy.anything.log.AppLogger.Entry
import com.masgzy.anything.ui.AppIconButton
import com.masgzy.anything.ui.AppScaffold
import com.masgzy.anything.ui.AppText
import com.masgzy.anything.ui.AppTopBar
import com.masgzy.anything.ui.MochiPageIcon
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.collections.immutable.toImmutableList
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixDivider
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.TabRow as MiuixTabRow
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.list.rows
import ui.feice.mochi.theme.MochiTheme

private val severityFilters = listOf(
    -1 to "全部",
    AppLogger.ERROR to "Error",
    AppLogger.WARN to "Warn",
    AppLogger.INFO to "Info",
    AppLogger.DEBUG to "Debug",
)
private val severityLabels = severityFilters.map { it.second }.toImmutableList()

/** 查看日志快照，按最低等级筛选，支持清空和导出。 */
@Composable
fun LogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var entries by remember { mutableStateOf(AppLogger.snapshot()) }
    var filter by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val colors = uiPalette()

    LaunchedEffect(filter) {
        val threshold = severityFilters[filter].first
        val all = AppLogger.snapshot()
        entries = if (threshold < 0) all else all.filter { it.level >= threshold }
    }

    AppScaffold(
        containerColor = if (mochi) colors.background else colors.surface,
        topBar = {
            AppTopBar(
                title = "调试日志（${entries.size} 条）",
                navigationIcon = {
                    LogAction(R.drawable.ic_arrow_back, "返回", miuix, onBack)
                },
                actions = {
                    LogAction(R.drawable.ic_delete, "清空日志", miuix) {
                        AppLogger.clear()
                        entries = emptyList()
                    }
                    LogAction(R.drawable.ic_share, "分享日志", miuix) {
                        val file = AppLogger.export(context)
                        AppLogger.pruneExports(context)
                        if (file != null) AppLogger.share(context, file)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (mochi) {
                MochiSegmentedControl(
                    selectedIndex = filter, onSelect = { filter = it }, items = severityLabels,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else if (miuix) {
                MiuixTabRow(tabs = severityLabels, selectedTabIndex = filter, onTabSelected = { filter = it })
            } else {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    severityLabels.forEachIndexed { index, label ->
                        FilterChip(selected = filter == index, onClick = { filter = index }, label = { AppText(label) })
                    }
                }
            }

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    if (mochi) {
                        MochiEmptyState(title = "暂无日志", message = "索引/搜索操作后这里会记录运行轨迹")
                    } else {
                        AppText(
                            "暂无日志\n索引/搜索操作后这里会记录运行轨迹",
                            style = if (miuix) MiuixTheme.textStyles.body2 else MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else if (mochi) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                ) {
                    mochiListSection(key = "log") {
                        rows(entries) { entry -> LogEntryContent(entry, miuix) }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = if (miuix) PaddingValues(bottom = 24.dp) else PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (miuix) 0.dp else 8.dp),
                ) {
                    items(entries) { entry ->
                        if (miuix) {
                            Column {
                                LogEntryContent(entry, miuix)
                                MiuixDivider(Modifier.padding(horizontal = 16.dp))
                            }
                        } else {
                            Card(
                                Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            ) {
                                LogEntryContent(entry, miuix)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogAction(icon: Int, description: String, miuix: Boolean, onClick: () -> Unit) {
    AppIconButton(onClick = onClick) {
        when {
            LocalUiMode.current == DesignStyle.MOCHI -> MochiPageIcon(icon, description)
            miuix -> MiuixIcon(painterResource(icon), description)
            else -> Icon(painterResource(icon), description)
        }
    }
}

@Composable
private fun LogEntryContent(entry: Entry, miuix: Boolean) {
    val p = uiPalette()
    val levelColor = when (entry.level) {
        AppLogger.ERROR -> p.error
        AppLogger.WARN -> Color(0xFFB57A1F)
        AppLogger.INFO -> p.primary
        else -> p.onSurfaceVariant
    }
    val level = when (entry.level) {
        AppLogger.VERBOSE -> "V"
        AppLogger.DEBUG -> "D"
        AppLogger.INFO -> "I"
        AppLogger.WARN -> "W"
        else -> "E"
    }
    val time = remember(entry.time) { SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.time)) }
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val heading = when {
        mochi -> MochiTheme.textStyles.labelMedium
        miuix -> MiuixTheme.textStyles.footnote2
        else -> MaterialTheme.typography.labelSmall
    }
    val body = when {
        mochi -> MochiTheme.textStyles.footnote
        miuix -> MiuixTheme.textStyles.body2
        else -> MaterialTheme.typography.bodySmall
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppText(time, style = heading, fontFamily = FontFamily.Monospace, color = p.onSurfaceVariant)
            AppText(entry.tag, style = heading, fontFamily = FontFamily.Monospace, color = p.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (mochi) {
                MochiListStatusChip(level, containerColor = levelColor.copy(alpha = 0.12f), contentColor = levelColor)
            } else if (miuix) {
                AppText(level, style = MiuixTheme.textStyles.footnote1, color = levelColor)
            } else {
                Surface(shape = MaterialTheme.shapes.small, color = levelColor.copy(alpha = 0.12f), contentColor = levelColor) {
                    AppText(level, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
        }
        AppText(entry.message, style = body, fontFamily = FontFamily.Monospace, color = p.onSurface)
        entry.error?.let { error ->
            AppText(error.message ?: error.javaClass.simpleName, style = body, fontFamily = FontFamily.Monospace, color = p.error)
        }
    }
}
