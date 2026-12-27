package com.masgzy.anything.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.SearchSort
import com.masgzy.anything.ui.theme.LocalUiMode
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

@get:StringRes
internal val SearchSort.labelRes: Int
    get() = when (this) {
        SearchSort.NAME_ASCENDING -> R.string.search_sort_name_ascending
        SearchSort.NAME_DESCENDING -> R.string.search_sort_name_descending
        SearchSort.MODIFIED_ASCENDING -> R.string.search_sort_modified_ascending
        SearchSort.MODIFIED_DESCENDING -> R.string.search_sort_modified_descending
    }

@Composable
internal fun SearchSortMenu(current: SearchSort, onSelect: (SearchSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.search_sort_current, stringResource(current.labelRes))
    val options = SearchSort.entries
    val dismiss = { expanded = false }
    val select: (SearchSort) -> Unit = { sort ->
        dismiss()
        if (sort != current) onSelect(sort)
    }
    Box {
        if (LocalUiMode.current == DesignStyle.MIUIX) {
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
            WindowListPopup(
                show = expanded,
                alignment = PopupPositionProvider.Align.End,
                enableWindowDim = false,
                onDismissRequest = dismiss,
            ) {
                val dropdownColors = DropdownDefaults.dropdownColors()
                options.forEachIndexed { index, option ->
                    DropdownImpl(
                        item = DropdownItem(text = stringResource(option.labelRes)),
                        optionSize = options.size,
                        isSelected = option == current,
                        index = index,
                        dropdownColors = dropdownColors,
                        onSelectedIndexChange = { select(option) },
                    )
                }
            }
        } else {
            AssistChip(
                onClick = { expanded = true },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp)) },
            )
            DropdownMenu(expanded = expanded, onDismissRequest = dismiss) {
                options.forEach { option ->
                    val checked = current == option
                    DropdownMenuItem(
                        text = { Text(stringResource(option.labelRes)) },
                        onClick = { select(option) },
                        modifier = Modifier.semantics { selected = checked },
                        leadingIcon = {
                            if (checked) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp))
                            else Spacer(Modifier.size(20.dp))
                        },
                    )
                }
            }
        }
    }
}
