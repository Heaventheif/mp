package app.player.core.android

import android.util.Log
import app.player.core.log.AppLogger

class AndroidAppLogger : AppLogger {

    override fun warn(tag: String, message: String, error: Throwable?) {
        if (error != null) Log.w(tag, message, error) else Log.w(tag, message)
    }

    override fun debug(tag: String, message: String, error: Throwable?) {
        if (error != null) Log.d(tag, message, error) else Log.d(tag, message)
    }
}
