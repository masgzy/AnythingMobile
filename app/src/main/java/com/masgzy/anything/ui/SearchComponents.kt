package com.masgzy.anything.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.SearchSort
import com.masgzy.anything.data.UiHit
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixProgress
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** 按扩展名判定文件类别（筛选快捷钮使用）。 */
enum class FileCategory(val label: String, val iconRes: Int, val exts: Set<String>) {
    ALL("所有", R.drawable.ic_all_inclusive, emptySet()),
    VIDEO("视频", R.drawable.ic_video_library, setOf("mp4", "avi", "mkv", "mov", "3gp", "flv", "wmv", "webm", "m4v", "ts")),
    AUDIO("音乐", R.drawable.ic_music_note, setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "wma", "ape", "mid")),
    IMAGE("图片", R.drawable.ic_image, setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg")),
    DOC("文档", R.drawable.ic_edit, setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "wps", "csv", "html", "xml")),
    WORD("Word", R.drawable.ic_description, setOf("doc", "docx", "wps", "txt", "md", "html")),
    EXCEL("Excel", R.drawable.ic_table_chart, setOf("xls", "xlsx", "csv")),
    PPT("PPT", R.drawable.ic_slideshow, setOf("ppt", "pptx")),
    ARTICLE("文章", R.drawable.ic_article, setOf()),
}

val FileCategory.isAll: Boolean get() = this == FileCategory.ALL

internal fun matchesCategory(path: String, category: FileCategory): Boolean =
    category.isAll || path.substringAfterLast('.', "").lowercase() in category.exts

// Icon selection prefers the narrower Office category; filtering tests extension membership directly.
private val categoryLookup = listOf(
    FileCategory.WORD, FileCategory.EXCEL, FileCategory.PPT,
    FileCategory.VIDEO, FileCategory.AUDIO, FileCategory.IMAGE, FileCategory.DOC,
)

fun categoryOf(path: String): FileCategory =
    categoryLookup.firstOrNull { matchesCategory(path, it) } ?: FileCategory.ALL

fun iconResFor(hit: UiHit): Int = when {
    hit.isFolder -> R.drawable.ic_folder
    hit.matched == "content" -> R.drawable.ic_article
    else -> when (categoryOf(hit.path)) {
        FileCategory.VIDEO -> R.drawable.ic_video_library
        FileCategory.AUDIO -> R.drawable.ic_music_note
        FileCategory.IMAGE -> R.drawable.ic_image
        FileCategory.DOC, FileCategory.WORD -> R.drawable.ic_edit
        FileCategory.EXCEL -> R.drawable.ic_table_chart
        FileCategory.PPT -> R.drawable.ic_slideshow
        else -> R.drawable.ic_insert_drive_file
    }
}

@Composable
internal fun searchTitleStyle() = if (LocalUiMode.current == DesignStyle.MIUIX) {
    MiuixTheme.textStyles.title3
} else MaterialTheme.typography.titleMedium

@Composable
internal fun searchBodyStyle() = if (LocalUiMode.current == DesignStyle.MIUIX) {
    MiuixTheme.textStyles.body2
} else MaterialTheme.typography.bodyMedium

@Composable
internal fun searchCaptionStyle() = if (LocalUiMode.current == DesignStyle.MIUIX) {
    MiuixTheme.textStyles.footnote1
} else MaterialTheme.typography.labelSmall

