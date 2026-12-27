package com.masgzy.anything.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.masgzy.anything.ui.theme.uiPalette
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListIconTile
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun MochiPageIcon(
    @DrawableRes icon: Int,
    description: String? = null,
    modifier: Modifier = Modifier.size(22.dp),
    tint: Color = LocalContentColor.current,
) {
    Image(painterResource(icon), description, modifier, colorFilter = ColorFilter.tint(tint))
}

/** MochiListRow limits its subtitle to two lines; instructions and status details must wrap. */
@Composable
internal fun MochiPageInfo(title: String, summary: String, @DrawableRes icon: Int) {
    val p = uiPalette()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MochiListIconTile(containerColor = p.primaryContainer, contentColor = p.onPrimaryContainer) {
            MochiPageIcon(icon, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            MochiText(title, color = p.onSurface, style = MochiTheme.textStyles.navTitle)
            MochiText(summary, color = p.onSurfaceVariant, style = MochiTheme.textStyles.subhead)
        }
    }
}
