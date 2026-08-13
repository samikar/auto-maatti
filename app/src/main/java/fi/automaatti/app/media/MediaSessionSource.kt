package fi.automaatti.app.media

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import fi.automaatti.app.data.DriveRepository
import fi.automaatti.app.model.MediaInfo
import fi.automaatti.app.notifications.PhoneNotificationListener

class MediaSessionSource(private val context: Context, private val repository: DriveRepository) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { refresh(it.orEmpty()) }
    private val component = ComponentName(context, PhoneNotificationListener::class.java)
    private val packageName = context.packageName
    private val handler = Handler(Looper.getMainLooper())
    private val callbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private var listening = false

    fun start() {
        val granted = packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        repository.updateMediaAccess(granted)
        if (!granted) {
            if (listening) stopListening()
            repository.updateMedia(null)
            return
        }
        if (listening) {
            refreshCurrent()
            return
        }
        runCatching {
            manager.addOnActiveSessionsChangedListener(listener, component, handler)
            listening = true
            refresh(manager.getActiveSessions(component))
        }.onFailure {
            repository.updateMediaAccess(false)
            repository.updateMedia(null)
        }
    }

    fun stop() {
        stopListening()
    }

    private fun stopListening() {
        if (!listening) return
        runCatching { manager.removeOnActiveSessionsChangedListener(listener) }
        callbacks.forEach { (controller, callback) -> controller.unregisterCallback(callback) }
        callbacks.clear()
        listening = false
        MediaPlaybackController.activeController = null
    }

    private fun refresh(controllers: List<MediaController>) {
        val current = controllers.toSet()
        callbacks.keys.filterNot(current::contains).forEach { controller ->
            callbacks.remove(controller)?.let(controller::unregisterCallback)
        }
        controllers.filterNot(callbacks::containsKey).forEach { controller ->
            val callback = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) { refreshCurrent() }
                override fun onPlaybackStateChanged(state: PlaybackState?) { refreshCurrent() }
                override fun onSessionDestroyed() { refreshCurrent() }
            }
            callbacks[controller] = callback
            controller.registerCallback(callback, handler)
        }
        updateMedia(controllers)
    }

    private fun refreshCurrent() = runCatching { updateMedia(manager.getActiveSessions(component)) }

    private fun updateMedia(controllers: List<MediaController>) {
        val active = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED && it.metadata != null }
        MediaPlaybackController.activeController = active
        repository.updateMedia(active?.let {
            val playback = it.playbackState
            MediaInfo(
                source = it.packageName,
                title = it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
                artist = it.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                durationMillis = it.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { value -> value > 0 },
                positionMillis = playback?.position?.takeIf { value -> value >= 0 },
                positionUpdatedAtElapsedMillis = playback?.lastPositionUpdateTime?.takeIf { value -> value > 0 }
                    ?: SystemClock.elapsedRealtime(),
                isPlaying = playback?.state == PlaybackState.STATE_PLAYING,
            )
        })
    }
}
