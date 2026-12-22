package app.player.core.log

object NoopAppLogger : AppLogger {
    override fun warn(tag: String, message: String, error: Throwable?) {}
    override fun debug(tag: String, message: String, error: Throwable?) {}
}
