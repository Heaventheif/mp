package app.player.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.player.feature.library.R
import app.player.ui.common.AppIcons

@Composable
fun LibrarySelectionBar(
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose) {
            Icon(AppIcons.Close, stringResource(R.string.clear_selection))
        }
        Text(
            text = stringResource(R.string.selected_count, count),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp)
        )
        IconButton(onClick = onSelectAll, enabled = !allSelected) {
            Icon(AppIcons.SelectAll, stringResource(R.string.select_all))
        }
        IconButton(onClick = onShare) {
            Icon(AppIcons.Share, stringResource(R.string.action_share))
        }
        IconButton(onClick = onDelete) {
            Icon(
                AppIcons.Delete,
                stringResource(R.string.action_delete),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}
