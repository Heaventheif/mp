package app.player.shell.drawer

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import app.player.ui.theme.IconSize
import app.player.ui.common.AppIcons
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import app.player.R
import app.player.ui.common.DrawerLogo
import app.player.shell.nav.Screen

@Composable
fun AppDrawer(
    current: Screen,
    onSelect: (Screen) -> Unit,
) {
    // Screenshot 2: the drawer was pure #000000 against an identical main
    // background with no visible boundary. surfaceContainerLow plus a hairline
    // trailing divider separates it from the screen behind.
    val hairline = MaterialTheme.colorScheme.outlineVariant
    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.drawBehind {
            val w = 1.dp.toPx()
            // RTL drawers open from the right; the inner edge is then the left one.
            val x = if (layoutDirection == LayoutDirection.Rtl) w / 2f else size.width - w / 2f
            drawLine(
                color = hairline,
                strokeWidth = w,
                start = Offset(x, 0f),
                end = Offset(x, size.height)
            )
        }
    ) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DrawerLogo(Modifier.weight(1f))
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
            label = stringResource(R.string.history),
            icon = AppIcons.History,
            selected = current is Screen.History
        ) {
            onSelect(Screen.History)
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
        // Screenshot 2: without ItemPadding the selected pill hugs the drawer edges.
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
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
