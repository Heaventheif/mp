package app.player.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.player.core.ui.R
import app.player.core.android.StorageAccessChecker
import app.player.core.model.MediaType
import app.player.ui.common.PlayerDialog
import app.player.ui.common.settingsResultAction
import app.player.ui.common.shouldShowIntro
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class AppPermissionsState(
    private val context: Context,

    private val settings: app.player.domain.GeneralSettingsRepository,
    private val libraryRefresh: app.player.domain.MediaLibraryRepository,
    private val appScope: CoroutineScope,
    private val deferredScan: app.player.domain.MediaScanCoordinator,
    private val launchRuntimePermissions: (Array<String>) -> Unit,
    private val openAllFilesSettings: () -> Unit,
    private val openAllFilesSettingsFallback: () -> Unit,

    internal val allFilesSettingsPending: MutableState<Boolean>,
    private val hasRequestedRuntime: () -> Boolean = { false },
    private val shouldShowRationale: (String) -> Boolean = { true },
    private val openAppSettings: () -> Boolean = { false }
) {

    var audioPermGranted by mutableStateOf(StorageAccessChecker.hasMediaPermission(context, MediaType.AUDIO))
        private set
    var videoPermGranted by mutableStateOf(StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO))
        private set

    var showIntro by mutableStateOf(false)
        private set

    var permReady by mutableStateOf(StorageAccessChecker.hasAnyMediaPermission(context))
        private set

    var partialVideoAccess by mutableStateOf(StorageAccessChecker.hasPartialVideoAccess(context))
        private set

    fun dismissIntro() {
        showIntro = false
        appScope.launch { settings.setPermIntroShown() }
    }

    fun refreshGrantedFlags() {
        audioPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.AUDIO)
        videoPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO)
        partialVideoAccess = StorageAccessChecker.hasPartialVideoAccess(context)
    }

    /** Android 14+: lets the user change which videos the app can read. */
    fun reselectVideos() {
        launchRuntimePermissions(StorageAccessChecker.videoReselectPermissions())
    }

    fun refreshPermissionState() {
        audioPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.AUDIO)
        videoPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO)
        partialVideoAccess = StorageAccessChecker.hasPartialVideoAccess(context)
        appScope.launch { libraryRefresh.refresh() }
    }

    fun onAllFilesSettingsResult() {
        if (!allFilesSettingsPending.value) return
        allFilesSettingsPending.value = false
        if (settingsResultAction(
                allFilesAccessGranted = StorageAccessChecker.hasAllFilesAccess(context),
                scopedFallback = StorageAccessChecker.scopedStorageFallbackPermissions()
            )
        ) {
            launchRuntimePermissions(StorageAccessChecker.scopedStorageFallbackPermissions())
        } else {
            // All Files Access was granted (or no scoped fallback exists): refresh the
            // library immediately instead of waiting for the 15s deferred-resume cooldown.
            refreshPermissionState()
        }
    }

    fun onRuntimePermissionsResult() {
        refreshPermissionState()
    }

    fun requestPermissions() {
        if (StorageAccessChecker.needsAllFilesSettings()) {
            if (StorageAccessChecker.hasAllFilesAccess(context)) {
                refreshPermissionState()
                return
            }
            allFilesSettingsPending.value = true
            val opened = app.player.core.suspendCatching { openAllFilesSettings() }.isSuccess
            if (!opened) {

                val fallbackOpened =
                    app.player.core.suspendCatching { openAllFilesSettingsFallback() }.isSuccess
                if (!fallbackOpened) {
                    allFilesSettingsPending.value = false
                    val fallback = StorageAccessChecker.scopedStorageFallbackPermissions()
                    if (fallback.isNotEmpty()) launchRuntimePermissions(fallback)
                    else launchRuntimePermissions(StorageAccessChecker.requiredMediaPermissions())
                }
            }
        } else {
            val required = StorageAccessChecker.requiredMediaPermissions()
            // "Don't ask again": the system dialog closes at once, so send the user
            // to the app settings page instead of a request that cannot succeed.
            val rationale = required.any { shouldShowRationale(it) }
            if (app.player.ui.common.permanentlyDenied(
                    hasRequestedRuntime(), StorageAccessChecker.hasAnyMediaPermission(context), rationale
                ) && openAppSettings()
            ) return
            launchRuntimePermissions(required)
        }
    }

    suspend fun onFirstLaunch() {
        audioPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.AUDIO)
        videoPermGranted = StorageAccessChecker.hasMediaPermission(context, MediaType.VIDEO)
        partialVideoAccess = StorageAccessChecker.hasPartialVideoAccess(context)
        val introShown = settings.permIntroShownNow()
        if (shouldShowIntro(introShown, StorageAccessChecker.hasAnyMediaPermission(context))) showIntro = true
        permReady = true
        deferredScan.requestStartupScan()
    }
}

@Composable
fun rememberAppPermissionsState(

    settings: app.player.domain.GeneralSettingsRepository,
    libraryRefresh: app.player.domain.MediaLibraryRepository,
    appScope: CoroutineScope,
    deferredScan: app.player.domain.MediaScanCoordinator
): AppPermissionsState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val stateRef = remember { mutableStateOf<AppPermissionsState?>(null) }

    val allFilesSettingsPending = rememberSaveable { mutableStateOf(false) }
    val runtimeRequested = rememberSaveable { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { stateRef.value?.onRuntimePermissionsResult() }

    val allFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { stateRef.value?.onAllFilesSettingsResult() }

    val state = remember {
        AppPermissionsState(
            context, settings, libraryRefresh, appScope, deferredScan,
            launchRuntimePermissions = { perms ->
                runtimeRequested.value = true
                permLauncher.launch(perms)
            },
            openAllFilesSettings = {
                allFilesLauncher.launch(StorageAccessChecker.allFilesAccessIntent(context))
            },
            openAllFilesSettingsFallback = {
                allFilesLauncher.launch(StorageAccessChecker.allFilesAccessFallbackIntent())
            },

            allFilesSettingsPending = allFilesSettingsPending,
            hasRequestedRuntime = { runtimeRequested.value },
            shouldShowRationale = { perm ->
                (context as? Activity)?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, perm) } ?: true
            },
            openAppSettings = {
                app.player.core.suspendCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.isSuccess
            }
        )
    }
    stateRef.value = state

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.refreshGrantedFlags()

                deferredScan.requestResumeScan()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        state.onFirstLaunch()
    }
    return state
}

@Composable
fun AppPermissionsIntroDialog(state: AppPermissionsState) {
    if (state.showIntro) {
        PlayerDialog(
            onDismiss = { state.dismissIntro() },
            title = stringResource(R.string.perm_title),
            confirmLabel = stringResource(R.string.perm_grant),
            // M15: an explicit Later button instead of a dismiss-only dim tap.
            dismissLabel = stringResource(R.string.perm_later),
            onConfirm = { state.requestPermissions() }
        ) {
            Text(stringResource(R.string.perm_text))
        }
    }
}
