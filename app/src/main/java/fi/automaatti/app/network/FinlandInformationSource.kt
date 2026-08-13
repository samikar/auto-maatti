package fi.automaatti.app.network

import android.content.Context
import android.util.Log
import android.text.Html
import android.location.Geocoder
import fi.automaatti.app.data.DriveRepository
import fi.automaatti.app.model.CameraInfo
import fi.automaatti.app.model.NewsInfo
import fi.automaatti.app.model.WeatherInfo
import fi.automaatti.app.model.WeatherPoint
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class FinlandInformationSource(context: Context, private val repository: DriveRepository) {
    private val applicationContext = context.applicationContext
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun refreshWeather(latitude: Double, longitude: Double) {
        if (preferences.getBoolean("weather", true)) {
            runCatching { fetchWeather(latitude, longitude) }
                .onSuccess { repository.updateWeather(it); Log.i(TAG, "FMI weather refreshed") }
                .onFailure { Log.w(TAG, "FMI weather refresh failed", it) }
        } else repository.updateWeather(null)
    }

    fun refreshNews() {
        if (preferences.getBoolean("news", true)) {
            runCatching { fetchNews() }
                .onSuccess { repository.updateNewsStories(it); Log.i(TAG, "Yle news refreshed: ${it.size} stories") }
                .onFailure { Log.w(TAG, "Yle news refresh failed", it) }
        } else repository.updateNews(null)
    }

    fun refreshCamera(latitude: Double, longitude: Double, bearing: Float?) {
        if (preferences.getBoolean("cameras", true)) {
            runCatching { fetchCamera(latitude, longitude, bearing) }
                .onSuccess { repository.updateCamera(it); Log.i(TAG, "Speed cameras refreshed") }
                .onFailure { Log.w(TAG, "Speed-camera refresh failed", it) }
        } else repository.updateCamera(null)
    }

    private fun fetchWeather(lat: Double, lon: Double): WeatherInfo {
        val query = "https://opendata.fmi.fi/wfs?service=WFS&version=2.0.0&request=getFeature" +
            "&storedquery_id=fmi::forecast::harmonie::surface::point::simple" +
            "&latlon=$lat,$lon&parameters=temperature,windspeedms"
        val document = xml(query)
        val members = document.getElementsByTagNameNS("*", "BsWfsElement")
        data class Values(var temperature: Double? = null, var wind: Double? = null)
        val forecasts = sortedMapOf<Long, Values>()
        for (i in 0 until members.length) {
            val element = members.item(i)
            val children = element.childNodes
            var name: String? = null
            var value: Double? = null
            var time: String? = null
            for (j in 0 until children.length) {
                val child = children.item(j)
                when (child.localName) {
                    "ParameterName" -> name = child.textContent
                    "ParameterValue" -> value = child.textContent.toDoubleOrNull()
                    "Time" -> time = child.textContent
                }
            }
            val forecastTime = time?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: continue
            val values = forecasts.getOrPut(forecastTime) { Values() }
            if (name == "temperature") values.temperature = value
            if (name == "windspeedms") values.wind = value
        }
        val points = forecasts.mapNotNull { (time, values) ->
            values.temperature?.let { WeatherPoint(it.roundToInt(), values.wind?.roundToInt(), time) }
        }
        val current = points.firstOrNull() ?: error("FMI response had no temperature")
        return WeatherInfo(
            current.temperatureC,
            current.windMs,
            current.forecastAtMillis,
            points.drop(1).take(4),
            reverseGeocode(lat, lon),
        )
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocode(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        val languageTag = fi.automaatti.app.settings.AppSettings(applicationContext).language.resolved().tag
        return runCatching {
            Geocoder(applicationContext, Locale.forLanguageTag(languageTag))
                .getFromLocation(lat, lon, 1)
                ?.firstOrNull()
                ?.let { address ->
                    address.locality ?: address.subAdminArea ?: address.adminArea ?: address.featureName
                }
                ?.trim()
                ?.takeIf(String::isNotBlank)
        }.getOrNull()
    }

    private fun fetchNews(): List<NewsInfo> {
        val document = xml("https://feeds.yle.fi/uutiset/v1/majorHeadlines/YLE_UUTISET.rss")
        val items = document.getElementsByTagName("item")
        require(items.length > 0) { "Yle feed was empty" }
        return (0 until minOf(items.length, 30)).mapNotNull { index ->
            val item = items.item(index)
            fun field(name: String): String? = item.childNodes.let { nodes ->
                (0 until nodes.length).asSequence().map { nodes.item(it) }
                    .firstOrNull { it.nodeName == name }?.textContent?.trim()
            }
            val title = field("title") ?: return@mapNotNull null
            val categories = item.childNodes.let { nodes ->
                (0 until nodes.length).asSequence()
                    .map { nodes.item(it) }
                    .filter { it.nodeName == "category" }
                    .map { it.textContent.trim() }
                    .toList()
            }
            if (isSportsStory(title, categories)) return@mapNotNull null
            val summary = field("description")
            val sourceUrl = field("link")
            val articleText = sourceUrl?.let { runCatching { fetchArticleText(it) }.getOrNull() }
            NewsInfo(title, null, summary, articleText, sourceUrl)
        }.take(8)
    }

    private fun isSportsStory(title: String, categories: List<String>): Boolean {
        val text = (categories + title).joinToString(" ").lowercase(Locale.ROOT)
        return SPORTS_TERMS.any { term -> Regex("(^|\\W)${Regex.escape(term)}(\\W|$)").containsMatchIn(text) }
    }

    private fun fetchArticleText(url: String): String {
        val html = (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 12_000; readTimeout = 20_000
            setRequestProperty("User-Agent", "AutoMaatti/0.1")
            inputStream.bufferedReader().use { it.readText() }
        }
        val article = Regex("<article[^>]*>(.*?)</article>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1) ?: error("Yle page had no article")
        val paragraphs = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(article)
            .map { match ->
                Html.fromHtml(match.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString()
                    .replace(Regex("\\s+"), " ").trim()
            }
            .filter { it.length >= 25 }
            .filterNot { it.startsWith("Jutun lukee") || it.startsWith("Teksti:") || it == "Avaa" }
            .distinct()
            .toList()
        return paragraphs.joinToString("\n").takeIf { it.length >= 100 } ?: error("Yle article had no readable paragraphs")
    }

    private fun fetchCamera(lat: Double, lon: Double, bearing: Float?): CameraInfo? {
        val body = "[out:xml][timeout:20];node(around:20000,$lat,$lon)[highway=speed_camera];out body;"
        val connection = (URL("https://overpass-api.de/api/interpreter").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 12_000; readTimeout = 20_000
            setRequestProperty("User-Agent", "AutoMaatti/0.1 (private Android Auto prototype)")
            doOutput = true
        }
        connection.outputStream.use { it.write(body.toByteArray()) }
        val document = connection.inputStream.use { secureDocumentBuilder().parse(it) }
        val nodes = document.getElementsByTagName("node")
        var nearest: Double? = null
        for (i in 0 until nodes.length) {
            val node = nodes.item(i).attributes
            val cameraLat = node.getNamedItem("lat")?.nodeValue?.toDoubleOrNull() ?: continue
            val cameraLon = node.getNamedItem("lon")?.nodeValue?.toDoubleOrNull() ?: continue
            val distance = distanceMeters(lat, lon, cameraLat, cameraLon)
            val directionDelta = bearing?.let { angleDelta(it.toDouble(), bearingDegrees(lat, lon, cameraLat, cameraLon)) }
            if (directionDelta == null || directionDelta <= 45.0) {
                if (nearest == null || distance < nearest) nearest = distance
            }
        }
        return nearest?.let { CameraInfo(it.roundToInt(), directionKnown = false) }
    }

    private fun xml(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 12_000; readTimeout = 20_000
        setRequestProperty("User-Agent", "AutoMaatti/0.1")
        inputStream.use { secureDocumentBuilder().parse(it) }
    }

    private fun secureDocumentBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { isXIncludeAware = false }
        runCatching { isExpandEntityReferences = false }
    }.newDocumentBuilder()

    private fun distanceMeters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val radius = 6_371_000.0
        val dLat = Math.toRadians(bLat - aLat); val dLon = Math.toRadians(bLon - aLon)
        val x = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2) * sin(dLon / 2)
        return radius * 2 * atan2(sqrt(x), sqrt(1 - x))
    }

    private fun bearingDegrees(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLon = Math.toRadians(bLon - aLon)
        val y = sin(dLon) * cos(Math.toRadians(bLat))
        val x = cos(Math.toRadians(aLat)) * sin(Math.toRadians(bLat)) - sin(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    private fun angleDelta(a: Double, b: Double): Double = kotlin.math.abs((a - b + 540) % 360 - 180)

    private companion object {
        const val TAG = "AutoMaattiInfo"
        val SPORTS_TERMS = listOf(
            "urheilu", "sport", "sports", "jalkapallo", "football", "soccer", "jääkiekko", "hockey",
            "formula", "ralli", "tennis", "koripallo", "basketball", "hiihto", "yleisurheilu",
        )
    }
}
