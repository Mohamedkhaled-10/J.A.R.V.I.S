package com.jarvis.assistant.weather

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

interface WeatherPersistenceStore {
    fun loadLocations(): Map<SavedLocationType, SavedWeatherLocation>
    fun saveLocation(location: SavedWeatherLocation)
    fun removeLocation(type: SavedLocationType)
    fun loadCachedForecast(type: SavedLocationType): WeatherForecastBundle?
    fun saveCachedForecast(type: SavedLocationType, bundle: WeatherForecastBundle)
    fun clearCachedForecast(type: SavedLocationType)
    fun loadReminderSettings(): MorningReminderSettings
    fun saveReminderSettings(settings: MorningReminderSettings)
}

class SharedPrefsWeatherStore(
    context: Context,
) : WeatherPersistenceStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadLocations(): Map<SavedLocationType, SavedWeatherLocation> {
        val result = mutableMapOf<SavedLocationType, SavedWeatherLocation>()
        for (type in SavedLocationType.entries) {
            val raw = prefs.getString("$KEY_LOC_PREFIX${type.name}", null) ?: continue
            parseLocation(raw, type)?.let { result[type] = it }
        }
        return result
    }

    override fun saveLocation(location: SavedWeatherLocation) {
        val json = JSONObject().apply {
            put("type", location.type.name)
            put("displayName", location.displayName)
            put("cityLabel", location.cityLabel)
            put("regionLabel", location.regionLabel ?: "")
            put("countryLabel", location.countryLabel ?: "")
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("timezone", location.timezone)
        }.toString()
        prefs.edit().putString("$KEY_LOC_PREFIX${location.type.name}", json).apply()
    }

    override fun removeLocation(type: SavedLocationType) {
        prefs.edit()
            .remove("$KEY_LOC_PREFIX${type.name}")
            .remove("$KEY_CACHE_PREFIX${type.name}")
            .apply()
    }

    override fun loadCachedForecast(type: SavedLocationType): WeatherForecastBundle? {
        val raw = prefs.getString("$KEY_CACHE_PREFIX${type.name}", null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val loc = parseLocation(obj.getJSONObject("location").toString(), type) ?: return null
            val curObj = obj.getJSONObject("current")
            val current = CurrentWeather(
                temperatureC = curObj.getDouble("temperatureC"),
                apparentTemperatureC = curObj.getDouble("apparentTemperatureC"),
                humidityPercent = curObj.getInt("humidityPercent"),
                windSpeedKmh = curObj.getDouble("windSpeedKmh"),
                weatherCode = curObj.getInt("weatherCode"),
                precipitationProbabilityPercent = if (curObj.has("precipProb")) curObj.getInt("precipProb") else null,
                isDay = curObj.optBoolean("isDay", true),
            )
            val hourlyArr = obj.optJSONArray("hourly") ?: JSONArray()
            val hourly = buildList {
                for (i in 0 until hourlyArr.length()) {
                    val item = hourlyArr.optJSONObject(i) ?: continue
                    add(
                        HourlyWeatherPoint(
                            isoTimeLocal = item.getString("iso"),
                            hourLabel = item.getString("hour"),
                            temperatureC = item.getDouble("tempC"),
                            precipitationProbabilityPercent = item.getInt("precipProb"),
                            weatherCode = item.getInt("code"),
                        ),
                    )
                }
            }
            val dailyObj = obj.optJSONObject("daily")
            val daily = if (dailyObj != null) {
                DailyWeatherSummary(
                    dateIso = dailyObj.getString("dateIso"),
                    minTempC = dailyObj.getDouble("minTempC"),
                    maxTempC = dailyObj.getDouble("maxTempC"),
                    maxPrecipitationProbabilityPercent = dailyObj.getInt("maxPrecip"),
                    weatherCode = dailyObj.getInt("code"),
                )
            } else {
                null
            }
            WeatherForecastBundle(
                location = loc,
                current = current,
                hourly = hourly,
                daily = daily,
                fetchedAtMs = obj.getLong("fetchedAtMs"),
                isCached = true,
                timezone = obj.optString("timezone", SavedWeatherLocation.CAIRO_TIMEZONE),
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun saveCachedForecast(type: SavedLocationType, bundle: WeatherForecastBundle) {
        val obj = JSONObject().apply {
            put(
                "location",
                JSONObject().apply {
                    put("type", bundle.location.type.name)
                    put("displayName", bundle.location.displayName)
                    put("cityLabel", bundle.location.cityLabel)
                    put("regionLabel", bundle.location.regionLabel ?: "")
                    put("countryLabel", bundle.location.countryLabel ?: "")
                    put("latitude", bundle.location.latitude)
                    put("longitude", bundle.location.longitude)
                    put("timezone", bundle.location.timezone)
                },
            )
            put(
                "current",
                JSONObject().apply {
                    put("temperatureC", bundle.current.temperatureC)
                    put("apparentTemperatureC", bundle.current.apparentTemperatureC)
                    put("humidityPercent", bundle.current.humidityPercent)
                    put("windSpeedKmh", bundle.current.windSpeedKmh)
                    put("weatherCode", bundle.current.weatherCode)
                    bundle.current.precipitationProbabilityPercent?.let { put("precipProb", it) }
                    put("isDay", bundle.current.isDay)
                },
            )
            put(
                "hourly",
                JSONArray().apply {
                    bundle.hourly.forEach { pt ->
                        put(
                            JSONObject().apply {
                                put("iso", pt.isoTimeLocal)
                                put("hour", pt.hourLabel)
                                put("tempC", pt.temperatureC)
                                put("precipProb", pt.precipitationProbabilityPercent)
                                put("code", pt.weatherCode)
                            },
                        )
                    }
                },
            )
            bundle.daily?.let { d ->
                put(
                    "daily",
                    JSONObject().apply {
                        put("dateIso", d.dateIso)
                        put("minTempC", d.minTempC)
                        put("maxTempC", d.maxTempC)
                        put("maxPrecip", d.maxPrecipitationProbabilityPercent)
                        put("code", d.weatherCode)
                    },
                )
            }
            put("fetchedAtMs", bundle.fetchedAtMs)
            put("timezone", bundle.timezone)
        }
        prefs.edit().putString("$KEY_CACHE_PREFIX${type.name}", obj.toString()).apply()
    }

    override fun clearCachedForecast(type: SavedLocationType) {
        prefs.edit().remove("$KEY_CACHE_PREFIX${type.name}").apply()
    }

    override fun loadReminderSettings(): MorningReminderSettings {
        val locRaw = prefs.getString(KEY_REMINDER_LOCATION, null)
        val locType = try {
            if (locRaw != null) SavedLocationType.valueOf(locRaw) else SavedLocationType.HOME
        } catch (_: IllegalArgumentException) {
            SavedLocationType.HOME
        }
        return MorningReminderSettings(
            enabled = prefs.getBoolean(KEY_REMINDER_ENABLED, false),
            hour = prefs.getInt(KEY_REMINDER_HOUR, 7).coerceIn(0, 23),
            minute = prefs.getInt(KEY_REMINDER_MINUTE, 5).coerceIn(0, 59),
            locationType = locType,
        )
    }

    override fun saveReminderSettings(settings: MorningReminderSettings) {
        prefs.edit()
            .putBoolean(KEY_REMINDER_ENABLED, settings.enabled)
            .putInt(KEY_REMINDER_HOUR, settings.hour)
            .putInt(KEY_REMINDER_MINUTE, settings.minute)
            .putString(KEY_REMINDER_LOCATION, settings.locationType.name)
            .apply()
    }

    private fun parseLocation(raw: String, expectedType: SavedLocationType): SavedWeatherLocation? {
        return try {
            val obj = JSONObject(raw)
            val display = obj.optString("displayName", "").trim()
            val city = obj.optString("cityLabel", "").trim()
            val lat = obj.optDouble("latitude", Double.NaN)
            val lon = obj.optDouble("longitude", Double.NaN)
            if (display.isBlank() || lat.isNaN() || lon.isNaN()) return null
            SavedWeatherLocation(
                type = expectedType,
                displayName = display,
                cityLabel = city.ifBlank { display },
                regionLabel = obj.optString("regionLabel", "").ifBlank { null },
                countryLabel = obj.optString("countryLabel", "").ifBlank { null },
                latitude = lat,
                longitude = lon,
                timezone = obj.optString("timezone", SavedWeatherLocation.CAIRO_TIMEZONE)
                    .ifBlank { SavedWeatherLocation.CAIRO_TIMEZONE },
            )
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val PREFS_NAME = "jarvis_weather_prefs"
        private const val KEY_LOC_PREFIX = "location_"
        private const val KEY_CACHE_PREFIX = "forecast_cache_"
        private const val KEY_REMINDER_ENABLED = "morning_reminder_enabled"
        private const val KEY_REMINDER_HOUR = "morning_reminder_hour"
        private const val KEY_REMINDER_MINUTE = "morning_reminder_minute"
        private const val KEY_REMINDER_LOCATION = "morning_reminder_location"
    }
}

class InMemoryWeatherStore : WeatherPersistenceStore {
    private val locations = mutableMapOf<SavedLocationType, SavedWeatherLocation>()
    private val cache = mutableMapOf<SavedLocationType, WeatherForecastBundle>()
    private var reminder = MorningReminderSettings()

    override fun loadLocations(): Map<SavedLocationType, SavedWeatherLocation> = locations.toMap()
    override fun saveLocation(location: SavedWeatherLocation) {
        locations[location.type] = location
    }

    override fun removeLocation(type: SavedLocationType) {
        locations.remove(type)
        cache.remove(type)
    }

    override fun loadCachedForecast(type: SavedLocationType): WeatherForecastBundle? = cache[type]
    override fun saveCachedForecast(type: SavedLocationType, bundle: WeatherForecastBundle) {
        cache[type] = bundle
    }

    override fun clearCachedForecast(type: SavedLocationType) {
        cache.remove(type)
    }

    override fun loadReminderSettings(): MorningReminderSettings = reminder
    override fun saveReminderSettings(settings: MorningReminderSettings) {
        reminder = settings
    }
}
