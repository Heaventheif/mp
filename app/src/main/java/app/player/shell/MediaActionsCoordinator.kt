package app.player.shell

import app.player.core.model.UiMedia
import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.compose.runtime.MutableState
import app.player.R
import app.player.core.android.asIntentSender
import app.player.core.android.buildShareIntent
import app.player.core.android.buildShareIntentMany
import app.player.domain.MediaActions
import app.player.domain.usecase.DeleteMediaUseCase
import app.player.playback.client.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class MediaActionsUiState(

    val deleteTarget: MutableState<UiMedia?>,
    val renameTarget: MutableState<UiMedia?>,

    val pendingDeleteKey: MutableState<String?>,
    val pendingRenameKey: MutableState<String?>,
    val pendingRenameName: MutableState<String?>,

    val retryRenameKey: MutableState<String?>,
    val retryRenameName: MutableState<String?>,

    val deleteManyTarget: MutableState<List<UiMedia>>,
    val pendingDeleteManyKeys: MutableState<String?>,

    val pendingDeleteManyResumeKeys: MutableState<String?>,

    val deletePathHint: MutableState<String?>,
    val deleteHiddenCopies: MutableState<Boolean>,
    val deleteManyHiddenCopies: MutableState<Boolean>
)

class MediaActionsCoordinator internal constructor(

    private val deleteMedia: DeleteMediaUseCase,
    private val mediaActions: MediaActions,
    private val removeQueuedItem: (String) -> Unit,
    private val onItemRenamed: (String, UiMedia) -> Unit,

    private val scope: CoroutineScope,
    private val showMessageRes: (Int, Array<out Any>) -> Unit,
    private val requestDeleteConsent: (IntentSender) -> Unit,
    private val requestWriteConsent: (IntentSender) -> Unit,

    private val launchShareChooser: (Intent, String) -> Unit,
    private val shareChooserTitle: () -> String,
    internal val state: MediaActionsUiState,
    private val sdkInt: Int
) {

    constructor(
        deleteMedia: DeleteMediaUseCase,
        mediaActions: MediaActions,
        conn: PlayerConnection,
        scope: CoroutineScope,
        showMessageRes: (Int, Array<out Any>) -> Unit,
        requestDeleteConsent: (IntentSender) -> Unit,
        requestWriteConsent: (IntentSender) -> Unit,
        launchShareChooser: (Intent, String) -> Unit,
        shareChooserTitle: () -> String,
        state: MediaActionsUiState,
        // API 29 consent only grants temporary access: the delete must be retried after RESULT_OK.
        sdkInt: Int = android.os.Build.VERSION.SDK_INT
    ) : this(
        deleteMedia = deleteMedia,
        mediaActions = mediaActions,
        removeQueuedItem = conn::removeQueuedItem,
        onItemRenamed = conn::onItemRenamed,
        scope = scope,
        showMessageRes = showMessageRes,
        requestDeleteConsent = requestDeleteConsent,
        requestWriteConsent = requestWriteConsent,
        launchShareChooser = launchShareChooser,
        shareChooserTitle = shareChooserTitle,
        state = state,
        sdkInt = sdkInt
    )

    private val deleteTarget get() = state.deleteTarget
    private val deletePathHint get() = state.deletePathHint
    private val deleteHiddenCopies get() = state.deleteHiddenCopies
    private val renameTarget get() = state.renameTarget
    private val deleteManyTarget get() = state.deleteManyTarget
    private val deleteManyHiddenCopies get() = state.deleteManyHiddenCopies
    private val pendingDeleteKey get() = state.pendingDeleteKey
    private val pendingRenameKey get() = state.pendingRenameKey
    private val pendingRenameName get() = state.pendingRenameName
    private val retryRenameKey get() = state.retryRenameKey
    private val retryRenameName get() = state.retryRenameName
    private val pendingDeleteManyKeys get() = state.pendingDeleteManyKeys
    private val pendingDeleteManyResumeKeys get() = state.pendingDeleteManyResumeKeys

    // U6: guard against duplicate concurrent deletes (double-tap on the confirm
    // button before recomposition clears the dialog).
    private val deleteInFlight = AtomicBoolean(false)

    private val deleteManyInFlight = AtomicBoolean(false)

    private val renameInFlight = AtomicBoolean(false)

    private fun afterDeleted(key: String) {
        scope.launch {
            deleteMedia.cleanupAfterDelete(key)
            removeQueuedItem(key)
        }
    }

    fun onDeleteRequested(entity: UiMedia, pathHint: String? = null, hiddenCopies: Boolean = false) {
        deleteTarget.value = entity
        deletePathHint.value = pathHint
        deleteHiddenCopies.value = hiddenCopies
    }

    fun onDeleteManyRequested(items: List<UiMedia>, hiddenCopies: Boolean = false) {
        if (items.isNotEmpty()) {
            deleteManyTarget.value = items
            deleteManyHiddenCopies.value = hiddenCopies
        }
    }

    fun confirmDelete(target: UiMedia) {
        deletePathHint.value = null
        deleteHiddenCopies.value = false
        performDelete(target)
        deleteTarget.value = null
    }

    fun dismissDelete() {
        deleteTarget.value = null
        deletePathHint.value = null
        deleteHiddenCopies.value = false
    }

    fun confirmDeleteMany(targets: List<UiMedia>) {
        performDeleteMany(targets)
        deleteManyTarget.value = emptyList()
        deleteManyHiddenCopies.value = false
    }

    fun dismissDeleteMany() {
        deleteManyTarget.value = emptyList()
        deleteManyHiddenCopies.value = false
    }

    fun dismissRename() {
        renameTarget.value = null
    }

    fun onRenameRequested(entity: UiMedia) {
        renameTarget.value = entity
    }

    fun performDeleteMany(items: List<UiMedia>) {
        if (items.isEmpty() || !deleteManyInFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                val outcome = mediaActions.deleteMany(items)
                outcome.doneKeys.forEach { afterDeleted(it) }
                var consentUnavailable = false
                outcome.consent?.let { c ->
                    withContext(Dispatchers.Main) {
                        val sender = c.consent.asIntentSender()
                        if (sender != null) {
                            pendingDeleteManyKeys.value = encodeKeyList(c.keys)

                            if (outcome.pendingKeys.isNotEmpty()) {
                                pendingDeleteManyResumeKeys.value =
                                    encodeKeyList(outcome.pendingKeys)
                            }

                            requestDeleteConsent(sender)
                        } else {
                            pendingDeleteManyKeys.value = null
                            pendingDeleteManyResumeKeys.value = null
                            consentUnavailable = true
                        }
                    }
                }
                if (consentUnavailable || outcome.failedCount > 0) notifyUser(R.string.delete_failed)
            } finally {
                deleteManyInFlight.set(false)
            }
        }
    }

    fun shareMany(items: List<UiMedia>) {
        val intent = buildShareIntentMany(items) ?: return
        launchShareChooser(intent, shareChooserTitle())
    }

    fun onDeleteConsentResult(resultCode: Int) {

        val manyKeys = pendingDeleteManyKeys.value
        if (manyKeys != null) {
            pendingDeleteManyKeys.value = null
            val consentKeys = decodeKeyList(manyKeys)
            val resumeKeys = decodeKeyList(pendingDeleteManyResumeKeys.value)
            pendingDeleteManyResumeKeys.value = null
            val plan = deleteManyConsentPlan(consentKeys, resumeKeys, resultCode == Activity.RESULT_OK)
            if (resultCode == Activity.RESULT_OK) {
                scope.launch {
                    var anyFailed = false
                    plan.cleanupKeys.forEach { key ->
                        if (sdkInt < 30) {
                            // Retry the actual delete now that access was granted.
                            val item = deleteMedia.byKey(key)
                            val done = item != null &&
                                mediaActions.delete(item) == MediaActions.DeleteOutcome.Done
                            if (!done) {
                                anyFailed = true
                                return@forEach
                            }
                        }
                        deleteMedia.cleanupAfterDelete(key)
                        removeQueuedItem(key)
                    }
                    if (anyFailed) notifyUser(R.string.delete_failed)

                    val items = itemsInOrder(plan.resumeKeys)
                    if (items.isNotEmpty()) performDeleteMany(items)
                }
            } else {
                notifyUser(R.string.delete_failed)
            }
            return
        }
        val outcome = deleteConsentOutcome(pendingDeleteKey.value, resultCode == Activity.RESULT_OK)
        pendingDeleteKey.value = null
        when (outcome) {
            is DeleteConsentOutcome.Deleted ->
                if (sdkInt < 30) retryDeleteAfterConsent(outcome.key) else afterDeleted(outcome.key)
            DeleteConsentOutcome.Denied -> notifyUser(R.string.delete_failed)
            DeleteConsentOutcome.None -> {}
        }
    }

    /** Resolves many keys with one query while preserving the requested order. */
    private suspend fun itemsInOrder(keys: List<String>): List<UiMedia> {
        if (keys.isEmpty()) return emptyList()
        val found = deleteMedia.byKeys(keys).associateBy { it.key }
        return keys.mapNotNull { found[it] }
    }

    private fun retryDeleteAfterConsent(key: String) {
        scope.launch {
            val item = deleteMedia.byKey(key)
            val done = item != null &&
                mediaActions.delete(item) == MediaActions.DeleteOutcome.Done
            if (done) afterDeleted(key) else notifyUser(R.string.delete_failed)
        }
    }

    fun performDelete(entity: UiMedia) {
        if (!deleteInFlight.compareAndSet(false, true)) return
        pendingDeleteKey.value = entity.key
        scope.launch {
            try {
                when (val outcome = mediaActions.delete(entity)) {
                    MediaActions.DeleteOutcome.Done -> {
                        withContext(Dispatchers.Main) { pendingDeleteKey.value = null }
                        afterDeleted(entity.key)
                    }

                    is MediaActions.DeleteOutcome.NeedsConsent -> withContext(Dispatchers.Main) {

                        val sender = outcome.consent.asIntentSender()
                        if (sender != null) {
                            requestDeleteConsent(sender)
                        } else {
                            pendingDeleteKey.value = null
                            notifyUser(R.string.delete_failed)
                        }
                    }

                    MediaActions.DeleteOutcome.Failed -> {
                        withContext(Dispatchers.Main) { pendingDeleteKey.value = null }
                        notifyUser(R.string.delete_failed)
                    }
                }
            } finally {
                deleteInFlight.set(false)
            }
        }
    }

    fun share(entity: UiMedia) {
        val intent = buildShareIntent(entity) ?: return
        launchShareChooser(intent, entity.displayName)
    }

    fun onRenameConsentResult(resultCode: Int) {
        val outcome = renameConsentOutcome(
            pendingRenameKey.value, pendingRenameName.value, resultCode == Activity.RESULT_OK
        )
        pendingRenameKey.value = null
        pendingRenameName.value = null
        when (outcome) {
            is RenameConsentOutcome.Retry -> {
                retryRenameKey.value = outcome.key
                retryRenameName.value = outcome.name
            }
            RenameConsentOutcome.Denied -> showMessageRes(R.string.rename_failed, emptyArray())
            RenameConsentOutcome.None -> {}
        }
    }

    fun performRename(entity: UiMedia, newName: String, isRetry: Boolean = false) {
        if (!renameInFlight.compareAndSet(false, true)) return
        scope.launch {
          try {
            when (val outcome = mediaActions.rename(entity, newName, isRetry)) {
                is MediaActions.RenameOutcome.Done -> {

                    onItemRenamed(entity.key, outcome.renamed)
                    notifyUser(R.string.rename_done, outcome.renamed.displayName)
                }

                MediaActions.RenameOutcome.SameName ->
                    notifyUser(R.string.rename_same_name)

                MediaActions.RenameOutcome.InvalidName ->
                    notifyUser(R.string.rename_bad_name)

                MediaActions.RenameOutcome.ExtensionChanged ->
                    notifyUser(R.string.rename_extension_changed)

                is MediaActions.RenameOutcome.NeedsConsent -> {
                    withContext(Dispatchers.Main) {
                        val sender = outcome.consent.asIntentSender()
                        if (sender != null) {
                            pendingRenameKey.value = entity.key
                            pendingRenameName.value = newName
                            requestWriteConsent(sender)
                        } else {
                            pendingRenameKey.value = null
                            pendingRenameName.value = null
                            notifyUser(R.string.rename_failed)
                        }
                    }
                }

                MediaActions.RenameOutcome.Failed ->
                    notifyUser(R.string.rename_failed)
            }
          } finally {
              renameInFlight.set(false)
          }
        }
    }

    /**
     * Snapshots and clears the retry request synchronously, then runs the lookup and
     * rename in the coordinator-owned [scope]. The caller (a LaunchedEffect keyed on the
     * retry state) restarts when the state is cleared, so the work must not live in it.
     */
    fun handleRetryRename() {
        val retry = pendingRetryPair(retryRenameKey.value, retryRenameName.value) ?: return
        retryRenameKey.value = null
        retryRenameName.value = null

        scope.launch {
            val entity = deleteMedia.byKey(retry.first)
            if (entity != null) performRename(entity, retry.second, isRetry = true)
            else notifyUser(R.string.rename_failed)
        }
    }

    private fun notifyUser(res: Int, vararg args: Any) {
        scope.launch(Dispatchers.Main.immediate) {
            showMessageRes(res, args)
        }
    }
}

