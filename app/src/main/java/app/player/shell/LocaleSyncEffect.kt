package app.player.shell

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.os.LocaleListCompat

@Composable
fun LocaleSyncEffect(language: String?) {
    LaunchedEffect(language) {
        val l = language ?: return@LaunchedEffect
        val wanted =
            if (l.isEmpty()) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(l)
        if (AppCompatDelegate.getApplicationLocales() != wanted) {
            AppCompatDelegate.setApplicationLocales(wanted)
        }
    }
}
