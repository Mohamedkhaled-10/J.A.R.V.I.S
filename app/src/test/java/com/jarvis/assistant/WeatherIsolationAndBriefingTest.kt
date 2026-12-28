package com.jarvis.assistant

import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.weather.ClothingAdviceEngine
import com.jarvis.assistant.weather.GeocodingSearchResult
import com.jarvis.assistant.weather.HttpResponsePayload
import com.jarvis.assistant.weather.InMemoryWeatherStore
import com.jarvis.assistant.weather.MorningBriefingGenerator
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.SavedWeatherLocation
import com.jarvis.assistant.weather.WeatherApiClient
import com.jarvis.assistant.weather.WeatherFetchResult
import com.jarvis.assistant.weather.WeatherForecastBundle
import com.jarvis.assistant.weather.WeatherHttpTransport
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WeatherIsolationAndBriefingTest {

    @Test
    fun `weather client strictly enforces HTTPS and Open-Meteo allowlist and blocks redirects`() = runTest {
        // Allowed URLs pass
        val forecastUrl = WeatherApiClient.validateAllowlistedHttpsUrl("https://api.open-meteo.com/v1/forecast?latitude=30.7865&longitude=31.0004")
        assertEquals("api.open-meteo.com", forecastUrl.host)
        val geoUrl = WeatherApiClient.validateAllowlistedHttpsUrl("https://geocoding-api.open-meteo.com/v1/search?name=Tanta")
        assertEquals("geocoding-api.open-meteo.com", geoUrl.host)

        // HTTP, wrong hosts, subdomains, userinfo, and custom ports MUST fail with SecurityException
        val blockedUrls = listOf(
            "http://api.open-meteo.com/v1/forecast",
            "https://evil.example.com/v1/forecast",
            "https://api.open-meteo.com.evil.com/v1/forecast",
            "https://user@api.open-meteo.com/v1/forecast",
            "https://api.open-meteo.com:8443/v1/forecast",
        )
        for (bad in blockedUrls) {
            var threwSecurity = false
            try {
                WeatherApiClient.validateAllowlistedHttpsUrl(bad)
            } catch (_: SecurityException) {
                threwSecurity = true
            }
            assertTrue("Expected SecurityException for $bad", threwSecurity)
        }

        // Redirect 3xx response MUST throw SecurityException cleanly
        val redirectClient = WeatherApiClient(
            transport = object : WeatherHttpTransport {
                override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int) =
                    HttpResponsePayload(302, "Redirect")
            },
        )
        var redirectThrew = false
        try {
            redirectClient.executeAllowlistedGet("https://api.open-meteo.com/v1/forecast")
        } catch (_: SecurityException) {
            redirectThrew = true
        }
        assertTrue("Expected 3xx redirect to be rejected with SecurityException", redirectThrew)
    }

    @Test
    fun `weather client bounds retries on timeout and safely handles invalid JSON or missing fields`() = runTest {
        var attempts = 0
        val timeoutClient = WeatherApiClient(
            transport = object : WeatherHttpTransport {
                override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int): HttpResponsePayload {
                    attempts++
                    throw SocketTimeoutException("Simulated timeout")
                }
            },
        )
        val timeoutRes = timeoutClient.fetchForecast(tantaLocation(SavedLocationType.HOME))
        assertTrue(timeoutRes is WeatherFetchResult.Unavailable)
        assertEquals(2, attempts) // Initial attempt + 1 bounded transient retry

        val badJsonClient = WeatherApiClient(
            transport = object : WeatherHttpTransport {
                override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int) =
                    HttpResponsePayload(200, "{not_valid_json")
            },
        )
        assertTrue(badJsonClient.fetchForecast(tantaLocation(SavedLocationType.HOME)) is WeatherFetchResult.Unavailable)

        val missingFieldsClient = WeatherApiClient(
            transport = object : WeatherHttpTransport {
                override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int) =
                    HttpResponsePayload(200, """{"timezone":"Africa/Cairo","current":{"wind_speed_10m":12.0}}""")
            },
        )
        assertTrue(missingFieldsClient.fetchForecast(tantaLocation(SavedLocationType.HOME)) is WeatherFetchResult.Unavailable)
    }

    @Test
    fun `geocoding search saved locations 3h cache TTL and honest offline fallback work reliably`() = runTest {
        var nowMs = 1_700_000_000_000L
        var networkAvailable = true
        var networkForecastCalls = 0
        val client = WeatherApiClient(
            transport = object : WeatherHttpTransport {
                override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int): HttpResponsePayload {
                    if (!networkAvailable) throw IOException("Offline")
                    return if (url.host == WeatherApiClient.GEOCODING_HOST) {
                        HttpResponsePayload(
                            200,
                            """
                            {
                              "results": [
                                {"name":"Tanta","admin1":"Al Gharbiyah","country":"Egypt","latitude":30.7865,"longitude":31.0004,"timezone":"Africa/Cairo"}
                              ]
                            }
                            """.trimIndent(),
                        )
                    } else {
                        networkForecastCalls++
                        HttpResponsePayload(200, sampleOpenMeteoForecastJson(tempC = 23.4, rainProb = 65))
                    }
                }
            },
            clockMs = { nowMs },
        )

        val repo = WeatherRepository(
            apiClient = client,
            store = InMemoryWeatherStore(),
            clockMs = { nowMs },
        )

        // Manual geocoding search & save Home/University
        val geo = repo.searchCities(SavedWeatherLocation.SUGGESTED_SEARCH_QUERY)
        assertTrue(geo is GeocodingSearchResult.Success)
        val candidates = (geo as GeocodingSearchResult.Success).candidates
        assertEquals(1, candidates.size)
        val homeLoc = candidates.first().toSavedLocation(SavedLocationType.HOME)
        repo.saveLocation(homeLoc)
        assertEquals("Tanta", repo.current().locations[SavedLocationType.HOME]?.cityLabel)

        // First fetch hits network and caches
        val first = repo.getWeather(SavedLocationType.HOME)
        assertTrue(first is WeatherFetchResult.Available)
        assertEquals(1, networkForecastCalls)
        assertFalse((first as WeatherFetchResult.Available).bundle.isCached)

        // Within 3-hour TTL returns fresh cached bundle without network hit
        nowMs += 60 * 60 * 1_000L // +1 hour
        val cachedHit = repo.getWeather(SavedLocationType.HOME)
        assertTrue(cachedHit is WeatherFetchResult.Available)
        assertEquals(1, networkForecastCalls)
        assertTrue((cachedHit as WeatherFetchResult.Available).bundle.isCached)
        assertFalse(cachedHit.bundle.isStaleCache)

        // Beyond 3-hour TTL attempts network; when offline, surfaces stale cache honestly
        nowMs += 3 * 60 * 60 * 1_000L // +3 hours more (4h total)
        networkAvailable = false
        val offlineRes = repo.getWeather(SavedLocationType.HOME)
        assertTrue(offlineRes is WeatherFetchResult.Unavailable)
        val fallback = (offlineRes as WeatherFetchResult.Unavailable).cachedFallback
        assertNotNull(fallback)
        assertTrue(fallback!!.isCached)
        assertTrue(fallback.isStaleCache)
        assertEquals(23.4, fallback.current.temperatureC, 0.01)

        // Remove location clears cache cleanly
        repo.removeLocation(SavedLocationType.HOME)
        assertTrue(repo.getWeather(SavedLocationType.HOME) is WeatherFetchResult.Unavailable)
        assertEquals(null, (repo.getWeather(SavedLocationType.HOME) as WeatherFetchResult.Unavailable).cachedFallback)
    }

    @Test
    fun `clothing advice morning briefing Cairo timezone formatting and attribution work accurately`() {
        val homeLoc = tantaLocation(SavedLocationType.HOME)
        val bundle = WeatherApiClient.parseForecastResponse(
            json = sampleOpenMeteoForecastJson(tempC = 11.2, rainProb = 70),
            location = homeLoc,
            fetchedAtMs = 1_760_000_000_000L,
        )
        val advice = ClothingAdviceEngine.generateAdvice(bundle)
        assertTrue(advice.headline.contains("Cold", ignoreCase = true))
        assertTrue(advice.guidanceLines.any { it.contains("umbrella", ignoreCase = true) })
        assertTrue(advice.commuteRainRisk.contains("70%"))

        val briefing = MorningBriefingGenerator.build(
            weatherResult = WeatherFetchResult.Available(bundle),
            locationType = SavedLocationType.HOME,
            savedLocation = homeLoc,
            unreadNotificationCount = 2,
            notificationSummaryText = "2 unread notifications pending.",
            activeModeLabel = "MORNING",
            nowMs = 1_760_000_000_000L,
        )
        assertTrue(briefing.cairoTimeLabel.contains("Cairo time"))
        assertEquals(WeatherForecastBundle.OPEN_METEO_ATTRIBUTION, briefing.attribution)
        assertTrue(briefing.weatherSummaryLine.contains("Tanta"))

        // Morning reminder schedule delay stays cleanly in valid positive daily bounds
        val delayMs = MorningBriefingScheduler.computeNextDelayMs(
            nowMs = 1_760_000_000_000L,
            targetHour = 7,
            targetMinute = 5,
        )
        assertTrue(delayMs in 60_000L..(24L * 60L * 60L * 1_000L))
    }

    @Test
    fun `manifest keeps location and exact alarm permissions excluded`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(perms.contains(android.Manifest.permission.INTERNET))
        assertFalse(perms.contains(android.Manifest.permission.ACCESS_FINE_LOCATION))
        assertFalse(perms.contains(android.Manifest.permission.ACCESS_COARSE_LOCATION))
        assertFalse(perms.contains("android.permission.ACCESS_BACKGROUND_LOCATION"))
        assertFalse(perms.contains("android.permission.SCHEDULE_EXACT_ALARM"))
        assertFalse(perms.contains("android.permission.USE_EXACT_ALARM"))
        assertFalse(perms.contains("android.permission.MEDIA_CONTENT_CONTROL"))
    }

    private fun tantaLocation(type: SavedLocationType) = SavedWeatherLocation(
        type = type,
        displayName = "Tanta, Al Gharbiyah, Egypt",
        cityLabel = "Tanta",
        regionLabel = "Al Gharbiyah",
        countryLabel = "Egypt",
        latitude = 30.7865,
        longitude = 31.0004,
    )

    private fun sampleOpenMeteoForecastJson(tempC: Double, rainProb: Int): String =
        """
        {
          "timezone": "Africa/Cairo",
          "current": {
            "time": "2026-10-15T07:00",
            "temperature_2m": $tempC,
            "apparent_temperature": ${tempC - 1.0},
            "relative_humidity_2m": 72,
            "weather_code": 61,
            "wind_speed_10m": 24.5,
            "is_day": 1
          },
          "hourly": {
            "time": ["2026-10-15T07:00","2026-10-15T08:00","2026-10-15T09:00"],
            "temperature_2m": [$tempC, ${tempC + 1.5}, ${tempC + 3.0}],
            "precipitation_probability": [$rainProb, 40, 15],
            "weather_code": [61, 80, 2]
          },
          "daily": {
            "time": ["2026-10-15"],
            "temperature_2m_max": [${tempC + 9.5}],
            "temperature_2m_min": [$tempC],
            "precipitation_probability_max": [$rainProb],
            "weather_code": [61]
          }
        }
        """.trimIndent()
}
