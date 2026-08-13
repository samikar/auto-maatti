# Auto Maatti

Private, Finland-focused Android Auto driving dashboard prototype.

## Implemented

- Phone configuration/onboarding UI in Jetpack Compose.
- Precise GNSS speed with accuracy and five-second stale-data cutoff.
- Sanitized notification listener that retains only application and sender/title.
- Active Android media-session metadata for Spotify, YouTube Music, and other players.
- Mapbox Android Auto free-drive map with enhanced road matching and current-road speed limits.
- Android for Cars dashboard model showing speed, speed limit state, and one secondary card.
- A `Drive info` car action opens the live rotating information panel from free drive.
- FMI point weather forecasts, Yle top headlines, and nearby OSM speed-camera lookup.
- Finnish, English, or automatic spoken-language selection on the phone.
- Optional AI-cleaned news and weather audio through the deployable `briefing-worker`; Android TTS remains the fallback.
- Eight-second rotation for normal cards, with nearby camera warnings taking priority.
- Unit tests for safety-critical presentation rules.

## Provider status

Mapbox is linked through credentials stored outside the repository in the user-level `~/.gradle/gradle.properties`. The secret download token authenticates Gradle; the public runtime token is injected as an Android resource during the build. The UI reports unavailable speed-limit data instead of inventing values when Mapbox has no data for a road.

## Build

Open the project in a current Android Studio with Android SDK 36 and JDK 17. If the Gradle wrapper is absent, let Android Studio use/download Gradle 8.13 and then generate the wrapper with `gradle wrapper`.

For real-car testing, upload the signed bundle to Google Play Internal Testing or Internal App Sharing and install through its private link. This does not make the app public and does not require Android Auto form-factor review.

## Important

The current free-drive information dashboard is intended for private testing. It does not meet the public navigation-app requirement for turn-by-turn navigation. Speed and speed-limit information must always be treated as advisory.

Never place an OpenAI API key in `gradle.properties`, Android resources, or the APK. Deploy the private proxy in [`briefing-worker`](briefing-worker/README.md) and enter only its URL and separate client access token in the phone settings.
