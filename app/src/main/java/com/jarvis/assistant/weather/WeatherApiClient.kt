package com.jarvis.assistant.weather

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

interface WeatherHttpTransport {
    fun executeGet(
        url: URL,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpResponsePayload
}

data class HttpResponsePayload(
    val statusCode: Int,
    val body: String,
)

class DefaultWeatherHttpTransport : WeatherHttpTransport {
    override fun executeGet(
        url: URL,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpResponsePayload {
        val conn = url.openConnection() as? HttpsURLConnection
            ?: throw SecurityException("Only HTTPS transport is permitted for Open-Meteo weather access.")
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")

            val status = conn.responseCode
            if (status in 300..399) {
                throw SecurityException("HTTP redirects ($status) are blocked to enforce Open-Meteo host isolation.")
            }
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            return HttpResponsePayload(statusCode = status, body = body)
        } finally {
            conn.disconnect()
        }
    }
}

sealed interface GeocodingSearchResult {
    data class Success(val candidates: List<GeocodingCandidate>) : GeocodingSearchResult
    data class Error(val message: String) : GeocodingSearchResult
}

/**
 * Strictly network-isolated Open-Meteo client.
 *
 * Security & privacy invariants:
 * - HTTPS ONLY (`https://`).
 * - Exact allowlisted hosts ONLY: `api.open-meteo.com` & `geocoding-api.open-meteo.com`.
 * - Redirects explicitly disabled and rejected (`3xx` -> `SecurityException`).
 * - Finite connect/read timeouts and at most 1 bounded retry for transient IO errors.
 * - Never sends speech audio, transcripts, notifications, device IDs, or personal telemetry.
 */
class WeatherApiClient(
    private val transport: WeatherHttpTransport = DefaultWeatherHttpTransport(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    suspend fun searchLocations(query: String): GeocodingSearchResult = withContext(ioDispatcher) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext GeocodingSearchResult.Error("Enter at least 2 characters to search a city.")
        }
        val encodedQuery = URLEncoder.encode(trimmed, "UTF-8")
        val urlString = "https://$GEOCODING_HOST/v1/search?name=$encodedQuery&count=8&language=en&format=json"
        try {
            val payload = executeAllowlistedGet(urlString)
            val candidates = parseGeocodingResponse(payload)
            GeocodingSearchResult.Success(candidates)
        } catch (s: SecurityException) {
            GeocodingSearchResult.Error(s.message ?: "Blocked by Open-Meteo host isolation policy.")
        } catch (t: Throwable) {
            GeocodingSearchResult.Error("Location search failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    suspend fun fetchForecast(location: SavedWeatherLocation): WeatherFetchResult = withContext(ioDispatcher) {
        val lat = String.format(Locale.US, "%.4f", location.latitude)
        val lon = String.format(Locale.US, "%.4f", location.longitude)
        val tz = URLEncoder.encode(location.timezone.ifBlank { SavedWeatherLocation.CAIRO_TIMEZONE }, "UTF-8")
        val urlString =
            "https://$FORECAST_HOST/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,is_day" +
                "&hourly=temperature_2m,precipitation_probability,weather_code" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&forecast_days=2&timezone=$tz"
        try {
            val payload = executeAllowlistedGet(urlString)
            val bundle = parseForecastResponse(payload, location, clockMs())
            WeatherFetchResult.Available(bundle)
        } catch (s: SecurityException) {
            WeatherFetchResult.Unavailable(s.message ?: "Blocked by Open-Meteo host isolation policy.")
        } catch (t: Throwable) {
            WeatherFetchResult.Unavailable("Weather unavailable: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    internal suspend fun executeAllowlistedGet(rawUrl: String): String {
        val validatedUrl = validateAllowlistedHttpsUrl(rawUrl)
        var lastIoError: IOException? = null
        for (attempt in 0..MAX_TRANSIENT_RETRIES) {
            coroutineContext.ensureActive()
            try {
                val response = transport.executeGet(
                    url = validatedUrl,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                )
                if (response.statusCode in 300..399) {
                    throw SecurityException("HTTP redirects (${response.statusCode}) are blocked to enforce Open-Meteo host isolation.")
                }
                if (response.statusCode !in 200..299) {
                    if (response.statusCode in 500..599 && attempt < MAX_TRANSIENT_RETRIES) {
                        lastIoError = IOException("Open-Meteo HTTP ${response.statusCode}")
                        continue
                    }
                    throw IOException("Open-Meteo returned HTTP ${response.statusCode}.")
                }
                if (response.body.isBlank()) {
                    throw IOException("Empty response body from Open-Meteo.")
                }
                return response.body
            } catch (e: IOException) {
                lastIoError = e
                if (attempt >= MAX_TRANSIENT_RETRIES) {
                    throw e
                }
            }
        }
        throw lastIoError ?: IOException("Unknown Open-Meteo transport error.")
    }

    companion object {
        const val FORECAST_HOST = "api.open-meteo.com"
        const val GEOCODING_HOST = "geocoding-api.open-meteo.com"
        val ALLOWED_HOSTS = setOf(FORECAST_HOST, GEOCODING_HOST)
        const val DEFAULT_CONNECT_TIMEOUT_MS = 6_000
        const val DEFAULT_READ_TIMEOUT_MS = 8_000
        const val MAX_TRANSIENT_RETRIES = 1

        fun validateAllowlistedHttpsUrl(rawUrl: String): URL {
            val uri = try {
                URI(rawUrl.trim())
            } catch (t: Throwable) {
                throw SecurityException("Malformed URL rejected: ${t.message ?: "syntax error"}")
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("Non-HTTPS scheme rejected: ${uri.scheme ?: "none"}")
            }
            if (!uri.userInfo.isNullOrBlank()) {
                throw SecurityException("URLs with userinfo are rejected.")
            }
            val host = uri.host?.lowercase(Locale.ROOT)
                ?: throw SecurityException("URL host missing.")
            if (host !in ALLOWED_HOSTS) {
                throw SecurityException("Unauthorized weather host rejected: $host")
            }
            if (uri.port != -1 && uri.port != 443) {
                throw SecurityException("Non-standard HTTPS port rejected: ${uri.port}")
            }
            return uri.toURL()
        }

        fun parseGeocodingResponse(json: String): List<GeocodingCandidate> {
            val root = JSONObject(json)
            val results = root.optJSONArray("results") ?: return emptyList()
            val out = mutableListOf<GeocodingCandidate>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                if (name.isEmpty()) continue
                if (!item.has("latitude") || !item.has("longitude")) continue
                val lat = item.optDouble("latitude", Double.NaN)
                val lon = item.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue
                val admin1 = item.optString("admin1", "").trim().ifEmpty { null }
                val country = item.optString("country", "").trim().ifEmpty { null }
                val tz = item.optString("timezone", "").trim().ifEmpty { SavedWeatherLocation.CAIRO_TIMEZONE }
                out.add(
                    GeocodingCandidate(
                        name = name,
                        admin1 = admin1,
                        country = country,
                        latitude = lat,
                        longitude = lon,
                        timezone = tz,
                    ),
                )
            }
            return out
        }

        fun parseForecastResponse(
            json: String,
            location: SavedWeatherLocation,
            fetchedAtMs: Long,
        ): WeatherForecastBundle {
            val root = JSONObject(json)
            val timezone = root.optString("timezone", location.timezone).ifBlank { SavedWeatherLocation.CAIRO_TIMEZONE }
            val currentObj = root.optJSONObject("current")
                ?: throw IllegalArgumentException("Missing 'current' weather object in Open-Meteo response.")

            if (!currentObj.has("temperature_2m")) {
                throw IllegalArgumentException("Missing 'temperature_2m' in Open-Meteo response.")
            }
            val tempC = currentObj.optDouble("temperature_2m", Double.NaN)
            if (tempC.isNaN()) {
                throw IllegalArgumentException("Invalid 'temperature_2m' value.")
            }
            val apparentC = currentObj.optDouble("apparent_temperature", tempC).let { if (it.isNaN()) tempC else it }
            val humidity = currentObj.optInt("relative_humidity_2m", 50).coerceIn(0, 100)
            val windSpeed = currentObj.optDouble("wind_speed_10m", 0.0).let { if (it.isNaN()) 0.0 else it }
            val weatherCode = currentObj.optInt("weather_code", 0)
            val isDay = currentObj.optInt("is_day", 1) == 1

            val hourlyPoints = mutableListOf<HourlyWeatherPoint>()
            val hourlyObj = root.optJSONObject("hourly")
            if (hourlyObj != null) {
                val times = hourlyObj.optJSONArray("time")
                val temps = hourlyObj.optJSONArray("temperature_2m")
                val probs = hourlyObj.optJSONArray("precipitation_probability")
                val codes = hourlyObj.optJSONArray("weather_code")
                val count = listOfNotNull(times?.length(), temps?.length()).minOrNull() ?: 0
                val currentIso = currentObj.optString("time", "")
                val startIdx = if (currentIso.isNotBlank() && times != null) {
                    var found = 0
                    for (i in 0 until count) {
                        val t = times.optString(i, "")
                        if (t >= currentIso) {
                            found = i
                            break
                        }
                    }
                    found
                } else {
                    0
                }
                val endIdx = (startIdx + 12).coerceAtMost(count)
                for (i in startIdx until endIdx) {
                    val iso = times?.optString(i, "").orEmpty()
                    val t = temps?.optDouble(i, Double.NaN) ?: Double.NaN
                    if (iso.isBlank() || t.isNaN()) continue
                    val prob = probs?.optInt(i, 0)?.coerceIn(0, 100) ?: 0
                    val code = codes?.optInt(i, weatherCode) ?: weatherCode
                    val hourLabel = iso.substringAfter('T', iso).take(5)
                    hourlyPoints.add(
                        HourlyWeatherPoint(
                            isoTimeLocal = iso,
                            hourLabel = hourLabel,
                            temperatureC = t,
                            precipitationProbabilityPercent = prob,
                            weatherCode = code,
                        ),
                    )
                }
            }

            var dailySummary: DailyWeatherSummary? = null
            val dailyObj = root.optJSONObject("daily")
            if (dailyObj != null) {
                val dates = dailyObj.optJSONArray("time")
                val maxTemps = dailyObj.optJSONArray("temperature_2m_max")
                val minTemps = dailyObj.optJSONArray("temperature_2m_min")
                val rainMax = dailyObj.optJSONArray("precipitation_probability_max")
                val codes = dailyObj.optJSONArray("weather_code")
                if (dates != null && dates.length() > 0 && maxTemps != null && minTemps != null) {
                    val minT = minTemps.optDouble(0, tempC).let { if (it.isNaN()) tempC else it }
                    val maxT = maxTemps.optDouble(0, tempC).let { if (it.isNaN()) tempC else it }
                    val prob = rainMax?.optInt(0, 0)?.coerceIn(0, 100) ?: 0
                    val code = codes?.optInt(0, weatherCode) ?: weatherCode
                    dailySummary = DailyWeatherSummary(
                        dateIso = dates.optString(0, ""),
                        minTempC = minT,
                        maxTempC = maxT,
                        maxPrecipitationProbabilityPercent = prob,
                        weatherCode = code,
                    )
                }
            }

            val currentRainProb = hourlyPoints.firstOrNull()?.precipitationProbabilityPercent
                ?: dailySummary?.maxPrecipitationProbabilityPercent

            return WeatherForecastBundle(
                location = location,
                current = CurrentWeather(
                    temperatureC = tempC,
                    apparentTemperatureC = apparentC,
                    humidityPercent = humidity,
                    windSpeedKmh = windSpeed,
                    weatherCode = weatherCode,
                    precipitationProbabilityPercent = currentRainProb,
                    isDay = isDay,
                ),
                hourly = hourlyPoints,
                daily = dailySummary,
                fetchedAtMs = fetchedAtMs,
                isCached = false,
                isStaleCache = false,
                timezone = timezone,
            )
        }
    }
}
