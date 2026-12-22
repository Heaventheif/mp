package app.player.feature.about

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

class AboutFeature(private val appContext: Context) {

    fun viewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            AboutViewModel(
                packageInfo = {
                    val pm = appContext.packageManager
                    val info = pm.getPackageInfo(appContext.packageName, 0)
                    AboutUiState(
                        appName = appContext.applicationInfo.loadLabel(pm).toString(),
                        versionName = info.versionName ?: ""
                    )
                },

                io = kotlinx.coroutines.Dispatchers.IO
            )
        }
    }
}