@Composable
internal fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        FileIcon(R.drawable.ic_search, null, Modifier.size(32.dp), uiPalette().onSurfaceVariant)
        AppText(text, color = uiPalette().onSurfaceVariant, style = searchBodyStyle(), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun ResultHeader(text: String, count: Long) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        SmallTitle(text = "$text · $count 项")
    } else {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Badge(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) { Text("$count 项") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HitItem(hit: UiHit, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val icon = if (selected) R.drawable.ic_done_all else iconResFor(hit)
    val summary = if (hit.matched == "content" && hit.snippet.isNotBlank()) hit.snippet
    else hit.path.substringBeforeLast('/', "")
    val size = if (hit.isFolder) null else formatSize(hit.size)
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        val colors = MiuixTheme.colorScheme
        val secondary = if (selected) colors.onPrimary else colors.onSurfaceVariantSummary
        val end: (@Composable RowScope.() -> Unit)? = if (size.isNullOrEmpty()) null else {
            { MiuixText(size, color = secondary, style = MiuixTheme.textStyles.footnote2) }
        }
        MiuixCard(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).semantics { this.selected = selected },
            colors = if (selected) MiuixCardDefaults.defaultColors(colors.primary, colors.onPrimary)
            else MiuixCardDefaults.defaultColors(),
            pressFeedbackType = PressFeedbackType.Sink,
            onClick = onClick,
            onLongPress = onLongClick,
        ) {
            BasicComponent(
                startAction = { MiuixIcon(painterResource(icon), null, Modifier.size(24.dp)) },
                endActions = end,
            ) {
                MiuixText(hit.name, style = MiuixTheme.textStyles.headline1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MiuixText(summary, color = secondary, style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    } else {
        val colors = MaterialTheme.colorScheme
        val end: (@Composable () -> Unit)? = if (size.isNullOrEmpty()) null else {
            { Text(size, style = MaterialTheme.typography.labelSmall) }
        }
        ListItem(
            modifier = Modifier.semantics { this.selected = selected }.combinedClickable(onClick = onClick, onLongClick = onLongClick),
            colors = ListItemDefaults.colors(containerColor = if (selected) colors.secondaryContainer else colors.surface),
            headlineContent = { Text(hit.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(painterResource(icon), null, tint = if (selected) colors.onSecondaryContainer else colors.primary) },
            trailingContent = end,
        )
    }
}

/** The detail surface uses its design system's own sheet, metadata rows and actions. */
@Composable
internal fun DetailSheet(hit: UiHit, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val location = hit.path.substringBeforeLast('/', "").ifBlank { "/" }
    val openLabel = if (hit.isFolder) "打开目录" else "打开文件"
    AppSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileIcon(iconResFor(hit), null, Modifier.size(32.dp), uiPalette().primary)
                AppText(hit.name, style = searchTitleStyle(), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            val metadata: @Composable () -> Unit = {
                DetailValue("位置", location)
                if (!hit.isFolder) DetailValue("大小", formatSize(hit.size).ifBlank { "0 B" })
                val time = formatTime(hit.mtime)
                if (time.isNotBlank()) DetailValue("修改时间", time)
            }
            if (miuix) MiuixCard(Modifier.fillMaxWidth()) { metadata() }
            else {
                HorizontalDivider()
                metadata()
            }
            if (miuix) {
                AppButton(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { AppText(openLabel) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!hit.isFolder) AppTextButton(onClick = onShare, modifier = Modifier.weight(1f)) { AppText("发送") }
                    AppTextButton(onClick = onDelete, modifier = Modifier.weight(1f)) { AppText("删除", color = uiPalette().error) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    if (!hit.isFolder) TextButton(onClick = onShare) { Text("发送") }
                    FilledTonalButton(onClick = onOpen) { Text(openLabel) }
                }
            }
        }
    }
}

@Composable
private fun DetailValue(label: String, value: String) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        BasicComponent(title = label, summary = value)
    } else {
        ListItem(headlineContent = { Text(label) }, supportingContent = { Text(value) })
    }
}

@Composable
internal fun SearchFilterBar(
    modifier: Modifier,
    current: FileCategory,
    options: List<FileCategory>,
    expanded: Boolean,
    labelsShown: Boolean,
    sort: SearchSort,
    onToggleExpand: () -> Unit,
    onSelect: (FileCategory) -> Unit,
    onSortSelect: (SearchSort) -> Unit,
) {
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val palette = uiPalette()
    val background = palette.surfaceContainer.copy(alpha = 0.96f)
    val hasCategories = options.isNotEmpty()
    val rowWidth = if (hasCategories) Modifier.fillMaxWidth() else Modifier
    val containerModifier = modifier.then(rowWidth).padding(horizontal = 12.dp, vertical = 4.dp)
    val content: @Composable ColumnScope.() -> Unit = {
        Row(
            rowWidth,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasCategories) {
                FilterControl(FileCategory.ALL, current.isAll, labelsShown, onToggleExpand)
                Spacer(Modifier.weight(1f))
            }
            SearchSortMenu(sort, onSortSelect)
        }
        AnimatedVisibility(visible = hasCategories && expanded, enter = expandVertically(), exit = shrinkVertically()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                options.forEach { option -> FilterControl(option, current == option, labelsShown) { onSelect(option) } }
            }
        }
    }
    if (miuix) {
        MiuixCard(
            modifier = containerModifier,
            colors = MiuixCardDefaults.defaultColors(background, palette.onSurface),
            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            content = content,
        )
    } else {
        Surface(
            modifier = containerModifier,
            shape = RoundedCornerShape(24.dp),
            color = background,
            contentColor = palette.onSurface,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp), content = content)
        }
    }
}