private const val KEY_SEP_CHAR = '\u001F'
private const val KEY_SEP = "$KEY_SEP_CHAR"

internal fun escapeSaveToken(s: String): String {
    if ('\\' !in s && KEY_SEP_CHAR !in s) return s
    return buildString(s.length + 4) {
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                KEY_SEP_CHAR -> append("\\s")
                else -> append(c)
            }
        }
    }
}

internal fun unescapeSaveToken(s: String): String {
    if ('\\' !in s) return s
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            when (s[i + 1]) {
                '\\' -> { sb.append('\\'); i += 2 }
                's' -> { sb.append(KEY_SEP_CHAR); i += 2 }
                else -> { sb.append(c); i++ }
            }
        } else {
            sb.append(c); i++
        }
    }
    return sb.toString()
}

internal fun encodeKeyList(keys: List<String>): String? =
    keys.takeIf { it.isNotEmpty() }?.joinToString(KEY_SEP) { escapeSaveToken(it) }

internal fun decodeKeyList(encoded: String?): List<String> {
    if (encoded.isNullOrEmpty()) return emptyList()
    val separator = KEY_SEP
    return encoded.split(separator)
        .filter { it.isNotEmpty() }
        .map(::unescapeSaveToken)
}

internal sealed interface DeleteConsentOutcome {

