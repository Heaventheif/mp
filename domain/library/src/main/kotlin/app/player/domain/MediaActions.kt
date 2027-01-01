package app.player.domain

import app.player.core.ConsentRequest
import app.player.core.model.UiMedia

interface MediaActions {

    sealed interface DeleteOutcome {
        data object Done : DeleteOutcome
        data class NeedsConsent(val consent: ConsentRequest) : DeleteOutcome
        data object Failed : DeleteOutcome
    }

    data class DeleteManyOutcome(
        val doneKeys: List<String>,
        val consent: Consent?,
        val failedCount: Int,

        val pendingKeys: List<String> = emptyList(),

        // Keys deleted without a dialog (SAF, MediaStore.Files rows), held until the consent returns OK.
        val deferredSafKeys: List<String> = emptyList()
    ) {
        data class Consent(val consent: ConsentRequest, val keys: List<String>)
    }

    sealed interface RenameOutcome {
        data class Done(val renamed: UiMedia) : RenameOutcome
        data object SameName : RenameOutcome
        data object InvalidName : RenameOutcome
        data object ExtensionChanged : RenameOutcome
        data class NeedsConsent(val consent: ConsentRequest) : RenameOutcome
        data object Failed : RenameOutcome
    }

    suspend fun delete(entity: UiMedia): DeleteOutcome

    suspend fun deleteMany(entities: List<UiMedia>): DeleteManyOutcome

    suspend fun rename(
        entity: UiMedia,
        newName: String,
        isRetry: Boolean = false
    ): RenameOutcome
}
