package app.player.data.repo

import android.net.Uri
import app.player.data.source.SubtitleFinder
import app.player.domain.AutoSubtitleFinder
import app.player.domain.AutoSubtitleMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidAutoSubtitleFinder(
    private val libraryRepo: LibraryRepo,
    private val finder: SubtitleFinder
) : AutoSubtitleFinder {

    override suspend fun findFor(mediaKey: String, displayName: String?): AutoSubtitleMatch? =
        withContext(Dispatchers.IO) {
            val entity = libraryRepo.entityByKey(mediaKey)
            val match = when {
                entity != null -> finder.findFor(entity)
                displayName != null -> finder.findForUri(Uri.parse(mediaKey), displayName)
                else -> null
            }
            match?.let { AutoSubtitleMatch(uri = it.uri.toString(), label = it.label) }
        }
}
