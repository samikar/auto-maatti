package fi.automaatti.app.data

import fi.automaatti.app.model.DriveState
import fi.automaatti.app.model.MediaInfo
import fi.automaatti.app.model.NotificationInfo
import fi.automaatti.app.model.WeatherInfo
import fi.automaatti.app.model.NewsInfo
import fi.automaatti.app.model.CameraInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class DriveRepository {
    private val mutableState = MutableStateFlow(DriveState())
    val state: StateFlow<DriveState> = mutableState

    fun updateLocation(kmh: Int?, accuracyKmh: Int?, latitude: Double, longitude: Double, bearing: Float?, timestamp: Long) = mutableState.update {
        it.copy(speedKmh = kmh, speedAccuracyKmh = accuracyKmh, latitude = latitude, longitude = longitude, bearingDegrees = bearing, updatedAtMillis = timestamp)
    }
    fun updateSpeedLimit(kmh: Int?) = mutableState.update { it.copy(speedLimitKmh = kmh) }
    fun updateMedia(media: MediaInfo?) = mutableState.update { it.copy(media = media) }
    fun updateMediaAccess(granted: Boolean) = mutableState.update { it.copy(mediaAccessGranted = granted) }
    fun updateNotification(notification: NotificationInfo?) = mutableState.update { it.copy(notification = notification) }
    fun addNotification(notification: NotificationInfo) = mutableState.update { state ->
        val updated = (listOf(notification) + state.notifications.filterNot { it.key == notification.key })
            .sortedByDescending { it.postedAtMillis }
            .take(10)
        state.copy(notification = updated.firstOrNull(), notifications = updated)
    }
    fun removeNotification(key: String) = mutableState.update { state ->
        val updated = state.notifications.filterNot { it.key == key }
        state.copy(notification = updated.firstOrNull(), notifications = updated)
    }
    fun updateWeather(weather: WeatherInfo?) = mutableState.update { it.copy(weather = weather) }
    fun updateNews(news: NewsInfo?) = mutableState.update { it.copy(news = news) }
    fun updateNewsStories(news: List<NewsInfo>) = mutableState.update {
        it.copy(news = news.firstOrNull(), newsStories = news)
    }
    fun updateCamera(camera: CameraInfo?) = mutableState.update { it.copy(camera = camera) }
}
