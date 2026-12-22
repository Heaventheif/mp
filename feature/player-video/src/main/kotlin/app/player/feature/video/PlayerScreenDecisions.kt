package app.player.feature.video

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

internal suspend fun resolveInitialSubDelay(
    perVideoUs: Long?,
    globalDefaultDelay: Flow<Long>
): Long = perVideoUs ?: globalDefaultDelay.first()

internal fun shouldPauseOnScreenOff(
    isVideo: Boolean,
    backgroundAudioEnabled: Boolean
): Boolean = isVideo && !backgroundAudioEnabled
