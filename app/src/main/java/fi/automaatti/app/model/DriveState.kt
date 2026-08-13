package fi.automaatti.app.model

data class DriveState(
    val speedKmh: Int? = null,
    val speedAccuracyKmh: Int? = null,
    val speedLimitKmh: Int? = null,
    val media: MediaInfo? = null,
    val mediaAccessGranted: Boolean = false,
    val notification: NotificationInfo? = null,
    val notifications: List<NotificationInfo> = emptyList(),
    val weather: WeatherInfo? = null,
    val news: NewsInfo? = null,
    val newsStories: List<NewsInfo> = emptyList(),
    val camera: CameraInfo? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val bearingDegrees: Float? = null,
    val updatedAtMillis: Long = 0,
)

data class MediaInfo(
    val source: String,
    val title: String?,
    val artist: String?,
    val durationMillis: Long? = null,
    val positionMillis: Long? = null,
    val positionUpdatedAtElapsedMillis: Long? = null,
    val isPlaying: Boolean = false,
)
data class NotificationInfo(val source: String, val sender: String?, val postedAtMillis: Long, val key: String = "")
data class WeatherInfo(
    val temperatureC: Int,
    val windMs: Int?,
    val forecastAtMillis: Long,
    val upcoming: List<WeatherPoint> = emptyList(),
    val locationName: String? = null,
)
data class WeatherPoint(val temperatureC: Int, val windMs: Int?, val forecastAtMillis: Long)
data class NewsInfo(
    val headline: String,
    val publishedAtMillis: Long?,
    val summary: String? = null,
    val articleText: String? = null,
    val sourceUrl: String? = null,
)
data class CameraInfo(val distanceMeters: Int, val directionKnown: Boolean)

fun DriveState.speedLabel(nowMillis: Long): String =
    if (speedKmh != null && nowMillis - updatedAtMillis <= 5_000) "$speedKmh km/h" else "— km/h"

fun DriveState.limitLabel(): String = speedLimitKmh?.let { "$it km/h" } ?: "— km/h"

fun MediaInfo.progressLabel(nowElapsedMillis: Long): String? {
    val duration = durationMillis?.takeIf { it > 0 } ?: return null
    val initialPosition = positionMillis ?: return null
    val elapsed = if (isPlaying) {
        (nowElapsedMillis - (positionUpdatedAtElapsedMillis ?: nowElapsedMillis)).coerceAtLeast(0)
    } else 0
    val position = (initialPosition + elapsed).coerceIn(0, duration)
    return "${formatMediaTime(position)} / ${formatMediaTime(duration)}"
}

private fun formatMediaTime(milliseconds: Long): String {
    val totalSeconds = milliseconds / 1_000
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

fun DriveState.secondaryCard(nowMillis: Long = System.currentTimeMillis()): Pair<String, String> {
    camera?.takeIf { it.distanceMeters <= 1_500 }?.let {
        return "Speed camera" to "${it.distanceMeters} m ahead${if (it.directionKnown) "" else " · direction unverified"}"
    }
    val cards = buildList {
        notification?.let { add("Latest notification" to listOfNotNull(it.source, it.sender).joinToString(" · ")) }
        media?.let { add("Now playing" to listOfNotNull(it.title, it.artist, it.source).joinToString(" · ")) }
        weather?.let { add("Weather" to "${it.temperatureC} °C${it.windMs?.let { wind -> " · wind $wind m/s" } ?: ""}") }
        news?.let { add("Yle" to it.headline.take(100)) }
    }
    if (cards.isEmpty()) return "Drive information" to "Waiting for live information"
    return cards[((nowMillis / 8_000L) % cards.size).toInt()]
}
