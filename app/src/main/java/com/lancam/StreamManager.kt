package com.lancam

/**
 * Process-wide handle to the active streamer so the foreground service can
 * stop streaming from the notification action or when the task is removed.
 */
object StreamManager {
    @Volatile
    var streamer: CameraStreamer? = null

    @Volatile
    var url: String = ""

    fun stopStreaming() {
        streamer?.stop()
    }
}