@Composable
private fun FilterControl(category: FileCategory, selected: Boolean, labelVisible: Boolean, onClick: () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        val colors = MiuixTheme.colorScheme
        val container = if (selected) colors.primary else colors.secondaryVariant
        val foreground = if (selected) colors.onPrimary else colors.onSecondaryVariant
        MiuixIconButton(
            onClick = onClick,
            modifier = Modifier.semantics { this.selected = selected },
            backgroundColor = container,
            cornerRadius = 12.dp,
        ) {
            Row(
                Modifier.padding(horizontal = if (labelVisible) 10.dp else 0.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiuixIcon(painterResource(category.iconRes), if (labelVisible) null else category.label, Modifier.size(20.dp), foreground)
                if (labelVisible) MiuixText(category.label, color = foreground, style = MiuixTheme.textStyles.footnote1)
            }
        }
    } else {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = {
                if (labelVisible) Text(category.label)
                else Icon(painterResource(category.iconRes), category.label, Modifier.size(18.dp))
            },
            leadingIcon = if (labelVisible) {
                { Icon(painterResource(category.iconRes), null, Modifier.size(18.dp)) }
            } else null,
        )
    }
}

@Composable
private fun FileIcon(icon: Int, label: String?, modifier: Modifier, tint: Color) {
    if (LocalUiMode.current == DesignStyle.MIUIX) MiuixIcon(painterResource(icon), label, modifier, tint)
    else Icon(painterResource(icon), label, modifier, tint)
}

@Composable
private fun SearchMessageCard(modifier: Modifier, error: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val p = uiPalette()
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixCard(
            modifier = modifier,
            insideMargin = PaddingValues(12.dp),
            colors = if (error) MiuixCardDefaults.defaultColors(p.errorContainer, p.onErrorContainer)
            else MiuixCardDefaults.defaultColors(),
            content = content,
        )
    } else {
        Card(
            modifier = modifier,
            colors = if (error) CardDefaults.cardColors(p.errorContainer, p.onErrorContainer) else CardDefaults.cardColors(),
        ) { Column(Modifier.padding(12.dp), content = content) }
    }
}

@Composable
internal fun ErrorBanner(message: String) {
    SearchMessageCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), error = true) {
        AppText(message, color = uiPalette().onErrorContainer, style = searchBodyStyle())
    }
}

@Composable
internal fun PermissionCard(onRequest: () -> Unit, onAppDetails: () -> Unit) {
    SearchMessageCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        AppText("需要“所有文件访问”权限才能建立全盘索引", style = searchBodyStyle())
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppButton(onClick = onRequest) { AppText("去授权") }
            AppTextButton(onClick = onAppDetails) { AppText("打开应用详情") }
        }
    }
}

@Composable
internal fun IndexStatusStrip(text: String, scanning: Boolean) {
    SearchMessageCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        AppText(text, style = searchBodyStyle(), fontWeight = FontWeight.Medium)
        if (scanning) {
            Spacer(Modifier.height(8.dp))
            SearchProgress(Modifier.fillMaxWidth(), 4.dp)
        }
    }
}

@Composable
internal fun SearchProgress(modifier: Modifier, height: Dp) {
    if (LocalUiMode.current == DesignStyle.MIUIX) MiuixProgress(modifier = modifier, height = height)
    else LinearProgressIndicator(modifier = modifier.height(height))
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1 shl 30 -> "%.1f GB".format(bytes / 1073741824f)
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576f)
    bytes >= 1 shl 10 -> "%.1f KB".format(bytes / 1024f)
    bytes > 0 -> "$bytes B"
    else -> ""
}

fun formatTime(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
