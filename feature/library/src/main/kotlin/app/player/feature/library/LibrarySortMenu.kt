package app.player.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.player.feature.library.R
import app.player.core.model.SortField
import app.player.ui.common.AppIcons

@Composable
internal fun SortMenuButton(
    sort: SortField,
    asc: Boolean,
    onSort: (SortField, Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(AppIcons.SortIcon, stringResource(R.string.sort))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortField.entries.forEach { field ->
                DropdownMenuItem(
                    text = { Text(sortLabel(field)) },
                    leadingIcon = if (sort == field) {
                        { Icon(AppIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }
                    } else null,
                    onClick = {
                        // U4: tapping the already-active field flips the direction.
                        onSort(field, nextSortDirection(sort, field, asc))
                        expanded = false
                    }
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sort_asc)) },
                leadingIcon = if (asc) {
                    { Icon(AppIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }
                } else null,
                onClick = {
                    onSort(sort, true)
                    expanded = false
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sort_desc)) },
                leadingIcon = if (!asc) {
                    { Icon(AppIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }
                } else null,
                onClick = {
                    onSort(sort, false)
                    expanded = false
                }
            )
        }
    }
}

/** U4: tapping the already-selected sort field toggles asc/desc. */
internal fun nextSortDirection(current: SortField, tapped: SortField, asc: Boolean): Boolean =
    if (current == tapped) !asc else asc

@Composable
private fun sortLabel(field: SortField): String = stringResource(
    when (field) {
        SortField.NAME -> R.string.sort_name
        SortField.DATE -> R.string.sort_date
        SortField.SIZE -> R.string.sort_size
        SortField.DURATION -> R.string.sort_duration
    }
)
