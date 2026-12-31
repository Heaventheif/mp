package app.player.feature.video.floating

/**
 * One instance shared by the activity UI and the floating window; released only
 * when neither holds it. Main-thread only.
 */
class SharedResource<T : Any>(
    private val create: () -> T,
    private val release: (T) -> Unit
) {
    private var value: T? = null
    private var uiHolders = 0
    private var floating = false

    fun acquireUi(): T = obtain().also { uiHolders++ }

    fun releaseUi() {
        if (uiHolders > 0) uiHolders--
        releaseIfUnused()
    }

    fun acquireFloating(): T = obtain().also { floating = true }

    fun releaseFloating() {
        floating = false
        releaseIfUnused()
    }

    private fun obtain(): T = value ?: create().also { value = it }

    private fun releaseIfUnused() {
        if (uiHolders > 0 || floating) return
        value?.let(release)
        value = null
    }
}
