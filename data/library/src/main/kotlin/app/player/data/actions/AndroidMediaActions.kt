package app.player.data.actions

import android.annotation.SuppressLint
import android.app.RecoverableSecurityException
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import app.player.core.android.AndroidConsentRequest
import app.player.core.suspendCatching
import app.player.core.model.MediaSource
import app.player.core.model.UiMedia
import app.player.data.repo.ExtensionChangeRename
import app.player.data.repo.InvalidRenameName
import app.player.data.repo.LibraryRepo
import app.player.data.repo.SameRenameName
import app.player.data.repo.toUiMedia
import app.player.data.source.MediaRenamer
import app.player.domain.MediaActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidMediaActions(
    private val context: Context,
    private val libraryRepo: LibraryRepo,

    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val uriFactory: (String) -> Uri = { it.toUri() },

    // Seams for tests: the MediaStore consent request and the SAF document
    // deletion are system calls that cannot run on the JVM.
    private val deleteRequestFactory: (List<Uri>) -> android.app.PendingIntent? = { uris ->
        suspendCatching {
            MediaStore.createDeleteRequest(context.contentResolver, uris)
        }.getOrNull()
    },
    private val safDelete: (Uri) -> Boolean = { uri ->
        suspendCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
    },
    private val filesRowDelete: (Uri) -> Boolean = { uri ->
        suspendCatching {
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }
) : MediaActions {

    // Rows the scanner took from MediaStore.Files (content://media/<volume>/file/<id>).
    // createDeleteRequest rejects them and fails the whole request, so on API 30+
    // they are deleted directly; without the access to do so the delete fails.
    private fun isFilesRow(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY && uri.pathSegments.getOrNull(1) == "file"

    private fun needsDirectDelete(entity: UiMedia): Boolean =
        entity.source == MediaSource.SAF ||
            (sdkInt >= 30 && isFilesRow(uriFactory(entity.uri)))

    private fun deleteDirect(entity: UiMedia): Boolean {
        val uri = uriFactory(entity.uri)
        return if (entity.source == MediaSource.SAF) safDelete(uri) else filesRowDelete(uri)
    }

    @SuppressLint("NewApi")
    override suspend fun delete(entity: UiMedia): MediaActions.DeleteOutcome =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val uri = uriFactory(entity.uri)
            val outcome: MediaActions.DeleteOutcome = when {
                needsDirectDelete(entity) -> {
                    val ok = deleteDirect(entity)
                    if (ok) MediaActions.DeleteOutcome.Done else MediaActions.DeleteOutcome.Failed
                }

                sdkInt >= 30 -> {
                    val request = suspendCatching { deleteRequestFactory(listOf(uri)) }.getOrNull()
                    if (request != null)
                        MediaActions.DeleteOutcome.NeedsConsent(AndroidConsentRequest(request.intentSender))
                    else MediaActions.DeleteOutcome.Failed
                }

                sdkInt == 29 -> {
                    try {
                        if (resolver.delete(uri, null, null) > 0) MediaActions.DeleteOutcome.Done
                        else MediaActions.DeleteOutcome.Failed
                    } catch (e: Exception) {
                        val sender = (e as? RecoverableSecurityException)
                            ?.userAction?.actionIntent?.intentSender
                        if (sender != null)
                            MediaActions.DeleteOutcome.NeedsConsent(AndroidConsentRequest(sender))
                        else MediaActions.DeleteOutcome.Failed
                    }
                }

                else -> {
                    val count = suspendCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
                    if (count > 0) MediaActions.DeleteOutcome.Done
                    else MediaActions.DeleteOutcome.Failed
                }
            }
            outcome
        }

    @SuppressLint("NewApi")
    override suspend fun deleteMany(entities: List<UiMedia>): MediaActions.DeleteManyOutcome =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val done = mutableListOf<String>()
            var failed = 0
            // "direct" items need no consent dialog: SAF documents and, on API 30+, Files rows.
            val (direct, media) = entities.partition { needsDirectDelete(it) }
            var consent: MediaActions.DeleteManyOutcome.Consent? = null
            var pending: List<String> = emptyList()
            var deferredSaf: List<String> = emptyList()

            suspend fun deleteDirectNow() {
                for (e in direct) {
                    val ok = deleteDirect(e)
                    if (ok) done += e.key else failed++
                }
            }

            if (media.isNotEmpty() && sdkInt >= 30) {
                val request = suspendCatching {
                    deleteRequestFactory(media.map { uriFactory(it.uri) })
                }.getOrNull()
                if (request != null) {
                    // Direct items are deleted only after the MediaStore consent returns OK.
                    consent = MediaActions.DeleteManyOutcome.Consent(
                        AndroidConsentRequest(request.intentSender), media.map { it.key }
                    )
                    deferredSaf = direct.map { it.key }
                } else {
                    failed += media.size
                    deleteDirectNow()
                }
            } else if (media.isNotEmpty()) {
                val byKey = media.associateBy { it.key }
                when (val fold = foldDeleteMany(media.map { it.key }) { key ->
                    val e = byKey.getValue(key)
                    val outcome = suspendCatching {
                        val n = resolver.delete(uriFactory(e.uri), null, null)
                        if (n > 0) MediaActions.DeleteOutcome.Done
                        else MediaActions.DeleteOutcome.Failed
                    }.getOrElse { t ->
                        val sender = if (sdkInt >= 29) {
                            (t as? RecoverableSecurityException)
                                ?.userAction?.actionIntent?.intentSender
                        } else null
                        if (sender != null)
                            MediaActions.DeleteOutcome.NeedsConsent(AndroidConsentRequest(sender))
                        else MediaActions.DeleteOutcome.Failed
                    }
                    when (outcome) {
                        MediaActions.DeleteOutcome.Done ->
                            DeleteAttemptResult(DeleteAttempt.DONE)
                        is MediaActions.DeleteOutcome.NeedsConsent ->
                            DeleteAttemptResult(DeleteAttempt.NEEDS_CONSENT, outcome.consent)
                        else ->
                            DeleteAttemptResult(DeleteAttempt.FAILED)
                    }
                }) {
                    is DeleteManyFold.Complete<*> -> {
                        done += fold.doneKeys
                        failed += fold.failedCount
                        deleteDirectNow()
                    }
                    is DeleteManyFold.AwaitingConsent<*> -> {
                        done += fold.doneKeys
                        failed += fold.failedCount
                        consent = MediaActions.DeleteManyOutcome.Consent(
                            fold.consent as AndroidConsentRequest,
                            listOf(fold.consentKey)
                        )
                        pending = fold.pendingKeys
                        // On API 29 consent is per item: keep the SAF files until it is granted.
                        deferredSaf = direct.map { it.key }
                    }
                }
            } else {
                deleteDirectNow()
            }
            MediaActions.DeleteManyOutcome(done, consent, failed, pending, deferredSaf)
        }

    @SuppressLint("NewApi")
    override suspend fun rename(
        entity: UiMedia,
        newName: String,
        isRetry: Boolean
    ): MediaActions.RenameOutcome {

        val result = suspendCatching {

            libraryRepo.renameByKey(entity.key, newName).getOrThrow()
        }
        val newEntity = result.getOrNull()
        if (newEntity != null) return MediaActions.RenameOutcome.Done(newEntity.toUiMedia())
        val outcome: MediaActions.RenameOutcome = when (val e = result.exceptionOrNull()) {
            is SameRenameName -> MediaActions.RenameOutcome.SameName
            is InvalidRenameName -> MediaActions.RenameOutcome.InvalidName
            is ExtensionChangeRename -> MediaActions.RenameOutcome.ExtensionChanged

            is RecoverableSecurityException if sdkInt >= 29 ->
                if (isRetry) MediaActions.RenameOutcome.Failed
                else MediaActions.RenameOutcome.NeedsConsent(
                    AndroidConsentRequest(e.userAction.actionIntent.intentSender)
                )

            is SecurityException ->

                if (sdkInt >= 30 && !isRetry) {
                    val sender = MediaRenamer.createWriteRequest(context, uriFactory(entity.uri))
                    if (sender != null)
                        MediaActions.RenameOutcome.NeedsConsent(AndroidConsentRequest(sender))
                    else MediaActions.RenameOutcome.Failed
                } else MediaActions.RenameOutcome.Failed

            else -> MediaActions.RenameOutcome.Failed
        }
        return outcome
    }
}
