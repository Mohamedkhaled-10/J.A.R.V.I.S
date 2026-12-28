package com.jarvis.assistant.weather

enum class SavedLocationType(val displayLabel: String) {
    HOME("Home"),
    UNIVERSITY("University"),
}

data class SavedWeatherLocation(
    val type: SavedLocationType,
    val displayName: String,
    val cityLabel: String,
    val regionLabel: String? = null,
    val countryLabel: String? = null,
    val latitude: Double,
    val longitude: Double,
    val timezone: String = CAIRO_TIMEZONE,
) {
    fun shortLabel(): String = buildString {
        append(cityLabel.ifBlank { displayName })
        if (!regionLabel.isNullOrBlank() && !regionLabel.equals(cityLabel, ignoreCase = true)) {
            append(", ")
            append(regionLabel)
        }
    }

    companion object {
        const val CAIRO_TIMEZONE = "Africa/Cairo"
        const val SUGGESTED_SEARCH_QUERY = "Tanta, Gharbia, Egypt"
    }
}

data class GeocodingCandidate(
    val name: String,
    val admin1: String? = null,
    val country: String? = null,
    val latitude: Double,
    val longitude: Double,
    val timezone: String = SavedWeatherLocation.CAIRO_TIMEZONE,
) {
    fun formattedSubtitle(): String = listOfNotNull(
        admin1?.takeIf { it.isNotBlank() },
        country?.takeIf { it.isNotBlank() },
    ).joinToString(", ")

    fun toSavedLocation(type: SavedLocationType): SavedWeatherLocation {
        val display = buildString {
            append(name)
            val sub = formattedSubtitle()
            if (sub.isNotBlank()) {
                append(", ")
                append(sub)
            }
        }
        return SavedWeatherLocation(
            type = type,
            displayName = display,
            cityLabel = name,
            regionLabel = admin1,
            countryLabel = country,
            latitude = latitude,
            longitude = longitude,
            timezone = timezone.ifBlank { SavedWeatherLocation.CAIRO_TIMEZONE },
        )
    }
}

data class CurrentWeather(
    val temperatureC: Double,
    val apparentTemperatureC: Double,
    val humidityPercent: Int,
    val windSpeedKmh: Double,
    val weatherCode: Int,
    val precipitationProbabilityPercent: Int? = null,
    val isDay: Boolean = true,
) {
    fun conditionLabel(): String = WeatherCodeMapper.describe(weatherCode)
}

data class HourlyWeatherPoint(
    val isoTimeLocal: String,
    val hourLabel: String,
    val temperatureC: Double,
    val precipitationProbabilityPercent: Int,
    val weatherCode: Int,
)

data class DailyWeatherSummary(
    val dateIso: String,
    val minTempC: Double,
    val maxTempC: Double,
    val maxPrecipitationProbabilityPercent: Int,
    val weatherCode: Int,
)

data class WeatherForecastBundle(
    val location: SavedWeatherLocation,
    val current: CurrentWeather,
    val hourly: List<HourlyWeatherPoint>,
    val daily: DailyWeatherSummary?,
    val fetchedAtMs: Long,
    val isCached: Boolean,
    val isStaleCache: Boolean = false,
    val timezone: String = SavedWeatherLocation.CAIRO_TIMEZONE,
    val attribution: String = OPEN_METEO_ATTRIBUTION,
    val attributionUrl: String = OPEN_METEO_URL,
) {
    companion object {
        const val OPEN_METEO_ATTRIBUTION = "Weather data by Open-Meteo"
        const val OPEN_METEO_URL = "https://open-meteo.com/"
    }
}

data class ClothingAdvice(
    val headline: String,
    val guidanceLines: List<String>,
    val commuteRainRisk: String,
)

sealed interface WeatherFetchResult {
    data class Available(val bundle: WeatherForecastBundle) : WeatherFetchResult
    data class Unavailable(
        val reason: String,
        val cachedFallback: WeatherForecastBundle? = null,
    ) : WeatherFetchResult
}

data class MorningReminderSettings(
    val enabled: Boolean = false,
    val hour: Int = 7,
    val minute: Int = 5,
    val locationType: SavedLocationType = SavedLocationType.HOME,
)

data class MorningBriefingSnapshot(
    val locationLabel: String,
    val greetingLine: String,
    val cairoTimeLabel: String,
    val weatherSummaryLine: String,
    val commuteRainLine: String,
    val clothingAdvice: ClothingAdvice?,
    val isCached: Boolean = false,
    val cacheNotice: String? = null,
    val weatherUnavailableReason: String? = null,
    val unreadNotificationCount: Int = 0,
    val notificationSummaryLine: String = "",
    val activeModeLabel: String = "HOME",
    val attribution: String = WeatherForecastBundle.OPEN_METEO_ATTRIBUTION,
)

object WeatherCodeMapper {
    fun describe(code: Int): String = when (code) {
        0 -> "Clear sky"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing drizzle"
        61, 63, 65 -> "Rain"
        66, 67 -> "Freezing rain"
        71, 73, 75 -> "Snow"
        77 -> "Snow grains"
        80, 81, 82 -> "Rain showers"
        85, 86 -> "Snow showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm with hail"
        else -> "Mixed conditions"
    }
}