    data class Deleted(val key: String) : DeleteConsentOutcome

    object Denied : DeleteConsentOutcome

    object None : DeleteConsentOutcome
}

internal data class DeleteManyConsentPlan(
    val cleanupKeys: List<String>,
    val resumeKeys: List<String>
)

internal fun deleteManyConsentPlan(
    consentKeys: List<String>,
    pendingKeys: List<String>,
    resultOk: Boolean
): DeleteManyConsentPlan =
    if (resultOk) DeleteManyConsentPlan(consentKeys, pendingKeys)
    else DeleteManyConsentPlan(emptyList(), emptyList())

internal sealed interface RenameConsentOutcome {

    data class Retry(val key: String, val name: String) : RenameConsentOutcome

    object Denied : RenameConsentOutcome

    object None : RenameConsentOutcome
}

internal fun deleteConsentOutcome(pendingDeleteKey: String?, resultOk: Boolean): DeleteConsentOutcome {
    val key = pendingDeleteKey ?: return DeleteConsentOutcome.None
    return if (resultOk) DeleteConsentOutcome.Deleted(key) else DeleteConsentOutcome.Denied
}

internal fun renameConsentOutcome(
    pendingRenameKey: String?,
    pendingRenameName: String?,
    resultOk: Boolean
): RenameConsentOutcome {
    val key = pendingRenameKey ?: return RenameConsentOutcome.None
    val name = pendingRenameName ?: return RenameConsentOutcome.None
    return if (resultOk) RenameConsentOutcome.Retry(key, name) else RenameConsentOutcome.Denied
}

internal fun pendingRetryPair(retryRenameKey: String?, retryRenameName: String?): Pair<String, String>? {
    val key = retryRenameKey ?: return null
    val name = retryRenameName ?: return null
    return key to name
}
