package app.player.playback.client

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class HoldScopeOwner(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val parent = SupervisorJob()

    fun newScope(): CoroutineScope = CoroutineScope(parent + dispatcher)

    fun cancelAll() {
        parent.cancel()
    }

    val active: Boolean get() = parent.isActive
}
