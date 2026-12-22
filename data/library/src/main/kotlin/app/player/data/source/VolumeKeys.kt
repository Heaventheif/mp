package app.player.data.source

import app.player.core.android.StorageVolumeHelper

object VolumeKeys {

    const val LEGACY_MERGED_VOLUME = "external"

    fun isLegacyMergedVolume(volume: String): Boolean = volume == LEGACY_MERGED_VOLUME

    fun stripStorageRoot(dir: String): String = StorageVolumeHelper.stripStorageRoot(dir)

    fun primaryVolume(): String = StorageVolumeHelper.primaryVolume()
}
