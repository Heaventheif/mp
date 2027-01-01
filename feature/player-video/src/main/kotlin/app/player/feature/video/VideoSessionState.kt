package app.player.feature.video

class VideoSessionState {

    /** True while the full-screen video player is composed. */
    @Volatile
    var videoActive = false
}
