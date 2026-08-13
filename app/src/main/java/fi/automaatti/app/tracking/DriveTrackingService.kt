package fi.automaatti.app.tracking

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import fi.automaatti.app.AutoMaattiApplication
import fi.automaatti.app.R
import fi.automaatti.app.location.PhoneLocationSource
import fi.automaatti.app.media.MediaSessionSource
import fi.automaatti.app.network.FinlandInformationSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DriveTrackingService : Service() {
    private lateinit var location: PhoneLocationSource
    private lateinit var media: MediaSessionSource
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val informationJobs = mutableListOf<Job>()
    private var mediaAccessJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val channelId = "drive_tracking"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channelId, "Active drive", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(
            1001,
            NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Auto Maatti is active")
                .setContentText("Providing information to Android Auto")
                .setOngoing(true)
                .build(),
        )
        val repository = (application as AutoMaattiApplication).driveRepository
        location = PhoneLocationSource(this, repository)
        media = MediaSessionSource(this, repository)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            location.start()
        }
        media.start()
        mediaAccessJob = scope.launch {
            while (isActive) {
                media.start()
                delay(2_000L)
            }
        }
        val information = FinlandInformationSource(this, repository)
        informationJobs += scope.launch {
            while (isActive) {
                information.refreshNews()
                delay(30 * 60 * 1_000L)
            }
        }
        informationJobs += scope.launch {
            while (isActive) {
                val state = repository.state.value
                if (state.latitude != null && state.longitude != null) {
                    information.refreshWeather(state.latitude, state.longitude)
                    delay(30 * 60 * 1_000L)
                } else {
                    delay(3_000L)
                }
            }
        }
        informationJobs += scope.launch {
            while (isActive) {
                val state = repository.state.value
                if (state.latitude != null && state.longitude != null) {
                    information.refreshCamera(state.latitude, state.longitude, state.bearingDegrees)
                    delay(30 * 60 * 1_000L)
                } else {
                    delay(3_000L)
                }
            }
        }
    }

    override fun onDestroy() {
        if (::location.isInitialized) location.stop()
        if (::media.isInitialized) media.stop()
        informationJobs.forEach(Job::cancel)
        mediaAccessJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
