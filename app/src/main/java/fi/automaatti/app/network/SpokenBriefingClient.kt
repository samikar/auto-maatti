package fi.automaatti.app.network

import android.content.Context
import fi.automaatti.app.model.NewsInfo
import fi.automaatti.app.model.WeatherInfo
import fi.automaatti.app.settings.AppLanguage
import fi.automaatti.app.settings.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class SpokenBriefingClient(private val context: Context) {
    private val settings = AppSettings(context)

    fun news(news: NewsInfo): File = fetch(
        JSONObject()
            .put("kind", "news")
            .put("audioProfile", "sage-news-no-sports-v2")
            .put("language", settings.language.resolved().tag)
            .put("headline", news.headline)
            .put("summary", news.summary)
            .put("articleText", news.articleText),
    )

    fun weather(weather: WeatherInfo): File {
        val upcoming = JSONArray()
        weather.upcoming.forEach {
            upcoming.put(JSONObject()
                .put("temperatureC", it.temperatureC)
                .put("windMs", it.windMs)
                .put("forecastAtMillis", it.forecastAtMillis))
        }
        return fetch(
            JSONObject()
                .put("kind", "weather")
                .put("audioProfile", "sage-v1")
                .put("language", settings.language.resolved().tag)
                .put("temperatureC", weather.temperatureC)
                .put("windMs", weather.windMs)
                .put("forecastAtMillis", weather.forecastAtMillis)
                .put("locationName", weather.locationName)
                .put("upcoming", upcoming),
        )
    }

    private fun fetch(payload: JSONObject): File {
        check(settings.aiBriefingsConfigured) { "AI briefing server is not configured" }
        val request = payload.toString()
        val cacheFile = File(context.cacheDir, "briefing-${sha256(request)}.mp3")
        if (cacheFile.exists() && cacheFile.length() > 0) return cacheFile

        val connection = (URL("${settings.briefingServerUrl}/briefing").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${settings.briefingAccessToken}")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "audio/mpeg")
        }
        connection.outputStream.use { it.write(request.toByteArray(Charsets.UTF_8)) }
        if (connection.responseCode !in 200..299) {
            val message = connection.errorStream?.bufferedReader()?.use { it.readText().take(500) }
            error("Briefing server returned ${connection.responseCode}: $message")
        }
        val temporary = File(context.cacheDir, "${cacheFile.name}.tmp")
        connection.inputStream.use { input -> temporary.outputStream().use(input::copyTo) }
        check(temporary.length() > 0) { "Briefing server returned empty audio" }
        if (!temporary.renameTo(cacheFile)) {
            temporary.copyTo(cacheFile, overwrite = true)
            temporary.delete()
        }
        return cacheFile
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
