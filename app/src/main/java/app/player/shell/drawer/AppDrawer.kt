package app.player.shell.drawer

import androidx.compose.foundation.layout.Spacer
import app.player.ui.theme.IconSize
import app.player.ui.common.AppIcons
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.player.R
import app.player.ui.common.DrawerLogo
import app.player.shell.nav.Screen

@Composable
fun AppDrawer(
    current: Screen,
    onSelect: (Screen) -> Unit,
) {
    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier
    ) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DrawerLogo(Modifier.weight(1f))
            androidx.compose.material3.IconButton(onClick = { onSelect(Screen.History) }) {
                Icon(
                    AppIcons.History,
                    contentDescription = stringResource(R.string.history),
                    tint = if (current is Screen.History) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        Spacer(Modifier.height(8.dp))

        DrawerItem(
            label = stringResource(R.string.section_video),
            icon = AppIcons.Video,
            selected = current is Screen.VideoLibrary
        ) {
            onSelect(Screen.VideoLibrary)
        }
        DrawerItem(
            label = stringResource(R.string.section_audio),
            icon = AppIcons.Music,
            selected = current is Screen.AudioLibrary
        ) {
            onSelect(Screen.AudioLibrary)
        }
        DrawerItem(
            label = stringResource(R.string.settings),
            icon = AppIcons.Settings,
            selected = current is Screen.Settings
        ) {
            onSelect(Screen.Settings)
        }

        DrawerItem(
            label = stringResource(R.string.about),
            icon = AppIcons.Info,
            selected = current is Screen.About
        ) {
            onSelect(Screen.About)
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun DrawerItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    NavigationDrawerItem(
        label = {
            Text(
                label,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
            )
        },
        icon = {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(IconSize.standard),
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        selected = selected,
        onClick = onClick,
        colors = NavigationDrawerItemDefaults.colors(
            selectedTextColor = MaterialTheme.colorScheme.primary,
            selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unselectedContainerColor = Color.Transparent,
            unselectedTextColor = MaterialTheme.colorScheme.onSurface
        )
    )
}
