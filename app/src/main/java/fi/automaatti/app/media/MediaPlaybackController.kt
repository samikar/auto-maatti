package fi.automaatti.app.media

import android.media.session.MediaController
import android.media.session.PlaybackState

object MediaPlaybackController {
    @Volatile var activeController: MediaController? = null

    fun toggle() {
        val controller = activeController ?: return
        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
    }
}
