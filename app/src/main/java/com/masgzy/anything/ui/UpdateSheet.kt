package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.UpdateRepository
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.theme.MochiTheme

/**
 * 正常版打开 GitHub Release，CI 版打开对应运行的 nightly.link；下载均由浏览器处理。
 */
@Composable
fun UpdateSheet(
    release: UpdateRepository.ReleaseInfo,
    onDismiss: () -> Unit,
) {
    // 离线包即使收到旧状态，也不能显示可操作的联网下载入口。
    if (!BuildConfig.UPDATE_CHECK) return
    val uriHandler = LocalUriHandler.current
    val isCi = release.ciRunNumber != null
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val palette = uiPalette()
    // WindowBottomSheet already supplies the horizontal Miuix inset.
    val horizontalInset = if (miuix) 0.dp else 20.dp
    AppSheet(onDismissRequest = onDismiss) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalInset, vertical = if (miuix) 12.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (mochi) {
                MochiPageIcon(R.drawable.ic_system_update_alt, modifier = Modifier.size(26.dp), tint = palette.primary)
                Spacer(Modifier.size(12.dp))
            } else if (!miuix) {
                Icon(painterResource(R.drawable.ic_system_update_alt), null, Modifier.size(26.dp), tint = palette.primary)
                Spacer(Modifier.size(12.dp))
            }
            AppText(
                (if (release.isChannelSwitch) {
                    if (isCi) "可下载 CI 体验版 " else "可下载正式版 "
                } else if (isCi) "发现 CI 新版 " else "发现新版本 ") + release.tagName.removePrefix("v"),
                style = when {
                    mochi -> MochiTheme.textStyles.titleLarge
                    miuix -> MiuixTheme.textStyles.title3
                    else -> MaterialTheme.typography.headlineSmall
                },
                fontWeight = FontWeight.Bold,
            )
        }

        if (release.isChannelSwitch) {
            AppText(
                "正式版与 CI 体验版是不同应用包，不能互相覆盖安装，可同时保留；设置与索引数据独立。此处提供所选渠道的可下载版本，不表示比当前应用更新。",
                color = palette.primary,
                modifier = Modifier.padding(horizontal = horizontalInset, vertical = 8.dp),
            )
        }
        val body = release.body.ifBlank { "（本次发布未填写更新说明）" }
        if (mochi) {
            MochiSurface(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = horizontalInset, vertical = 12.dp),
                color = palette.surfaceContainer,
            ) {
                ReleaseNotes(body, padding = 16.dp)
            }
        } else if (miuix) {
            MiuixCard(Modifier.weight(1f, fill = false).fillMaxWidth().padding(bottom = 12.dp)) {
                ReleaseNotes(body, padding = 16.dp)
            }
        } else {
            ReleaseNotes(body, Modifier.weight(1f, fill = false), padding = horizontalInset)
        }

        // 按钮行：打开 Release 或本次 CI 运行 + 下次再说
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalInset)
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, if (miuix) Alignment.CenterHorizontally else Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val buttonModifier = if (miuix || mochi) Modifier.weight(1f) else Modifier
            AppTextButton(onClick = onDismiss, modifier = buttonModifier) { AppText("下次再说") }
            AppButton(
                onClick = { uriHandler.openUri(release.htmlUrl) },
                modifier = buttonModifier,
            ) {
                AppText("前往下载")
            }
        }
        // 提示：下载页需按设备架构选 APK
        AppText(
            if (isCi) "nightly.link 无需登录 GitHub。选择不带 .apk 后缀的 standard 条目下载 ZIP，解压后安装；不确定架构时选 universal 通用包。"
            else "在 GitHub 下载适合设备架构的 APK；不确定架构时可选 universal 通用包。",
            style = when {
                mochi -> MochiTheme.textStyles.footnote
                miuix -> MiuixTheme.textStyles.footnote1
                else -> MaterialTheme.typography.bodySmall
            },
            color = palette.onSurfaceVariant,
            modifier = Modifier.padding(start = horizontalInset, end = horizontalInset, bottom = 20.dp),
        )
    }
}

