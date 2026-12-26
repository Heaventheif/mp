package app.player.core.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.player.core.model.MediaType

object StorageAccessChecker {

    fun requiredMediaPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 30 -> emptyArray()
        Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        else -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
    }

    fun scopedStorageFallbackPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO
        )
        Build.VERSION.SDK_INT >= 30 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        else -> emptyArray()
    }

    fun needsAllFilesSettings(): Boolean = Build.VERSION.SDK_INT >= 30

    fun hasAllFilesAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasAllFilesManagerGrant(): Boolean =
        Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    fun hasAnyMediaPermission(context: Context): Boolean =
        hasAllFilesAccess(context) ||
            hasPartialVideoAccess(context) ||
            scopedStorageFallbackPermissions().any { granted(context, it) }

    /** Android 14+ partial access: only user-selected videos are readable. */
    fun hasPartialVideoAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 &&
            granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) &&
            !granted(context, Manifest.permission.READ_MEDIA_VIDEO)

    /** Re-opens the Android 14+ photo/video picker to change the selected videos. */
    fun videoReselectPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> requiredMediaPermissions()
    }

    fun hasScopedMediaPermission(context: Context, type: MediaType): Boolean {
        val perms = when (type) {
            MediaType.VIDEO -> if (Build.VERSION.SDK_INT >= 33)
                arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            MediaType.AUDIO -> if (Build.VERSION.SDK_INT >= 33)
                arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (perms.any { granted(context, it) }) return true
        // Android 14+ "Select photos and videos": MediaStore serves the user-selected videos.
        return type == MediaType.VIDEO && Build.VERSION.SDK_INT >= 34 &&
            granted(context, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
    }

    fun hasMediaPermission(context: Context, type: MediaType): Boolean =
        hasAllFilesAccess(context) || hasScopedMediaPermission(context, type)

    fun allFilesAccessIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            "package:${context.packageName}".toUri()
        )

    fun allFilesAccessFallbackIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
