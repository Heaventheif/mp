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
    private val uriFactory: (String) -> Uri = { it.toUri() }
) : MediaActions {

    @SuppressLint("NewApi")
    override suspend fun delete(entity: UiMedia): MediaActions.DeleteOutcome =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val uri = uriFactory(entity.uri)
            val outcome: MediaActions.DeleteOutcome = when {
                entity.source == MediaSource.SAF -> {
                    val ok = suspendCatching { DocumentsContract.deleteDocument(resolver, uri) }
                        .getOrDefault(false)
                    if (ok) MediaActions.DeleteOutcome.Done else MediaActions.DeleteOutcome.Failed
                }

                sdkInt >= 30 -> {
                    val request = suspendCatching {
                        MediaStore.createDeleteRequest(resolver, listOf(uri))
                    }.getOrNull()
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
            val (saf, media) = entities.partition { it.source == MediaSource.SAF }
            for (e in saf) {
                val ok =
                    suspendCatching { DocumentsContract.deleteDocument(resolver, uriFactory(e.uri)) }
                        .getOrDefault(false)
                if (ok) done += e.key else failed++
            }
            var consent: MediaActions.DeleteManyOutcome.Consent? = null
            var pending: List<String> = emptyList()
            if (media.isNotEmpty()) {
                if (sdkInt >= 30) {
                    val request = suspendCatching {
                        MediaStore.createDeleteRequest(resolver, media.map { uriFactory(it.uri) })
                    }.getOrNull()
                    if (request != null) {
                        consent = MediaActions.DeleteManyOutcome.Consent(
                            AndroidConsentRequest(request.intentSender), media.map { it.key }
                        )
                    } else failed += media.size
                } else {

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
                        }
                        is DeleteManyFold.AwaitingConsent<*> -> {
                            done += fold.doneKeys
                            failed += fold.failedCount
                            consent = MediaActions.DeleteManyOutcome.Consent(
                                fold.consent as AndroidConsentRequest,
                                listOf(fold.consentKey)
                            )
                            pending = fold.pendingKeys
                        }
                    }
                }
            }
            MediaActions.DeleteManyOutcome(done, consent, failed, pending)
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
