package com.jarvis.assistant.weather

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class WeatherRepositoryState(
    val locations: Map<SavedLocationType, SavedWeatherLocation> = emptyMap(),
    val forecasts: Map<SavedLocationType, WeatherFetchResult> = emptyMap(),
    val reminderSettings: MorningReminderSettings = MorningReminderSettings(),
    val isRefreshing: Boolean = false,
)

/**
 * Coordinates strictly isolated Open-Meteo geocoding, 3-hour cached weather persistence,
 * saved Home & University locations, and non-blocking error isolation.
 */
class WeatherRepository(
    private val apiClient: WeatherApiClient,
    private val store: WeatherPersistenceStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
) {
    private val refreshMutex = Mutex()

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<WeatherRepositoryState> = _state.asStateFlow()

    private fun loadInitialState(): WeatherRepositoryState {
        val locs = store.loadLocations()
        val initialForecasts = mutableMapOf<SavedLocationType, WeatherFetchResult>()
        val now = clockMs()
        for ((type, _) in locs) {
            store.loadCachedForecast(type)?.let { cached ->
                val age = (now - cached.fetchedAtMs).coerceAtLeast(0L)
                initialForecasts[type] = WeatherFetchResult.Available(
                    cached.copy(
                        isCached = true,
                        isStaleCache = age > cacheTtlMs,
                    ),
                )
            }
        }
        return WeatherRepositoryState(
            locations = locs,
            forecasts = initialForecasts,
            reminderSettings = store.loadReminderSettings(),
        )
    }

    fun current(): WeatherRepositoryState = _state.value

    suspend fun searchCities(query: String): GeocodingSearchResult =
        apiClient.searchLocations(query)

    fun saveLocation(location: SavedWeatherLocation) {
        store.saveLocation(location)
        store.clearCachedForecast(location.type)
        _state.update { prev ->
            prev.copy(
                locations = prev.locations + (location.type to location),
                forecasts = prev.forecasts - location.type,
            )
        }
    }

    fun removeLocation(type: SavedLocationType) {
        store.removeLocation(type)
        _state.update { prev ->
            prev.copy(
                locations = prev.locations - type,
                forecasts = prev.forecasts - type,
            )
        }
    }

    fun updateReminderSettings(settings: MorningReminderSettings) {
        store.saveReminderSettings(settings)
        _state.update { it.copy(reminderSettings = settings) }
    }

    suspend fun getWeather(
        type: SavedLocationType,
        forceNetwork: Boolean = false,
    ): WeatherFetchResult = refreshMutex.withLock {
        val location = _state.value.locations[type]
            ?: return@withLock WeatherFetchResult.Unavailable(
                reason = "No ${type.displayLabel} location saved.",
                cachedFallback = null,
            )

        val now = clockMs()
        val cached = store.loadCachedForecast(type)?.let { bundle ->
            val age = (now - bundle.fetchedAtMs).coerceAtLeast(0L)
            bundle.copy(
                isCached = true,
                isStaleCache = age > cacheTtlMs,
            )
        }

        if (!forceNetwork && cached != null && !cached.isStaleCache) {
            val freshCacheResult = WeatherFetchResult.Available(cached)
            _state.update { it.copy(forecasts = it.forecasts + (type to freshCacheResult)) }
            return@withLock freshCacheResult
        }

        _state.update { it.copy(isRefreshing = true) }
        try {
            return@withLock when (val live = apiClient.fetchForecast(location)) {
                is WeatherFetchResult.Available -> {
                    store.saveCachedForecast(type, live.bundle)
                    val availableResult = WeatherFetchResult.Available(live.bundle)
                    _state.update {
                        it.copy(
                            forecasts = it.forecasts + (type to availableResult),
                            isRefreshing = false,
                        )
                    }
                    availableResult
                }
                is WeatherFetchResult.Unavailable -> {
                    val offlineResult = if (cached != null) {
                        WeatherFetchResult.Unavailable(
                            reason = live.reason,
                            cachedFallback = cached,
                        )
                    } else {
                        live
                    }
                    _state.update {
                        it.copy(
                            forecasts = it.forecasts + (type to offlineResult),
                            isRefreshing = false,
                        )
                    }
                    offlineResult
                }
            }
        } finally {
            _state.update { it.copy(isRefreshing = false) }
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 3L * 60L * 60L * 1_000L
    }
}
