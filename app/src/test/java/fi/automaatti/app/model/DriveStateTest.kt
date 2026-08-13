package fi.automaatti.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveStateTest {
    @Test fun freshSpeedIsShown() {
        assertEquals("52 km/h", DriveState(speedKmh = 52, updatedAtMillis = 10_000).speedLabel(14_999))
    }

    @Test fun staleSpeedIsHidden() {
        assertEquals("— km/h", DriveState(speedKmh = 52, updatedAtMillis = 10_000).speedLabel(15_001))
    }

    @Test fun notificationTakesPriorityOverMedia() {
        val state = DriveState(
            media = MediaInfo("Spotify", "Song", "Artist"),
            notification = NotificationInfo("Signal", "Alice", 1),
        )
        assertEquals("Latest notification" to "Signal · Alice", state.secondaryCard(0))
    }

    @Test fun cameraOverridesRotatingCards() {
        val state = DriveState(
            camera = CameraInfo(740, false),
            media = MediaInfo("Spotify", "Song", "Artist"),
        )
        assertEquals("Speed camera" to "740 m ahead · direction unverified", state.secondaryCard(0))
    }

    @Test fun normalCardsRotateEveryEightSeconds() {
        val state = DriveState(
            media = MediaInfo("Spotify", "Song", "Artist"),
            weather = WeatherInfo(12, 4, 0),
        )
        assertEquals("Now playing", state.secondaryCard(0).first)
        assertEquals("Weather", state.secondaryCard(8_000).first)
    }
}
