package app.player.shell

import androidx.compose.runtime.mutableStateOf
import app.player.R
import app.player.core.ConsentRequest
import app.player.core.android.AndroidConsentRequest
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.player.core.model.MediaSource
import app.player.core.model.MediaType
import app.player.core.model.UiMedia
import app.player.domain.MediaActions
import app.player.domain.MediaFileGateway
import app.player.domain.usecase.DeleteMediaUseCase
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import org.junit.Assert.assertTrue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Mass-delete single-flight: concurrent confirmations must start one batch,
 * and the guard must reset after the batch completes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaActionsCoordinatorTest {

    private val messages = java.util.concurrent.CopyOnWriteArrayList<Int>()
    private val noConsentScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        noConsentScopes.forEach { it.cancel() }
        noConsentScopes.clear()
        Dispatchers.resetMain()
        messages.clear()
    }

    private class BlockingMediaActions : MediaActions {
        val calls = AtomicInteger(0)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)

        @Volatile
        var gate = CompletableDeferred<Unit>()

        override suspend fun deleteMany(entities: List<UiMedia>): MediaActions.DeleteManyOutcome {
            calls.incrementAndGet()
            val now = active.incrementAndGet()
            maxActive.updateAndGet { maxOf(it, now) }
            try {
                gate.await()
            } finally {
                active.decrementAndGet()
            }
            return MediaActions.DeleteManyOutcome(
                doneKeys = emptyList(),
                consent = null,
                failedCount = 0
            )
        }

        override suspend fun delete(entity: UiMedia): MediaActions.DeleteOutcome =
            MediaActions.DeleteOutcome.Done

        override suspend fun rename(
            entity: UiMedia,
            newName: String,
            isRetry: Boolean
        ): MediaActions.RenameOutcome = MediaActions.RenameOutcome.Failed
    }

    private class FakeMediaFileGateway : MediaFileGateway {
        override suspend fun removeManyFromDb(keys: List<String>) {}
        override suspend fun byKey(key: String): UiMedia? = null
        override suspend fun byKeys(keys: List<String>): List<UiMedia> = emptyList()
        override suspend fun deleteMediaAndPlaybackState(key: String) {}
    }

    private fun media(key: String): UiMedia = UiMedia(
        key = key,
        type = MediaType.AUDIO,
        uri = "content://media/$key",
        displayName = "$key.mp3",
        durationMs = 1_000L,
        sizeBytes = 10L,
        dateModifiedSec = 0L,
        mime = "audio/mpeg",
        volume = "external_primary",
        source = MediaSource.MEDIA_STORE
    )

    private fun uiState(): MediaActionsUiState = MediaActionsUiState(
        deleteTarget = mutableStateOf(null),
        renameTarget = mutableStateOf(null),
        pendingDeleteKey = mutableStateOf<String?>(null),
        pendingRenameKey = mutableStateOf<String?>(null),
        pendingRenameName = mutableStateOf<String?>(null),
        retryRenameKey = mutableStateOf<String?>(null),
        retryRenameName = mutableStateOf<String?>(null),
        deleteManyTarget = mutableStateOf(emptyList()),
        pendingDeleteManyKeys = mutableStateOf<String?>(null),
        pendingDeleteManyResumeKeys = mutableStateOf<String?>(null),
        deletePathHint = mutableStateOf<String?>(null),
        deleteHiddenCopies = mutableStateOf(false),
        deleteManyHiddenCopies = mutableStateOf(false)
    )

    private fun coordinator(
        mediaActions: MediaActions,
        scope: CoroutineScope,
        state: MediaActionsUiState = uiState()
    ): MediaActionsCoordinator = MediaActionsCoordinator(
        deleteMedia = DeleteMediaUseCase(FakeMediaFileGateway()),
        mediaActions = mediaActions,
        removeQueuedItem = {},
        onItemRenamed = { _, _ -> },
        scope = scope,
        showMessageRes = { res, _ -> messages += res },
        requestDeleteConsent = { _ -> },
        requestWriteConsent = { _ -> },
        launchShareChooser = { _, _ -> },
        shareChooserTitle = { "" },
        state = state,
        sdkInt = 34
    )

    private object NoSenderConsent : ConsentRequest

    private fun noConsentCoordinator(
        mediaActions: MediaActions,
        state: MediaActionsUiState
    ): MediaActionsCoordinator {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        noConsentScopes += scope
        return coordinator(mediaActions, scope, state)
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(1)
        }
    }

    @Test
    fun `concurrent performDeleteMany starts one batch and resets guard`() = runBlocking {
        val fake = BlockingMediaActions()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            repeat(ROUNDS) { round ->
                val localCoordinator = coordinator(fake, scope)
                val gate = CompletableDeferred<Unit>()
                fake.gate = gate
                fake.calls.set(0)
                fake.maxActive.set(0)
                val start = CyclicBarrier(THREADS)
                val futures = (1..THREADS).map {
                    pool.submit {
                        start.await()
                        localCoordinator.performDeleteMany(listOf(media("a"), media("b")))
                    }
                }
                futures.forEach { it.get(5, TimeUnit.SECONDS) }

                awaitCondition { fake.active.get() > 0 }
                assertEquals("round $round active", 1, fake.active.get())
                gate.complete(Unit)
                awaitCondition { fake.active.get() == 0 }
                Thread.sleep(5)

                assertEquals("round $round calls", 1, fake.calls.get())
                assertEquals("round $round concurrency", 1, fake.maxActive.get())
            }

            // Guard resets after completion: a later request runs again.
            val resetCoordinator = coordinator(fake, scope)
            fake.gate = CompletableDeferred(Unit).apply { complete(Unit) }
            fake.calls.set(0)
            fake.maxActive.set(0)
            resetCoordinator.performDeleteMany(listOf(media("c")))
            awaitCondition { fake.calls.get() >= 1 && fake.active.get() == 0 }
            Thread.sleep(5)
            assertEquals(1, fake.calls.get())
            resetCoordinator.performDeleteMany(listOf(media("d")))
            awaitCondition { fake.calls.get() >= 2 && fake.active.get() == 0 }
            Thread.sleep(5)
            assertEquals(2, fake.calls.get())
        } finally {
            pool.shutdownNow()
            scope.cancel()
        }
    }

    @Test
    fun `null consent sender clears delete-many pending state and reports failure`() = runBlocking {
        val fake = object : MediaActions {
            override suspend fun deleteMany(entities: List<UiMedia>) =
                MediaActions.DeleteManyOutcome(
                    doneKeys = emptyList(),
                    consent = MediaActions.DeleteManyOutcome.Consent(NoSenderConsent, entities.map { it.key }),
                    failedCount = 0
                )

            override suspend fun delete(entity: UiMedia) = MediaActions.DeleteOutcome.Done

            override suspend fun rename(entity: UiMedia, newName: String, isRetry: Boolean) =
                MediaActions.RenameOutcome.Failed
        }
        val state = uiState()
        val coordinator = noConsentCoordinator(fake, state)

        coordinator.performDeleteMany(listOf(media("a")))
        awaitCondition { messages.isNotEmpty() }

        assertNull(state.pendingDeleteManyKeys.value)
        assertNull(state.pendingDeleteManyResumeKeys.value)
        assertEquals(listOf(R.string.delete_failed), messages)
    }

    @Test
    fun `null consent sender clears rename pending state and reports failure`() = runBlocking {
        val fake = object : MediaActions {
            override suspend fun deleteMany(entities: List<UiMedia>) =
                MediaActions.DeleteManyOutcome(emptyList(), null, 0)

            override suspend fun delete(entity: UiMedia) = MediaActions.DeleteOutcome.Done

            override suspend fun rename(entity: UiMedia, newName: String, isRetry: Boolean) =
                MediaActions.RenameOutcome.NeedsConsent(NoSenderConsent)
        }
        val state = uiState()
        val coordinator = noConsentCoordinator(fake, state)

        coordinator.performRename(media("a"), "new.mp3")
        awaitCondition { messages.isNotEmpty() }

        assertNull(state.pendingRenameKey.value)
        assertNull(state.pendingRenameName.value)
        assertEquals(listOf(R.string.rename_failed), messages)
    }

    @Test
    fun `separator and backslash characters survive saved state encoding`() {
        val weirdKey = "content://media/a\u001Fb\\c\u001Ed"
        val item = media(weirdKey).copy(
            displayName = "na\u001Fme.mp3",
            folderPath = "Movies/\\x\u001F"
        )
        assertEquals(item, decodeUiMediaItem(encodeUiMediaItem(item)))
        assertEquals(
            listOf(weirdKey, "other"),
            decodeMediaKeys(encodeMediaKeys(listOf(item, media("other"))))
        )
    }

    @Test
    fun `cancelled bulk consent deletes no SAF file and releases the lock`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val sender = PendingIntent.getActivity(
            app, 0, Intent(), PendingIntent.FLAG_IMMUTABLE
        ).intentSender
        val fake = object : MediaActions {
            val deleted = CopyOnWriteArrayList<String>()
            override suspend fun deleteMany(entities: List<UiMedia>) =
                MediaActions.DeleteManyOutcome(
                    doneKeys = emptyList(),
                    consent = MediaActions.DeleteManyOutcome.Consent(
                        AndroidConsentRequest(sender),
                        entities.filter { it.source == MediaSource.MEDIA_STORE }.map { it.key }
                    ),
                    failedCount = 0,
                    pendingKeys = emptyList(),
                    deferredSafKeys = entities.filter { it.source == MediaSource.SAF }.map { it.key }
                )

            override suspend fun delete(entity: UiMedia): MediaActions.DeleteOutcome {
                deleted += entity.key
                return MediaActions.DeleteOutcome.Done
            }

            override suspend fun rename(entity: UiMedia, newName: String, isRetry: Boolean) =
                MediaActions.RenameOutcome.Failed
        }
        val state = uiState()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        noConsentScopes += scope
        val coord = MediaActionsCoordinator(
            deleteMedia = DeleteMediaUseCase(FakeMediaFileGateway()),
            mediaActions = fake,
            removeQueuedItem = {},
            onItemRenamed = { _, _ -> },
            scope = scope,
            showMessageRes = { res, _ -> messages += res },
            requestDeleteConsent = { _ -> },
            requestWriteConsent = { _ -> },
            launchShareChooser = { _, _ -> },
            shareChooserTitle = { "" },
            state = state,
            sdkInt = 34
        )
        val safItem = media("saf-1").copy(source = MediaSource.SAF, uri = "content://tree/saf-1")
        val mediaItem = media("media-1")
        coord.performDeleteMany(listOf(safItem, mediaItem))
        awaitCondition { state.pendingDeleteManySafKeys.value != null }
        assertTrue(fake.deleted.isEmpty())
        coord.onDeleteConsentResult(Activity.RESULT_CANCELED)
        awaitCondition { messages.isNotEmpty() }
        assertEquals(listOf(R.string.delete_cancelled), messages.toList())
        assertTrue("no SAF file may be deleted after a cancelled consent", fake.deleted.isEmpty())
        assertNull(state.pendingDeleteManySafKeys.value)
        assertNull(state.pendingDeleteManyKeys.value)
        // Lock released: a new batch is accepted.
        coord.performDeleteMany(listOf(safItem, mediaItem))
        awaitCondition { state.pendingDeleteManySafKeys.value != null }
        assertTrue(fake.deleted.isEmpty())
    }

    private companion object {
        const val THREADS = 8
        const val ROUNDS = 20
    }
}
