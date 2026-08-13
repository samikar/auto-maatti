package fi.automaatti.app

import android.app.Application
import fi.automaatti.app.data.DriveRepository
import com.mapbox.common.MapboxOptions

class AutoMaattiApplication : Application() {
    val driveRepository by lazy { DriveRepository() }

    override fun onCreate() {
        super.onCreate()
        MapboxOptions.accessToken = getString(R.string.mapbox_access_token)
    }
}
