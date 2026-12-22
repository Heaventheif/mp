package app.player.data.repo

import androidx.core.net.toUri

import android.content.Context
import app.player.data.source.MediaRenamer

interface FileRenamer {

    fun isValidName(name: String): Boolean

    fun buildNewName(originalName: String, input: String): String

    fun rename(uri: String, displayName: String): String?

    /** Returns the new URI and the actual display name chosen by the provider. */
    fun renameWithName(uri: String, displayName: String): Pair<String, String>? =
        rename(uri, displayName)?.let { it to displayName }
}

class MediaFileRenamer(private val context: Context) : FileRenamer {

    override fun isValidName(name: String): Boolean = MediaRenamer.isValidName(name)

    override fun buildNewName(originalName: String, input: String): String =
        MediaRenamer.buildNewName(originalName, input)

    override fun rename(uri: String, displayName: String): String? =
        MediaRenamer.rename(context, uri.toUri(), displayName)?.toString()

    override fun renameWithName(uri: String, displayName: String): Pair<String, String>? =
        MediaRenamer.renameWithName(context, uri.toUri(), displayName)
            ?.let { it.first.toString() to it.second }
}
