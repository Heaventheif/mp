package app.player.domain

interface MediaScanCoordinator {

    fun onUiReady()

    fun requestStartupScan()

    fun requestResumeScan()
}