@Composable
private fun ReleaseNotes(body: String, modifier: Modifier = Modifier, padding: androidx.compose.ui.unit.Dp) {
    Column(modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(horizontal = padding, vertical = 12.dp)) {
        MarkdownBody(body)
    }
}

/**
 * GitHub release body（markdown 子集）的轻量渲染，零第三方依赖：
 *  - `### / ## / #` 标题 → 加粗分级文本；
 *  - `- / *` 列表 → 圆点行（支持二级缩进）；
 *  - `**粗体**` 与 `` `代码` `` → 行内 span；
 *  - 空行 → 段间距。不解析表格/图片/链接（release note 里不使用）。
 */
@Composable
fun MarkdownBody(md: String) {
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val palette = uiPalette()
    val compactHeading = when {
        mochi -> MochiTheme.textStyles.subhead
        miuix -> MiuixTheme.textStyles.subtitle
        else -> MaterialTheme.typography.titleSmall
    }
    val heading = when {
        mochi -> MochiTheme.textStyles.navTitle
        miuix -> MiuixTheme.textStyles.title4
        else -> MaterialTheme.typography.titleMedium
    }
    val body = when {
        mochi -> MochiTheme.textStyles.subhead
        miuix -> MiuixTheme.textStyles.body2
        else -> MaterialTheme.typography.bodyMedium
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        md.lines().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.isBlank() -> Spacer(Modifier.height(6.dp))

                line.startsWith("###") -> ReleaseNoteText(
                    inlineStyle(line.removePrefix("###").trim()),
                    style = compactHeading,
                    fontWeight = FontWeight.Bold,
                    color = palette.primary,
                )

                line.startsWith("#") -> ReleaseNoteText(
                    inlineStyle(line.removePrefix("#").removePrefix("#").trim()),
                    style = heading,
                    fontWeight = FontWeight.Bold,
                )

                // 二级列表：缩进圆点
                line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> {
                    val indent = if (line.startsWith("  ") || line.startsWith("\t")) 16.dp else 0.dp
                    Row(Modifier.padding(start = indent)) {
                        AppText(
                            "•  ",
                            style = body,
                            color = palette.primary,
                        )
                        ReleaseNoteText(
                            inlineStyle(line.trimStart().removePrefix("- ").removePrefix("* ").trim()),
                            style = body,
                        )
                    }
                }

                else -> ReleaseNoteText(
                    inlineStyle(line),
                    style = body,
                )
            }
        }
    }
}

@Composable
private fun ReleaseNoteText(
    text: AnnotatedString,
    style: TextStyle,
    fontWeight: FontWeight? = null,
    color: Color = uiPalette().onSurface,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        // Mochi Text only accepts String. Keep the inline code and bold spans intact.
        BasicText(text, style = style.copy(color = color, fontWeight = fontWeight ?: style.fontWeight))
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixText(text, style = style, color = color, fontWeight = fontWeight)
    } else {
        Text(text, style = style, color = color, fontWeight = fontWeight)
    }
}

/**
 * 行内 markdown：`**粗体**` → bold，`` `代码` `` → 等宽。
 * 其余字符原样输出（GitHub note 中不出现裸 HTML）。
 */
private fun inlineStyle(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val bold = text.indexOf("**", i)
        val code = text.indexOf('`', i)
        val next = listOf(bold, code).filter { it >= 0 }.minOrNull()
        if (next == null) {
            append(text.substring(i))
            break
        }
        append(text.substring(i, next))
        when (next) {
            bold -> {
                val end = text.indexOf("**", bold + 2)
                if (end < 0) {
                    append(text.substring(bold)); break
                }
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(text.substring(bold + 2, end))
                pop()
                i = end + 2
            }
            else -> {
                val end = text.indexOf('`', code + 1)
                if (end < 0) {
                    append(text.substring(code)); break
                }
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = Color.Unspecified))
                append(text.substring(code + 1, end))
                pop()
                i = end + 1
            }
        }
    }
}
