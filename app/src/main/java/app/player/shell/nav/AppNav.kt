package app.player.shell.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

sealed interface Screen {
    data object AudioLibrary : Screen
    data object VideoLibrary : Screen
    data object History : Screen
    data object Settings : Screen
    data object AudioPlayer : Screen
    data object AudioFx : Screen
    data object VideoPlayer : Screen

    data object About : Screen
}

class AppBackStack(initial: Screen) {
    val stack = mutableStateListOf<Screen>(initial)

    val current: Screen get() = stack.last()
    val depth: Int get() = stack.size

    fun openRoot(screen: Screen) {
        stack.clear()
        stack.add(screen)
    }

    fun push(screen: Screen) {
        if (stack.lastOrNull() == screen) return
        stack.add(screen)
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun isFullScreenPlayer(): Boolean =
        current is Screen.AudioPlayer || current is Screen.VideoPlayer || current is Screen.AudioFx
}

/**
 * Drawer selection: root sections replace the stack. About opens on top of the
 * current screen, so its back arrow and the system back return to it.
 */
fun AppBackStack.selectDrawerDestination(screen: Screen) {
    if (screen is Screen.About) push(screen) else openRoot(screen)
}

fun Screen.key(): String = when (this) {
    Screen.AudioLibrary -> "al"
    Screen.VideoLibrary -> "vl"
    Screen.History -> "h"
    Screen.Settings -> "s"
    Screen.AudioPlayer -> "ap"
    Screen.AudioFx -> "fx"
    Screen.VideoPlayer -> "vp"
    Screen.About -> "ab"
}

private fun screenOf(key: String): Screen? = when (key) {
    "al" -> Screen.AudioLibrary
    "vl" -> Screen.VideoLibrary
    "h" -> Screen.History
    "s" -> Screen.Settings
    "ap" -> Screen.AudioPlayer
    "fx" -> Screen.AudioFx
    "vp" -> Screen.VideoPlayer
    "ab" -> Screen.About
    else -> null
}

@Composable
fun rememberAppBackStack(initial: Screen): AppBackStack =
    rememberSaveable(saver = AppBackStackSaver) { AppBackStack(initial) }

private val AppBackStackSaver = listSaver<AppBackStack, String>(
    save = { it.stack.map { s -> s.key() } },
    restore = { ids ->
        val first = screenOf(ids.first()) ?: Screen.VideoLibrary
        AppBackStack(first).apply {
            ids.drop(1).forEach { id -> screenOf(id)?.let(::push) }
        }
    }
)

fun Screen.showsSkeletonWhilePermPending(): Boolean = when (this) {
    Screen.AudioPlayer, Screen.VideoPlayer, Screen.About -> false
    else -> true
}
