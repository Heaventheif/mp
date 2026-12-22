package app.player.data.prefs

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import java.io.File

class LegacyVideoPrefsCorruptException(cause: Throwable) :
    Exception("legacy video_prefs file is corrupt", cause)

class LegacyVideoPrefsFile(private val file: File) {

    private val failOnCorruption = ReplaceFileCorruptionHandler<Preferences> { ex ->
        throw LegacyVideoPrefsCorruptException(ex)
    }

    suspend fun readEntries(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(
                corruptionHandler = failOnCorruption,
                scope = scope,
                produceFile = { file }
            )
            val prefs = store.data.first()
            val result = LinkedHashMap<String, String>()
            for ((key, value) in prefs.asMap()) {
                val name = key.name
                if (!name.startsWith("v:")) continue
                val mediaKey = name.removePrefix("v:")
                val encoded = value as? String
                    ?: throw LegacyVideoPrefsCorruptException(
                        IllegalStateException("legacy preference '$name' is not a String")
                    )
                result[mediaKey] = encoded
            }
            return result
        } finally {

            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    fun remove(): Boolean {
        if (!file.exists()) return true
        if (file.delete()) return true
        return !file.exists()
    }
}
