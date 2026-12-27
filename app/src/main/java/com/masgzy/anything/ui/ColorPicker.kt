package com.masgzy.anything.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.ui.theme.LocalUiMode
import top.yukonga.miuix.kmp.basic.HsvHueSlider
import top.yukonga.miuix.kmp.basic.HsvSaturationSlider
import top.yukonga.miuix.kmp.basic.HsvValueSlider
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.picker.MochiColorPickerSheet
import kotlin.math.roundToInt

private data class Hsv(val hue: Float, val saturation: Float, val value: Float) {
    fun toArgb(): Int = AndroidColor.HSVToColor(floatArrayOf(hue % 360f, saturation, value))
}

private fun Int.toHsv(): Hsv {
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(this, hsv)
    return Hsv(hsv[0], hsv[1], hsv[2])
}

internal fun hexOf(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)

/** Mochi 自带色谱、HSB/RGB 滑块和十六进制输入；种子色始终不透明。 */
@Composable
internal fun MochiRoleColorRow(
    title: String,
    argb: Int,
    onChange: (Int) -> Unit,
    swatch: @Composable () -> Unit,
) {
    val picker = rememberMochiSheetState(initial = MochiSheetDetent.Large)
    MochiListRow(
        title = title, value = hexOf(argb), chevron = true, onClick = { picker.show() },
        leading = swatch, leadingStyle = MochiListLeadingStyle.Tile,
    )
    MochiColorPickerSheet(
        state = picker, title = title, color = Color(argb), supportsAlpha = false,
        onColorChange = { color -> onChange(color.toArgb()) },
    )
}

private fun parseHexColor(input: String): Int? {
    val hex = input.removePrefix("#")
    if (hex.length != 6 || hex.any { it !in "0123456789ABCDEFabcdef" }) return null
    return 0xFF000000.toInt() or (hex.toIntOrNull(16) ?: return null)
}

@Composable
internal fun RoleColorEditor(argb: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    var hsv by remember { mutableStateOf(argb.toHsv()) }
    var hex by remember { mutableStateOf(hexOf(argb)) }
    var knownArgb by remember { mutableStateOf(argb) }

    // Only external changes reinitialize the editor. Its own callbacks must not
    // erase a partial hex value or reset hue when the color is grayscale.
    LaunchedEffect(argb) {
        if (argb != knownArgb) {
            knownArgb = argb
            hsv = argb.toHsv()
            hex = hexOf(argb)
        }
    }

    fun adjustColor(next: Hsv) {
        hsv = next
        val nextArgb = next.toArgb()
        hex = hexOf(nextArgb)
        if (nextArgb != knownArgb) {
            knownArgb = nextArgb
            onChange(nextArgb)
        }
    }

    val enterHex: (String) -> Unit = { input ->
        val prefix = if (input.startsWith('#')) "#" else ""
        hex = prefix + input.filter { it in "0123456789ABCDEFabcdef" }.take(6)
        parseHexColor(hex)?.let { color ->
            if (color != knownArgb) {
                knownArgb = color
                hsv = color.toHsv()
                onChange(color)
            }
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val invalid = parseHexColor(hex) == null
        val message = "请输入 6 位十六进制颜色"
        if (LocalUiMode.current == DesignStyle.MIUIX) {
            // Use the official HSV picker channels without alpha: theme seed colors are opaque.
            MiuixText("色相", style = MiuixTheme.textStyles.body2)
            HsvHueSlider(hsv.hue, { adjustColor(hsv.copy(hue = it * 360f)) })
            MiuixText("饱和度", style = MiuixTheme.textStyles.body2)
            HsvSaturationSlider(hsv.hue, hsv.saturation, { adjustColor(hsv.copy(saturation = it)) })
            MiuixText("明度", style = MiuixTheme.textStyles.body2)
            HsvValueSlider(hsv.hue, hsv.saturation, hsv.value, { adjustColor(hsv.copy(value = it)) })
            MiuixTextField(
                value = hex, onValueChange = enterHex, label = "#RRGGBB", singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { if (invalid) error(message) },
            )
            if (invalid) MiuixText(message, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.body2)
        } else {
            Box(Modifier.fillMaxWidth().height(24.dp).background(Color(knownArgb), MaterialTheme.shapes.small))
            MaterialColorSlider("色相", hsv.hue, 0f..360f, "${hsv.hue.roundToInt()}°") {
                adjustColor(hsv.copy(hue = it))
            }
            MaterialColorSlider("饱和度", hsv.saturation, 0f..1f, "${(hsv.saturation * 100).roundToInt()}%") {
                adjustColor(hsv.copy(saturation = it))
            }
            MaterialColorSlider("明度", hsv.value, 0f..1f, "${(hsv.value * 100).roundToInt()}%") {
                adjustColor(hsv.copy(value = it))
            }
            OutlinedTextField(
                value = hex, onValueChange = enterHex, label = { Text("#RRGGBB") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), isError = invalid,
                supportingText = if (invalid) ({ Text(message) }) else null,
            )
        }
    }
}

@Composable
private fun MaterialColorSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onValueChange: (Float) -> Unit,
) {
    Text("$label · $display", style = MaterialTheme.typography.labelLarge)
    Slider(
        value = value, onValueChange = onValueChange, valueRange = range,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}
