package fi.automaatti.app.car

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.speech.tts.TextToSpeech
import android.os.SystemClock
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mapbox.navigation.base.options.NavigationOptions
import com.mapbox.navigation.core.MapboxNavigation
import com.mapbox.navigation.core.lifecycle.MapboxNavigationApp
import com.mapbox.navigation.core.lifecycle.MapboxNavigationObserver
import com.mapbox.navigation.core.trip.session.LocationMatcherResult
import com.mapbox.navigation.core.trip.session.LocationObserver
import com.mapbox.common.location.Location
import fi.automaatti.app.AutoMaattiApplication
import fi.automaatti.app.model.progressLabel
import fi.automaatti.app.model.speedLabel
import fi.automaatti.app.media.MediaPlaybackController
import fi.automaatti.app.tracking.DriveTrackingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class AutoMaattiCarService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(): Session = AutoMaattiSession()
}

private class AutoMaattiSession : Session() {
    private val repository by lazy {
        (carContext.applicationContext as AutoMaattiApplication).driveRepository
    }
    private val locationObserver = object : LocationObserver {
        override fun onNewRawLocation(rawLocation: Location) = Unit

        override fun onNewLocationMatcherResult(locationMatcherResult: LocationMatcherResult) {
            val limit = locationMatcherResult.speedLimitInfo.speed
            val kmh = when (locationMatcherResult.speedLimitInfo.unit.name) {
                "MILES_PER_HOUR" -> limit?.times(1.609344)?.toInt()
                else -> limit
            }
            repository.updateSpeedLimit(kmh)
        }
    }
    private val navigationObserver = object : MapboxNavigationObserver {
        override fun onAttached(mapboxNavigation: MapboxNavigation) {
            mapboxNavigation.registerLocationObserver(locationObserver)
            if (carContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                mapboxNavigation.startTripSession()
            }
        }

        override fun onDetached(mapboxNavigation: MapboxNavigation) {
            mapboxNavigation.unregisterLocationObserver(locationObserver)
            mapboxNavigation.stopTripSession()
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                if (!MapboxNavigationApp.isSetup()) {
                    MapboxNavigationApp.setup(NavigationOptions.Builder(carContext).build())
                }
                MapboxNavigationApp.attach(owner)
                MapboxNavigationApp.registerObserver(navigationObserver)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                MapboxNavigationApp.unregisterObserver(navigationObserver)
                MapboxNavigationApp.detach(owner)
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val trackingIntent = Intent(carContext, DriveTrackingService::class.java)
        ContextCompat.startForegroundService(carContext, trackingIntent)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                carContext.stopService(trackingIntent)
            }
        })
        return DashboardScreen(carContext)
    }
}

private class DashboardScreen(context: androidx.car.app.CarContext) : Screen(context) {
    private val repository = (context.applicationContext as AutoMaattiApplication).driveRepository
    private var textToSpeech: TextToSpeech? = null
    private var speechReady = false
    private val speedLimitIcons = mutableMapOf<Int?, CarIcon>()
    private val speechIcons = mutableMapOf<Boolean, CarIcon>()

