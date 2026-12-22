package app.player.data.actions

internal enum class DeleteAttempt { DONE, NEEDS_CONSENT, FAILED }

internal data class DeleteAttemptResult<C>(
    val attempt: DeleteAttempt,
    val consent: C? = null
)

internal sealed interface DeleteManyFold<C> {

    data class Complete<C>(
        val doneKeys: List<String>,
        val failedCount: Int
    ) : DeleteManyFold<C>

    data class AwaitingConsent<C>(
        val doneKeys: List<String>,
        val failedCount: Int,
        val consentKey: String,
        val consent: C,
        val pendingKeys: List<String>
    ) : DeleteManyFold<C>
}

internal suspend fun <C> foldDeleteMany(
    keys: List<String>,
    attempt: suspend (String) -> DeleteAttemptResult<C>
): DeleteManyFold<C> {
    val done = mutableListOf<String>()
    var failed = 0
    keys.forEachIndexed { index, key ->
        val result = attempt(key)
        when (result.attempt) {
            DeleteAttempt.DONE -> done += key
            DeleteAttempt.FAILED -> failed++
            DeleteAttempt.NEEDS_CONSENT -> {
                val consent = result.consent ?: error("consent result without a consent token")
                return DeleteManyFold.AwaitingConsent(
                    doneKeys = done.toList(),
                    failedCount = failed,
                    consentKey = key,
                    consent = consent,

                    pendingKeys = keys.subList(index + 1, keys.size).toList()
                )
            }
        }
    }
    return DeleteManyFold.Complete(done.toList(), failed)
}
