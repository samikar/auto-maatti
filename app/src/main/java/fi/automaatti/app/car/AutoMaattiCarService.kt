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
import android.media.MediaPlayer
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.speech.tts.UtteranceProgressListener
import android.util.Log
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
import fi.automaatti.app.network.SpokenBriefingClient
import fi.automaatti.app.settings.AppLanguage
import fi.automaatti.app.settings.AppSettings
import fi.automaatti.app.tracking.DriveTrackingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
    private var briefingPlayer: MediaPlayer? = null
    private var briefingLoading = false
    private var briefingJob: Job? = null
    private var lastLocalUtteranceId: String? = null
    private var activeBriefing: BriefingKind? = null
    private var iconAnimationFrame = 0
    private var newsStoryIndex = 0
    private var newsPaused = false
    private var briefingGeneration = 0L
    private val newsMediaSession = MediaSession(context, "AutoMaattiNews").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = resumeNews()
            override fun onPause() = pauseNews()
            override fun onSkipToNext() = skipNews(1)
            override fun onSkipToPrevious() = skipNews(-1)
        })
    }
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val speechAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(speechAudioAttributes)
        .setOnAudioFocusChangeListener { focus ->
            if (focus == AudioManager.AUDIOFOCUS_LOSS) stopActiveBriefing()
        }
        .build()
    private val settings = AppSettings(context)
    private val briefingClient = SpokenBriefingClient(context)
    private val speedLimitIcons = mutableMapOf<Int?, CarIcon>()
    private val speechIcons = mutableMapOf<Triple<Boolean, Boolean, Int>, CarIcon>()
    private var nextStoryIcon: CarIcon? = null

    init {
        textToSpeech = TextToSpeech(context) { status ->
            speechReady = status == TextToSpeech.SUCCESS
            if (speechReady) {
                configureLocalSpeechLanguage()
                textToSpeech?.setAudioAttributes(speechAudioAttributes)
                textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == lastLocalUtteranceId) abandonSpeechFocus()
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = abandonSpeechFocus()
                })
            }
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                textToSpeech?.stop()
                textToSpeech?.shutdown()
                textToSpeech = null
                briefingPlayer?.release()
                briefingPlayer = null
                briefingJob?.cancel()
                abandonSpeechFocus()
                newsMediaSession.release()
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
                    delay(if (activeBriefing == null) 8_000L else 700L)
                    if (activeBriefing != null) iconAnimationFrame = (iconAnimationFrame + 1) % 8
                    if (activeBriefing != null || repository.state.value.notifications.size > 1) invalidate()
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
                    .setTitle(localized("Ilmoitukset", "Notifications"))
                    .addText(notification.sender ?: localized("Uusi ilmoitus", "New notification"))
                    .build(),
            )
        }
        state.weather?.let { weather ->
            rows.addItem(
                Row.Builder()
                    .setTitle(localized("Sää", "Weather"))
                    .addText("${weather.temperatureC} °C${weather.windMs?.let { wind -> localized(" · tuuli $wind m/s", " · wind $wind m/s") } ?: ""}")
                    .apply {
                        weather.upcoming.takeIf { it.isNotEmpty() }?.let { forecast ->
                            addText(forecast.joinToString("  ·  ") { "${forecastTime(it.forecastAtMillis)} ${it.temperatureC} °C" })
                        }
                    }
                    .build(),
            )
        }
        val newsAction = Action.Builder()
            .setIcon(speechIcon(weather = false, active = activeBriefing == BriefingKind.NEWS))
            .setOnClickListener { toggleNewsAudio() }
            .build()
        val header = Header.Builder()
            .setTitle("Auto Maatti")
            .setStartHeaderAction(Action.APP_ICON)
            .addEndHeaderAction(newsAction)
            .apply {
                if (activeBriefing == BriefingKind.NEWS) {
                    addEndHeaderAction(
                        Action.Builder().setIcon(nextIcon()).setOnClickListener { skipNews(1) }.build(),
                    )
                } else {
                    addEndHeaderAction(
                        Action.Builder()
                            .setIcon(speechIcon(weather = true, active = activeBriefing == BriefingKind.WEATHER))
                            .setOnClickListener { toggleWeatherAudio() }
                            .build(),
                    )
                }
            }
            .build()

        return ListTemplate.Builder()
            .setSingleList(rows.build())
            .setHeader(header)
            .build()
    }

    private fun toggleNewsAudio() {
        if (activeBriefing == BriefingKind.NEWS && briefingLoading) {
            newsPaused = !newsPaused
            updateNewsMediaSession(if (newsPaused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_BUFFERING)
            invalidate()
            return
        }
        if (activeBriefing == BriefingKind.NEWS && briefingPlayer != null) {
            if (newsPaused) resumeNews() else pauseNews()
            return
        }
        if (activeBriefing != null && stopActiveBriefing()) return
        val stories = repository.state.value.newsStories.ifEmpty {
            listOfNotNull(repository.state.value.news)
        }
        if (stories.isEmpty()) {
            speakLongText(localized("Uutisia ei ole saatavilla.", "News is unavailable."), "auto-maatti-news")
            return
        }
        newsStoryIndex = newsStoryIndex.coerceIn(0, stories.lastIndex)
        playNewsStory(stories[newsStoryIndex])
    }

    private fun playNewsStory(news: fi.automaatti.app.model.NewsInfo) {
        newsPaused = false
        updateNewsMediaSession(PlaybackState.STATE_BUFFERING)
        playAiBriefing(
            kind = BriefingKind.NEWS,
            load = { briefingClient.news(news) },
            fallback = {
                if (settings.language.resolved() == AppLanguage.FINNISH) {
                    listOfNotNull(news.headline, news.articleText ?: news.summary).joinToString(". ")
                } else {
                    "The English news briefing could not be generated. Please check the AI briefing settings on your phone."
                }
            },
            utteranceId = "auto-maatti-news",
            onComplete = { skipNews(1) },
        )
    }

    private fun skipNews(direction: Int) {
        val stories = repository.state.value.newsStories.ifEmpty {
            listOfNotNull(repository.state.value.news)
        }
        if (stories.isEmpty()) return
        stopActiveBriefing()
        newsStoryIndex = (newsStoryIndex + direction + stories.size) % stories.size
        playNewsStory(stories[newsStoryIndex])
    }

    private fun toggleWeatherAudio() {
        if (stopActiveBriefing()) return
        val weather = repository.state.value.weather
        if (weather == null) {
            speakLongText(localized("Säätietoja ei ole saatavilla.", "Weather information is unavailable."), "auto-maatti-weather")
            return
        }
        playAiBriefing(
            kind = BriefingKind.WEATHER,
            load = { briefingClient.weather(weather) },
            fallback = { localWeatherReport(weather) },
            utteranceId = "auto-maatti-weather",
        )
    }

    private fun playAiBriefing(
        kind: BriefingKind,
        load: () -> java.io.File,
        fallback: () -> String,
        utteranceId: String,
        onComplete: (() -> Unit)? = null,
    ) {
        if (!settings.aiBriefingsConfigured) {
            speakLongText(fallback(), utteranceId)
            return
        }
        activeBriefing = kind
        val generation = ++briefingGeneration
        iconAnimationFrame = 0
        invalidate()
        briefingLoading = true
        briefingJob = lifecycleScope.launch {
            val audio = try {
                val file = withContext(Dispatchers.IO) { load() }
                currentCoroutineContext().ensureActive()
                if (generation != briefingGeneration) return@launch
                Result.success(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
            if (generation != briefingGeneration) return@launch
            briefingLoading = false
            audio.onSuccess { file ->
                runCatching {
                    if (generation != briefingGeneration) return@runCatching
                    briefingPlayer?.release()
                    briefingPlayer = MediaPlayer().apply {
                        setAudioAttributes(speechAudioAttributes)
                        setDataSource(file.absolutePath)
                        setOnCompletionListener { player ->
                            if (generation != briefingGeneration) return@setOnCompletionListener
                            player.release()
                            briefingPlayer = null
                            abandonSpeechFocus()
                            if (onComplete != null) onComplete() else finishBriefingAnimation()
                        }
                        setOnErrorListener { player, what, extra ->
                            if (generation != briefingGeneration) return@setOnErrorListener true
                            Log.e(TAG, "Briefing playback failed: what=$what extra=$extra")
                            player.release()
                            briefingPlayer = null
                            abandonSpeechFocus()
                            finishBriefingAnimation()
                            true
                        }
                        prepare()
                        if (kind == BriefingKind.NEWS && newsPaused) {
                            updateNewsMediaSession(PlaybackState.STATE_PAUSED)
                        } else {
                            if (requestSpeechFocus()) start() else error("Audio focus was denied")
                            if (kind == BriefingKind.NEWS) updateNewsMediaSession(PlaybackState.STATE_PLAYING)
                        }
                    }
                }.onFailure {
                    Log.w(TAG, "AI briefing playback failed; using local speech", it)
                    finishBriefingAnimation()
                    speakLongText(fallback(), utteranceId)
                }
            }.onFailure {
                if (generation != briefingGeneration) return@onFailure
                Log.w(TAG, "AI briefing generation failed; using local speech", it)
                finishBriefingAnimation()
                speakLongText(fallback(), utteranceId)
            }
        }
    }

    private fun stopActiveBriefing(): Boolean {
        ++briefingGeneration
        if (briefingLoading) {
            briefingJob?.cancel()
            briefingJob = null
            briefingLoading = false
            finishBriefingAnimation()
            deactivateNewsMediaSession()
            return true
        }
        briefingPlayer?.let { player ->
            player.stop()
            player.release()
            briefingPlayer = null
            abandonSpeechFocus()
            finishBriefingAnimation()
            deactivateNewsMediaSession()
            return true
        }
        if (textToSpeech?.isSpeaking == true) {
            textToSpeech?.stop()
            abandonSpeechFocus()
            return true
        }
        return false
    }

    private fun localWeatherReport(weather: fi.automaatti.app.model.WeatherInfo): String =
        if (settings.language.resolved() == AppLanguage.FINNISH) buildString {
            append("Lämpötila ${weather.temperatureC} astetta")
            weather.windMs?.let { append(", tuuli $it metriä sekunnissa") }
            weather.upcoming.forEach { append(". Kello ${forecastTime(it.forecastAtMillis)}, ${it.temperatureC} astetta") }
        } else buildString {
            append("The temperature is ${weather.temperatureC} degrees Celsius")
            weather.windMs?.let { append(", with wind at $it metres per second") }
            weather.upcoming.forEach { append(". At ${forecastTime(it.forecastAtMillis)}, ${it.temperatureC} degrees") }
        }

    private fun localized(finnish: String, english: String): String =
        if (settings.language.resolved() == AppLanguage.FINNISH) finnish else english

    private fun configureLocalSpeechLanguage() {
        textToSpeech?.language = Locale.forLanguageTag(settings.language.resolved().tag)
    }

    private fun speakLongText(text: String, utterancePrefix: String) {
        if (!speechReady) return
        configureLocalSpeechLanguage()
        if (!requestSpeechFocus()) return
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
            val utteranceId = "$utterancePrefix-$index"
            if (index == chunks.lastIndex) lastLocalUtteranceId = utteranceId
            textToSpeech?.speak(
                chunk,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                utteranceId,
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
            .setTitle(localized("Nyt soi", "Now playing"))
            .addText(
                when {
                    !state.mediaAccessGranted -> localized("Salli ilmoitusten käyttö puhelimessa", "Enable notification access on phone")
                    media != null -> listOfNotNull(media.title, media.artist).joinToString(" · ")
                    else -> localized("Ei toistettavaa mediaa", "Nothing playing")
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
            builder.addText(
                if (settings.language.resolved() == AppLanguage.FINNISH) {
                    "Kamera ${camera.distanceMeters} m edessä${if (camera.directionKnown) "" else " · suunta varmistamatta"}"
                } else {
                    "Camera ${camera.distanceMeters} m ahead${if (camera.directionKnown) "" else " · direction unverified"}"
                },
            )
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

    private fun speechIcon(weather: Boolean, active: Boolean): CarIcon {
        val frame = if (active) iconAnimationFrame else 0
        return speechIcons.getOrPut(Triple(weather, active, frame)) {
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
        if (active) {
            paint.strokeWidth = 6f
            paint.color = Color.rgb(80, 210, 255)
            canvas.drawArc(5f, 5f, 91f, 91f, frame * 45f, 145f, false, paint)
        }
        CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
        }
    }

    private fun nextIcon(): CarIcon = nextStoryIcon ?: run {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val path = android.graphics.Path().apply {
            moveTo(24f, 20f); lineTo(68f, 48f); lineTo(24f, 76f); close()
        }
        canvas.drawPath(path, paint)
        canvas.drawRect(68f, 20f, 77f, 76f, paint)
        CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build().also { nextStoryIcon = it }
    }

    private fun finishBriefingAnimation() {
        activeBriefing = null
        iconAnimationFrame = 0
        invalidate()
    }

    private fun pauseNews() {
        if (activeBriefing == BriefingKind.NEWS && briefingLoading) {
            newsPaused = true
            updateNewsMediaSession(PlaybackState.STATE_PAUSED)
            invalidate()
            return
        }
        val player = briefingPlayer ?: return
        if (activeBriefing != BriefingKind.NEWS || !player.isPlaying) return
        player.pause()
        newsPaused = true
        updateNewsMediaSession(PlaybackState.STATE_PAUSED)
        invalidate()
    }

    private fun resumeNews() {
        if (activeBriefing == BriefingKind.NEWS && briefingLoading) {
            newsPaused = false
            updateNewsMediaSession(PlaybackState.STATE_BUFFERING)
            invalidate()
            return
        }
        val player = briefingPlayer ?: return
        if (activeBriefing != BriefingKind.NEWS || !newsPaused) return
        if (!requestSpeechFocus()) return
        player.start()
        newsPaused = false
        updateNewsMediaSession(PlaybackState.STATE_PLAYING)
        invalidate()
    }

    private fun updateNewsMediaSession(state: Int) {
        newsMediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
                .build(),
        )
        newsMediaSession.isActive = true
    }

    private fun deactivateNewsMediaSession() {
        newsPaused = false
        newsMediaSession.setPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build(),
        )
        newsMediaSession.isActive = false
    }

    private companion object {
        const val TAG = "AutoMaattiSpeech"
        val FORECAST_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
    }

    private enum class BriefingKind { NEWS, WEATHER }

    private fun requestSpeechFocus(): Boolean =
        audioManager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    private fun abandonSpeechFocus() {
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }
}