    init {
        textToSpeech = TextToSpeech(context) { status ->
            speechReady = status == TextToSpeech.SUCCESS
            if (speechReady) textToSpeech?.language = Locale.forLanguageTag("fi-FI")
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                textToSpeech?.stop()
                textToSpeech?.shutdown()
                textToSpeech = null
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.state
                    .map { state ->
                        state.copy(
                            speedAccuracyKmh = null,
                            latitude = null,
                            longitude = null,
                            bearingDegrees = null,
                            updatedAtMillis = 0L,
                        )
                    }
                    .distinctUntilChanged()
                    .collect { invalidate() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    delay(8_000L)
                    if (repository.state.value.notifications.size > 1) invalidate()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val state = repository.state.value
        val rows = ItemList.Builder().addItem(buildSpeedRow(state))
        if (state.media != null || !state.mediaAccessGranted) rows.addItem(buildMediaRow(state))
        rotatingNotification(state)?.let { notification ->
            rows.addItem(
                Row.Builder()
                    .setTitle("Notifications")
                    .addText(notification.sender ?: "New notification")
                    .build(),
            )
        }
        state.weather?.let { weather ->
            rows.addItem(
                Row.Builder()
                    .setTitle("Weather")
                    .addText("${weather.temperatureC} °C${weather.windMs?.let { wind -> " · wind $wind m/s" } ?: ""}")
                    .apply {
                        weather.upcoming.takeIf { it.isNotEmpty() }?.let { forecast ->
                            addText(forecast.joinToString("  ·  ") { "${forecastTime(it.forecastAtMillis)} ${it.temperatureC} °C" })
                        }
                    }
                    .build(),
            )
        }
        val weatherAction = Action.Builder()
            .setIcon(speechIcon(weather = true))
            .setOnClickListener { toggleWeatherAudio() }
            .build()
        val newsAction = Action.Builder()
            .setIcon(speechIcon(weather = false))
            .setOnClickListener { toggleNewsAudio() }
            .build()
        val header = Header.Builder()
            .setTitle("Auto Maatti")
            .setStartHeaderAction(Action.APP_ICON)
            .addEndHeaderAction(weatherAction)
            .addEndHeaderAction(newsAction)
            .build()

        return ListTemplate.Builder()
            .setSingleList(rows.build())
            .setHeader(header)
            .build()
    }

    private fun toggleNewsAudio() {
        if (textToSpeech?.isSpeaking == true) {
            textToSpeech?.stop()
            return
        }
        val news = repository.state.value.news
        val text = if (news == null) "Uutisia ei ole saatavilla."
        else listOfNotNull(news.headline, news.articleText ?: news.summary).joinToString(". ")
        speakLongText(text, "auto-maatti-news")
    }

    private fun toggleWeatherAudio() {
        if (textToSpeech?.isSpeaking == true) {
            textToSpeech?.stop()
            return
        }
        val weather = repository.state.value.weather
        val report = if (weather == null) {
            "Säätietoja ei ole saatavilla."
        } else {
            buildString {
                append("Lämpötila ${weather.temperatureC} astetta")
                weather.windMs?.let { append(", tuuli $it metriä sekunnissa") }
                weather.upcoming.forEach {
                    append(". Kello ${forecastTime(it.forecastAtMillis)}, ${it.temperatureC} astetta")
                }
            }
        }
        speakLongText(report, "auto-maatti-weather")
    }

    private fun speakLongText(text: String, utterancePrefix: String) {
        if (!speechReady) return
        val chunks = text.split(Regex("(?<=[.!?])\\s+|\\n+"))
            .fold(mutableListOf<String>()) { result, sentence ->
                if (sentence.isBlank()) return@fold result
                val last = result.lastOrNull()
                if (last != null && last.length + sentence.length + 1 <= 3_500) {
                    result[result.lastIndex] = "$last $sentence"
                } else {
                    result += sentence.chunked(3_500)
                }
                result
            }
        chunks.forEachIndexed { index, chunk ->
            textToSpeech?.speak(
                chunk,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                "$utterancePrefix-$index",
            )
        }
    }

    private fun forecastTime(timestamp: Long): String = FORECAST_TIME_FORMAT.format(Instant.ofEpochMilli(timestamp))

    private fun rotatingNotification(state: fi.automaatti.app.model.DriveState): fi.automaatti.app.model.NotificationInfo? {
        if (state.notifications.isEmpty()) return state.notification
        val index = ((System.currentTimeMillis() / 8_000L) % state.notifications.size).toInt()
        return state.notifications[index]
    }

    private fun buildMediaRow(state: fi.automaatti.app.model.DriveState): Row {
        val media = state.media
        val builder = Row.Builder()
            .setTitle("Now playing")
            .addText(
                when {
                    !state.mediaAccessGranted -> "Enable notification access on phone"
                    media != null -> listOfNotNull(media.title, media.artist).joinToString(" · ")
                    else -> "Nothing playing"
                },
            )
        media?.progressLabel(SystemClock.elapsedRealtime())?.let(builder::addText)
        if (media != null) {
            builder.setOnClickListener { MediaPlaybackController.toggle() }
            runCatching {
                val drawable = carContext.packageManager.getApplicationIcon(media.source)
                CarIcon.Builder(IconCompat.createWithBitmap(drawable.toBitmap(96, 96))).build()
            }.getOrNull()?.let(builder::setImage)
        }
        return builder.build()
    }

    private fun buildSpeedRow(state: fi.automaatti.app.model.DriveState): Row {
        val builder = Row.Builder()
            .setTitle(state.speedLabel(System.currentTimeMillis()))
            .setImage(speedLimitSign(state.speedLimitKmh))
        state.camera?.takeIf { it.distanceMeters <= 1_500 }?.let { camera ->
            builder.addText("Camera ${camera.distanceMeters} m ahead${if (camera.directionKnown) "" else " · direction unverified"}")
        }
        return builder.build()
    }

    private fun speedLimitSign(limit: Int?): CarIcon = speedLimitIcons.getOrPut(limit) {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        if (limit != null) {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.WHITE
            paint.style = Paint.Style.FILL
            canvas.drawCircle(size / 2f, size / 2f, 43f, paint)
            paint.color = Color.rgb(210, 20, 30)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 9f
            canvas.drawCircle(size / 2f, size / 2f, 39f, paint)
            paint.color = Color.BLACK
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paint.textSize = if (limit >= 100) 34f else 42f
            val baseline = size / 2f - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(limit.toString(), size / 2f, baseline, paint)
        }
        CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
    }

    private fun speechIcon(weather: Boolean): CarIcon = speechIcons.getOrPut(weather) {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeCap = Paint.Cap.ROUND
        }
        if (weather) {
            canvas.drawCircle(34f, 48f, 17f, paint)
            canvas.drawCircle(53f, 40f, 22f, paint)
            canvas.drawCircle(70f, 51f, 15f, paint)
            canvas.drawLine(22f, 66f, 78f, 66f, paint)
        } else {
            canvas.drawRect(18f, 20f, 68f, 74f, paint)
            canvas.drawLine(28f, 35f, 57f, 35f, paint)
            canvas.drawLine(28f, 49f, 57f, 49f, paint)
            canvas.drawLine(28f, 63f, 48f, 63f, paint)
        }
        canvas.drawArc(70f, 33f, 90f, 63f, -70f, 140f, false, paint)
        CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
    }

    private companion object {
        val FORECAST_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
    }
}
