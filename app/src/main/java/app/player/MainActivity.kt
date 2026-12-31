package app.player

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.player.feature.video.PipStateHolder
import app.player.shell.AppRoot
import app.player.shell.LocaleSyncEffect
import app.player.shell.nav.Screen
import app.player.shell.nav.rememberAppBackStack
import app.player.ui.theme.PlayerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val container: AppContainer by lazy { findContainer() }
    private val leavePause: LeavePauseHandler by lazy { LeavePauseHandler(this, container) }

    private val pip: PipStateHolder get() = container.pipState

    // Survives configuration changes: a pending external play request is not lost.
    private val externalPlay: ExternalPlayViewModel by lazy {
        ViewModelProvider(this)[ExternalPlayViewModel::class.java]
    }

    @Volatile
    private var videoBackgroundAudio: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        if (savedInstanceState?.getBoolean(KEY_INTENT_HANDLED) == true) {
            externalPlay.restoreHandled()
        } else if (externalPlay.request.value == null && !externalPlay.isResolving) {
            // A pending request survived a configuration change: do not resolve twice.
            externalPlay.handleIntent(applicationContext, intent, container.externalPlayResolver)
        }

        val swDp = resources.configuration.smallestScreenWidthDp
        // Skip the portrait lock for external video launches so the player does
        // not flash portrait then rotate to landscape.
        val launchingExternalVideo = intent?.action == Intent.ACTION_VIEW &&
            intent.type?.startsWith("video/") == true
        if (savedInstanceState == null && swDp < 600 && !launchingExternalVideo) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.rootHost.videoBackgroundAudio.collect { videoBackgroundAudio = it }
            }
        }

        setContent {
            PlayerTheme {
                var initial by remember { mutableStateOf<Screen?>(null) }
                LaunchedEffect(Unit) {
                    initial =
                        if (container.rootHost.startupSection.first() == "audio") Screen.AudioLibrary
                        else Screen.VideoLibrary
                }

                val lang by container.rootHost.language.collectAsStateWithLifecycle(initialValue = null)

                LocaleSyncEffect(lang)

                // Wait for the last section: composing a placeholder first flashed the
                // wrong section on launch. A restored back stack still wins over `start`.
                val start = initial ?: return@PlayerTheme
                val backStack = rememberAppBackStack(start)

                AppRoot(
                    backStack = backStack,
                    externalPlay = externalPlay.request,
                    container = container
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        externalPlay.handleIntent(applicationContext, intent, container.externalPlayResolver)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(
            KEY_INTENT_HANDLED,
            externalPlay.intentHandled && externalPlay.request.value == null
        )
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leavePause.pauseVideoIfPlaying(pip, videoBackgroundAudio)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.setInPip(isInPictureInPictureMode)
        // Dismissing the PiP window can report this after onStop, which skipped the pause.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            leavePause.pauseVideoIfPlaying(pip, videoBackgroundAudio)
        }
    }

    override fun onResume() {
        super.onResume()
        pip.setInPip(isInPictureInPictureMode)
    }

    override fun onStop() {
        super.onStop()

        if (!isChangingConfigurations) {
            leavePause.pauseVideoIfPlaying(pip, videoBackgroundAudio)
        }
    }

    companion object {

        private const val KEY_INTENT_HANDLED = "intent_handled"
    }
}
