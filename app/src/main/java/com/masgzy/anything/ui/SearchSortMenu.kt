package com.masgzy.anything.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.SearchSort
import com.masgzy.anything.data.SearchSortKey
import com.masgzy.anything.data.SortDirection
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.collections.immutable.toImmutableList
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.RadioButton as MiuixRadioButton
import top.yukonga.miuix.kmp.basic.TabRow as MiuixTabRow
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiRadioButton
import ui.feice.mochi.basic.MochiSegmentedControl

@get:StringRes
private val SearchSortKey.labelRes: Int
    get() = when (this) {
        SearchSortKey.NATURAL_NAME -> R.string.search_sort_natural_name
        SearchSortKey.NAME_LENGTH -> R.string.search_sort_name_length
        SearchSortKey.MODIFIED -> R.string.search_sort_modified
        SearchSortKey.SIZE -> R.string.search_sort_size
        SearchSortKey.TYPE -> R.string.search_sort_type
        SearchSortKey.EXTENSION -> R.string.search_sort_extension
        SearchSortKey.PATH -> R.string.search_sort_path
        SearchSortKey.ORIGINAL -> R.string.search_sort_original
    }

@get:StringRes
private val SortDirection.labelRes: Int
    get() = when (this) {
        SortDirection.ASCENDING -> R.string.search_sort_ascending
        SortDirection.DESCENDING -> R.string.search_sort_descending
    }

@Composable
internal fun SearchSort.label(): String {
    val field = stringResource(key.labelRes)
    return if (key == SearchSortKey.ORIGINAL) field
    else stringResource(R.string.search_sort_summary, field, stringResource(direction.labelRes))
}

@Composable
internal fun SearchSortMenu(current: SearchSort, onSelect: (SearchSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.search_sort_current, current.label())
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiButton(
            onClick = { expanded = true },
            style = MochiButtonStyle.Tonal,
            minHeight = 36.dp,
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            AppText(label, style = searchCaptionStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            MochiPageIcon(R.drawable.ic_expand_more, modifier = Modifier.size(18.dp))
        }
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        val colors = MiuixTheme.colorScheme
        MiuixIconButton(
            onClick = { expanded = true },
            backgroundColor = colors.secondaryVariant,
            cornerRadius = 12.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiuixText(
                    label,
                    color = colors.onSecondaryVariant,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                MiuixIcon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp), colors.onSecondaryVariant)
            }
        }
    } else {
        AssistChip(
            onClick = { expanded = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp)) },
        )
    }
    if (expanded) SearchSortSheet(current, onSelect, onDismiss = { expanded = false })
}

/** 搜索三页签和设置共用，选择即时生效。 */
@Composable
internal fun SearchSortSheet(current: SearchSort, onSelect: (SearchSort) -> Unit, onDismiss: () -> Unit) {
    val mode = LocalUiMode.current
    AppSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = if (mode == DesignStyle.MATERIAL) 0.dp else 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(stringResource(R.string.search_sort_key), Modifier.weight(1f), style = searchTitleStyle())
                AppTextButton(onClick = onDismiss) { AppText(stringResource(R.string.search_sort_done)) }
            }
            Column(Modifier.selectableGroup()) {
                SearchSortKey.entries.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { key ->
                            val checked = key == current.key
                            Row(
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    .selectable(selected = checked, role = Role.RadioButton) {
                                        if (!checked) onSelect(current.copy(key = key))
                                    }.padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                when (mode) {
                                    DesignStyle.MOCHI -> MochiRadioButton(selected = checked, onClick = null)
                                    DesignStyle.MIUIX -> MiuixRadioButton(selected = checked, onClick = null)
                                    DesignStyle.MATERIAL -> RadioButton(selected = checked, onClick = null)
                                }
                                AppText(stringResource(key.labelRes))
                            }
                        }
                    }
                }
            }
            if (current.key == SearchSortKey.ORIGINAL) {
                AppText(stringResource(R.string.search_sort_original_hint), color = uiPalette().onSurfaceVariant)
            } else {
                AppText(stringResource(R.string.search_sort_direction), style = searchTitleStyle())
                SortDirectionControl(current.direction) { onSelect(current.copy(direction = it)) }
            }
        }
    }
}

@Composable
private fun SortDirectionControl(current: SortDirection, onSelect: (SortDirection) -> Unit) {
    val directions = SortDirection.entries
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiSegmentedControl(
            selectedIndex = current.ordinal,
            onSelect = { if (it != current.ordinal) onSelect(directions[it]) },
            items = directions.map { stringResource(it.labelRes) }.toImmutableList(),
            modifier = Modifier.fillMaxWidth(),
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixTabRow(
            tabs = directions.map { stringResource(it.labelRes) },
            selectedTabIndex = current.ordinal,
            onTabSelected = { if (it != current.ordinal) onSelect(directions[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            directions.forEachIndexed { index, direction ->
                SegmentedButton(
                    selected = current == direction,
                    onClick = { if (current != direction) onSelect(direction) },
                    shape = SegmentedButtonDefaults.itemShape(index, directions.size),
                    label = { Text(stringResource(direction.labelRes)) },
                )
            }
        }
    }
}
