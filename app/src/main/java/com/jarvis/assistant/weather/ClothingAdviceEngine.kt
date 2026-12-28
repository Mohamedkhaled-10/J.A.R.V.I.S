package com.jarvis.assistant.weather

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Transparent local clothing & commute guidance derived solely from Open-Meteo temperature,
 * apparent temperature, wind, humidity, day-night spread, and hourly precipitation probabilities.
 */
object ClothingAdviceEngine {

    fun generateAdvice(bundle: WeatherForecastBundle): ClothingAdvice {
        val cur = bundle.current
        val daily = bundle.daily
        val maxUpcomingRainProb = maxOf(
            cur.precipitationProbabilityPercent ?: 0,
            bundle.hourly.take(8).maxOfOrNull { it.precipitationProbabilityPercent } ?: 0,
            daily?.maxPrecipitationProbabilityPercent ?: 0,
        )
        val hasRainCode = (cur.weatherCode in 51..67 || cur.weatherCode in 80..82 || cur.weatherCode >= 95) ||
            bundle.hourly.take(8).any { it.weatherCode in 51..67 || it.weatherCode in 80..82 || it.weatherCode >= 95 }

        val effectiveTemp = cur.apparentTemperatureC
        val lines = mutableListOf<String>()

        val headline = when {
            effectiveTemp >= 32.0 -> "Very warm weather — dress light and stay hydrated."
            effectiveTemp >= 25.0 -> "Warm conditions — light breathable clothing is best."
            effectiveTemp >= 18.0 -> "Mild weather — a light shirt or overshirt is comfortable."
            effectiveTemp >= 12.0 -> "Cool conditions — wear a jacket or light sweater."
            else -> "Cold weather — wear a warm coat and layered clothing."
        }

        if (effectiveTemp >= 28.0 && cur.humidityPercent >= 65) {
            lines += "High humidity (${cur.humidityPercent}%): choose breathable cotton or linen fabrics."
        }
        if (cur.windSpeedKmh >= 22.0) {
            lines += "Breezy wind (${cur.windSpeedKmh.roundToInt()} km/h): consider a wind-resistant outer layer."
        }
        if (daily != null && (daily.maxTempC - daily.minTempC) >= 8.0) {
            lines += "Noticeable temperature swing today (${daily.minTempC.roundToInt()}°C to ${daily.maxTempC.roundToInt()}°C): pack a light evening layer."
        }

        val commuteRainRisk = when {
            maxUpcomingRainProb >= 55 || hasRainCode -> {
                lines += "High rain chance ($maxUpcomingRainProb%): bring an umbrella or water-resistant jacket."
                "Likely rain risk ($maxUpcomingRainProb%)"
            }
            maxUpcomingRainProb >= 25 -> {
                lines += "Moderate shower chance ($maxUpcomingRainProb%): carrying a compact umbrella is recommended."
                "Possible showers ($maxUpcomingRainProb%)"
            }
            else -> {
                lines += "Low commute rain risk ($maxUpcomingRainProb%)."
                "Low rain risk ($maxUpcomingRainProb%)"
            }
        }

        if (lines.size == 1 && effectiveTemp < 25.0) {
            lines.add(0, "Feels like ${effectiveTemp.roundToInt()}°C right now.")
        }

        return ClothingAdvice(
            headline = headline,
            guidanceLines = lines,
            commuteRainRisk = commuteRainRisk,
        )
    }
}

/**
 * Generates an honest, strictly local Morning Briefing formatted in `Africa/Cairo` timezone.
 */
object MorningBriefingGenerator {
    val CAIRO_ZONE: ZoneId = ZoneId.of(SavedWeatherLocation.CAIRO_TIMEZONE)
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val CACHE_TIME_FORMAT = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

    fun build(
        weatherResult: WeatherFetchResult?,
        locationType: SavedLocationType,
        savedLocation: SavedWeatherLocation?,
        unreadNotificationCount: Int,
        notificationSummaryText: String,
        activeModeLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): MorningBriefingSnapshot {
        val zonedNow = Instant.ofEpochMilli(nowMs).atZone(CAIRO_ZONE)
        val greeting = when (zonedNow.hour) {
            in 4..11 -> "Good morning, sir."
            in 12..16 -> "Good afternoon, sir."
            else -> "Good evening, sir."
        }
        val cairoTime = "${TIME_FORMAT.format(zonedNow)} (Cairo time)"

        val bundle = when (weatherResult) {
            is WeatherFetchResult.Available -> weatherResult.bundle
            is WeatherFetchResult.Unavailable -> weatherResult.cachedFallback
            null -> null
        }

        val unavailableReason = when {
            savedLocation == null -> "No ${locationType.displayLabel} location saved yet. Search and save a city in Daily Companion Settings."
            weatherResult is WeatherFetchResult.Unavailable && bundle == null -> weatherResult.reason
            weatherResult == null -> "Weather has not been refreshed yet."
            else -> null
        }

        val advice = bundle?.let { ClothingAdviceEngine.generateAdvice(it) }
        val cacheNotice = if (bundle != null && bundle.isCached) {
            val cachedZoned = Instant.ofEpochMilli(bundle.fetchedAtMs).atZone(CAIRO_ZONE)
            val staleNote = if (bundle.isStaleCache) " (older than 3h)" else ""
            "Using cached forecast from ${CACHE_TIME_FORMAT.format(cachedZoned)}$staleNote"
        } else {
            null
        }

        val weatherSummary = if (bundle != null) {
            val cur = bundle.current
            val dailyPart = bundle.daily?.let {
                " High ${it.maxTempC.roundToInt()}°C, low ${it.minTempC.roundToInt()}°C."
            }.orEmpty()
            "${bundle.location.shortLabel()}: ${cur.temperatureC.roundToInt()}°C (feels like ${cur.apparentTemperatureC.roundToInt()}°C), ${cur.conditionLabel()}.$dailyPart"
        } else {
            unavailableReason ?: "Weather unavailable right now."
        }

        val commuteLine = advice?.let { "${it.commuteRainRisk}. ${it.headline}" }
            ?: "Commute forecast unavailable without saved location weather data."

        return MorningBriefingSnapshot(
            locationLabel = savedLocation?.shortLabel() ?: "${locationType.displayLabel} (Not set)",
            greetingLine = greeting,
            cairoTimeLabel = cairoTime,
            weatherSummaryLine = weatherSummary,
            commuteRainLine = commuteLine,
            clothingAdvice = advice,
            isCached = bundle?.isCached == true,
            cacheNotice = cacheNotice,
            weatherUnavailableReason = unavailableReason,
            unreadNotificationCount = unreadNotificationCount,
            notificationSummaryLine = notificationSummaryText,
            activeModeLabel = activeModeLabel,
            attribution = WeatherForecastBundle.OPEN_METEO_ATTRIBUTION,
        )
    }

    fun formatSpokenBriefing(snapshot: MorningBriefingSnapshot): String = buildString {
        append(snapshot.greetingLine)
        append(" It is ")
        append(snapshot.cairoTimeLabel)
        append(". ")
        append(snapshot.weatherSummaryLine)
        snapshot.clothingAdvice?.let { advice ->
            append(" ")
            append(advice.headline)
            advice.guidanceLines.firstOrNull()?.let { firstTip ->
                append(" ")
                append(firstTip)
            }
        }
        snapshot.cacheNotice?.let {
            append(" ")
            append(it)
            append(".")
        }
        if (snapshot.notificationSummaryLine.isNotBlank()) {
            append(" ")
            append(snapshot.notificationSummaryLine)
        }
    }.trim()
}
