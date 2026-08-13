package fi.automaatti.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import fi.automaatti.app.data.DriveRepository
import kotlin.math.roundToInt

class PhoneLocationSource(context: Context, private val repository: DriveRepository) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)

    @SuppressLint("MissingPermission")
    fun start() {
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this)
    }

    fun stop() = manager.removeUpdates(this)

    override fun onLocationChanged(location: Location) {
        val speed = location.takeIf { it.hasSpeed() }?.speed?.times(3.6f)?.roundToInt()
        val accuracy = location.takeIf { it.hasSpeedAccuracy() }
            ?.speedAccuracyMetersPerSecond?.times(3.6f)?.roundToInt()
        repository.updateLocation(
            speed, accuracy, location.latitude, location.longitude,
            location.takeIf { it.hasBearing() }?.bearing, System.currentTimeMillis(),
        )
    }
    @Deprecated("Deprecated by Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
}
