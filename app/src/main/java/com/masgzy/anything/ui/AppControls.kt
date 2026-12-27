package com.masgzy.anything.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor as MaterialContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.theme.LocalContentColor as MiuixContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet
import top.yukonga.miuix.kmp.window.WindowDialog

/** Shared slots select native controls; they do not share Material colors or typography. */
@Composable
internal fun AppText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    style: TextStyle = TextStyle.Default,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        val m = MaterialTheme.typography
        val x = MiuixTheme.textStyles
        val resolved = when (style) {
            m.displayLarge, m.displayMedium, m.displaySmall, m.headlineLarge -> x.title1
            m.headlineMedium, m.headlineSmall -> x.title2
            m.titleLarge -> x.title3
            m.titleMedium, m.titleSmall -> x.title4
            m.bodyLarge -> x.body1
            m.bodyMedium -> x.body2
            m.bodySmall, m.labelMedium -> x.footnote1
            m.labelSmall -> x.footnote2
            m.labelLarge -> x.button
            TextStyle.Default -> x.main
            else -> style
        }
        top.yukonga.miuix.kmp.basic.Text(
            text, modifier, color, fontSize = fontSize, fontStyle = fontStyle,
            fontWeight = fontWeight, fontFamily = fontFamily, letterSpacing = letterSpacing,
            textDecoration = textDecoration, textAlign = textAlign, lineHeight = lineHeight,
            overflow = overflow, softWrap = softWrap, maxLines = maxLines, minLines = minLines,
            style = resolved,
        )
    } else {
        androidx.compose.material3.Text(
            text, modifier, color, fontSize = fontSize, fontStyle = fontStyle,
            fontWeight = fontWeight, fontFamily = fontFamily, letterSpacing = letterSpacing,
            textDecoration = textDecoration, textAlign = textAlign, lineHeight = lineHeight,
            overflow = overflow, softWrap = softWrap, maxLines = maxLines, minLines = minLines,
            style = if (style == TextStyle.Default) androidx.compose.material3.LocalTextStyle.current else style,
        )
    }
}

@Composable
internal fun AppButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Button(
            onClick, modifier, enabled, colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            val row = this
            CompositionLocalProvider(MaterialContentColor provides MiuixContentColor.current) { row.content() }
        }
    } else androidx.compose.material3.Button(onClick, modifier, enabled, content = content)
}

@Composable
internal fun AppTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Button(onClick, modifier, enabled) {
            val row = this
            CompositionLocalProvider(MaterialContentColor provides MiuixContentColor.current) { row.content() }
        }
    } else androidx.compose.material3.TextButton(onClick, modifier, enabled, content = content)
}

@Composable
internal fun AppIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.IconButton(onClick, modifier, enabled) {
            CompositionLocalProvider(MaterialContentColor provides MiuixContentColor.current, content = content)
        }
    } else androidx.compose.material3.IconButton(onClick, modifier, enabled, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        WindowBottomSheet(show = true, onDismissRequest = onDismissRequest) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    } else androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismissRequest, content = content)
}

@Composable
internal fun AppConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onDismissRequest: () -> Unit = onDismiss,
) {
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        WindowDialog(show = true, title = title, summary = message, onDismissRequest = onDismissRequest) {
            Column {
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppTextButton(onDismiss, Modifier.weight(1f)) { AppText(dismissLabel) }
                    AppButton(onConfirm, Modifier.weight(1f)) { AppText(confirmLabel) }
                }
            }
        }
    } else {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { AppText(title) },
            text = { AppText(message) },
            confirmButton = { AppTextButton(onConfirm) { AppText(confirmLabel) } },
            dismissButton = { AppTextButton(onDismiss) { AppText(dismissLabel) } },
        )
    }
}
