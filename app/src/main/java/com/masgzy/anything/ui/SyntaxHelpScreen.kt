package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixDivider
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.MochiTheme

private data class HelpExample(val command: String, val description: String)
private data class HelpSection(val title: String, val examples: List<HelpExample> = emptyList(), val notes: List<String> = emptyList())

private const val HELP_OVERVIEW = "搜索页顶部三个页签决定关键词匹配的字段：文件名、Office 文档正文、目录名。下方所有语法在任一页签下都可以使用。"

// 对应 core/query.go 的搜索语法和 typeAliases。
private val helpSections = listOf(
    HelpSection("基础规则", listOf(
        HelpExample("合同 模板", "空格分隔多个词，结果需同时包含（AND）"),
        HelpExample("\"季度 报告\"", "用英文引号包成短语：含空格也作为一个词整体匹配"),
    )),
    HelpSection("type: 限定文件类别", listOf(
        HelpExample("type:视频 会议记录", "只搜视频类文件，且包含「会议记录」"),
    ), listOf(
        "中英文别名均可，如 type:video 与 type:视频 等价；多个 type: 取 OR（任一类别即命中）",
        "目录没有类型：带 type: 的查询不会返回目录条目",
    )),
    HelpSection("文件类别别名", listOf(
        HelpExample("视频", "视频 / 影片 / video / movie"),
        HelpExample("音乐", "音乐 / 音频 / music / audio"),
        HelpExample("图片", "图片 / 照片 / image / photo / pic"),
        HelpExample("文档", "文档 / doc / document / docs"),
        HelpExample("文件", "文件 / file / files"),
        HelpExample("安装包", "安装包 / apk"),
    )),
    HelpSection("dir: 限定所在目录", listOf(
        HelpExample("dir:Download 报告", "父目录路径包含 Download"),
        HelpExample("dir:\"My Documents\" 报告", "目录名含空格时用引号包住"),
    ), listOf("多个 dir: 取 AND；匹配父目录路径是否包含指定文字，不区分大小写；目录条目按其父目录参与匹配")),
    HelpSection("组合示例", listOf(
        HelpExample("type:doc 预算 dir:工作", "工作目录下的文档类文件，包含「预算」"),
        HelpExample("type:音乐 type:图片 旅行", "包含「旅行」的音乐或图片（多 type: 取 OR）"),
        HelpExample("\"进度 汇报\" dir:Download", "下载目录下正文或文件名包含完整短语「进度 汇报」的文档"),
    )),
    HelpSection("注意事项", notes = listOf(
        "只有 type:/dir: 而没有关键词的查询无效。按类别浏览文件请用搜索页底部的 ∞ 类别快筛。",
        "dir:/type: 是用来缩小范围的过滤器；关键词匹配哪个字段仍由当前页签决定。",
    )),
)

@Composable
fun SyntaxHelpScreen(onBack: () -> Unit) {
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    AppScaffold(
        containerColor = if (miuix || mochi) uiPalette().background else MaterialTheme.colorScheme.surface,
        topBar = {
            AppTopBar(
                title = "搜索语法教程",
                navigationIcon = {
                    AppIconButton(onClick = onBack) {
                        when {
                            mochi -> MochiPageIcon(R.drawable.ic_arrow_back, "返回")
                            miuix -> MiuixIcon(painterResource(R.drawable.ic_arrow_back), "返回")
                            else -> Icon(painterResource(R.drawable.ic_arrow_back), "返回")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (miuix) 12.dp else 16.dp),
        ) {
            if (mochi) {
                MochiListCard {
                    MochiPageInfo("三种检索范围", HELP_OVERVIEW, R.drawable.ic_search)
                }
                helpSections.forEach { MochiHelpSection(it) }
            } else if (miuix) {
                MiuixCard(Modifier.fillMaxWidth()) {
                    BasicComponent(title = "三种检索范围", summary = HELP_OVERVIEW)
                }
                helpSections.forEach { MiuixHelpSection(it) }
            } else {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = MaterialTheme.shapes.extraLarge,
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("三种检索范围", style = MaterialTheme.typography.titleMedium)
                        Text(HELP_OVERVIEW, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                helpSections.forEach { MaterialHelpSection(it) }
            }
        }
    }
}

@Composable
private fun MochiHelpSection(section: HelpSection) {
    val p = uiPalette()
    val type = MochiTheme.textStyles
    MochiListSection(header = section.title, animateHeight = false) {
        section.examples.forEach { sample ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SelectionContainer {
                    MochiText(sample.command, style = type.titleMedium.copy(fontFamily = FontFamily.Monospace), color = p.primary)
                }
                MochiText(sample.description, style = type.subhead, color = p.onSurfaceVariant)
            }
        }
        section.notes.forEach { note ->
            MochiText(
                "• $note", modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = type.subhead, color = p.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MaterialHelpSection(section: HelpSection) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            section.title,
            modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        section.examples.forEach { sample ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(sample.command, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
                    Text(sample.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        section.notes.forEach { note ->
            Text("• $note", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MiuixHelpSection(section: HelpSection) {
    Column {
        SmallTitle(text = section.title)
        MiuixCard(modifier = Modifier.fillMaxWidth()) {
            section.examples.forEachIndexed { index, sample ->
                if (index > 0) MiuixDivider(Modifier.padding(horizontal = 16.dp))
                BasicComponent(title = sample.command, summary = sample.description)
            }
            if (section.examples.isNotEmpty() && section.notes.isNotEmpty()) {
                MiuixDivider(Modifier.padding(horizontal = 16.dp))
            }
            section.notes.forEach { note ->
                MiuixText(
                    "• $note",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1,
                )
            }
        }
    }
}
